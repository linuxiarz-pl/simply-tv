package io.simplytv.ui

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Bitmap
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import io.simplytv.R
import io.simplytv.ServerConfig
import io.simplytv.htsp.HtspClient
import io.simplytv.tif.EpgSync
import io.simplytv.tif.SyncWorker
import kotlin.concurrent.thread

/**
 * Server settings. Also the "setup" screen the TV app opens when the simply-tv source is
 * added: it connects, loads channels and the guide and returns RESULT_OK.
 */
class SetupActivity : LookActivity() {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var pairing = 0
    /** Server being edited ("" = a new one, gets its id on the first save). */
    private var editId = ""
    private var tvInput = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        editId = intent.getStringExtra(EXTRA_SERVER) ?: ""
        val c = (if (editId.isNotEmpty()) ServerConfig.byId(this, editId) else null) ?: ServerConfig.empty()
        tvInput = c.tvInput
        val nameField = findViewById<EditText>(R.id.name)
        nameField.setText(c.name)
        val host = findViewById<EditText>(R.id.host)
        val htsp = findViewById<EditText>(R.id.htsp_port)
        val http = findViewById<EditText>(R.id.http_port)
        val user = findViewById<EditText>(R.id.username)
        val pass = findViewById<EditText>(R.id.password)
        val result = findViewById<TextView>(R.id.result)
        val connect = findViewById<Button>(R.id.connect)
        host.setText(c.host)
        htsp.setText(c.htspPort.toString())
        http.setText(c.httpPort.toString())
        user.setText(c.username)
        pass.setText(c.password)
        if (c.configured) connect.requestFocus() else host.requestFocus()

        fun form() = ServerConfig(
            host = host.text.toString().trim(),
            htspPort = htsp.text.toString().toIntOrNull() ?: 9982,
            httpPort = http.text.toString().toIntOrNull() ?: 9981,
            username = user.text.toString().trim(),
            password = pass.text.toString(),
            id = editId,
            name = nameField.text.toString().trim(),
            tvInput = tvInput,
        )
        findViewById<Button>(R.id.pair).setOnClickListener {
            val cfg = form()
            if (cfg.host.isEmpty()) {
                result.setTextColor(getColor(R.color.red))
                result.text = getString(R.string.pair_need_host)
                host.requestFocus()
                return@setOnClickListener
            }
            startPairing(cfg)
        }
        connect.setOnClickListener {
            pairing++
            findViewById<View>(R.id.pair_panel).visibility = View.GONE
            val cfg = form()
            if (cfg.host.isEmpty()) {
                host.requestFocus()
                return@setOnClickListener
            }
            connect.isEnabled = false
            result.setTextColor(getColor(R.color.muted))
            result.text = getString(R.string.connecting)
            thread(name = "setup") {
                try {
                    var kind = ""
                    val name = HtspClient(cfg.host, cfg.htspPort, cfg.username, cfg.password).use { cl ->
                        cl.connect()
                        // simply-dvb or tvheadend: decides which home styles can be offered
                        kind = ServerConfig.kindOf(cl.serverName, cl.serverVersion)
                        listOf(cl.serverName, cl.serverVersion).filter { it.isNotEmpty() }.joinToString(" ")
                    }
                    editId = ServerConfig.save(this, cfg.copy(name = cfg.name.ifEmpty { cfg.host }, kind = kind)).id
                    main.post { result.text = getString(R.string.syncing, name.ifEmpty { cfg.host }) }
                    syncAndFinish(connect)
                } catch (e: Exception) {
                    main.post {
                        result.setTextColor(getColor(R.color.red))
                        result.text = getString(R.string.error, e.message ?: e.toString())
                        connect.isEnabled = true
                    }
                }
            }
        }
    }

    /** Loads channels/guide into the TV and returns to the TV app when it opened this screen. */
    private fun syncAndFinish(connect: Button) {
        val result = findViewById<TextView>(R.id.result)
        val n = EpgSync.run(this)
        SyncWorker.schedule(this)
        main.post {
            result.setTextColor(getColor(R.color.green))
            result.text = getString(R.string.sync_done, n)
            connect.isEnabled = true
            setResult(RESULT_OK)
            // opened by the TV app: go back to it after a moment
            if (callingActivity != null) main.postDelayed({ finish() }, 1500)
        }
    }

    // ---------------------------------------------------------------- QR pairing

    private fun http(method: String, url: String, body: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.requestMethod = method
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        try {
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return code to text
        } finally {
            c.disconnect()
        }
    }

    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (y in 0 until size) for (x in 0 until size) bmp.setPixel(x, y, if (m[x, y]) 0xff000000.toInt() else 0xffffffff.toInt())
        return bmp
    }

    /**
     * The server creates a pairing request; the QR code opens the panel on a phone where an
     * administrator confirms it; meanwhile the TV polls and receives its access token.
     */
    private fun startPairing(form: ServerConfig) {
        val my = ++pairing
        val result = findViewById<TextView>(R.id.result)
        val panel = findViewById<LinearLayout>(R.id.pair_panel)
        val connect = findViewById<Button>(R.id.connect)
        result.setTextColor(getColor(R.color.muted))
        result.text = getString(R.string.connecting)
        thread(name = "pair") {
            try {
                val base = form.httpBase
                val device = listOf(Build.MANUFACTURER, Build.MODEL).distinct().joinToString(" ")
                val (code, text) = http("POST", "$base/api/pair/start", JSONObject().put("device", device).toString())
                if (code != 200) throw IllegalStateException(errorOf(text, code))
                val j = JSONObject(text)
                val secret = j.getString("secret")
                val url = j.getString("url")
                val pairCode = j.getString("code")
                val until = System.currentTimeMillis() + j.optLong("expires_in", 600) * 1000
                val bmp = qr(url, 480)
                main.post {
                    if (my != pairing) return@post
                    findViewById<ImageView>(R.id.pair_qr).setImageBitmap(bmp)
                    findViewById<TextView>(R.id.pair_code).text = pairCode.chunked(3).joinToString(" ")
                    findViewById<TextView>(R.id.pair_url).text = url
                    panel.visibility = View.VISIBLE
                    result.text = getString(R.string.pair_waiting)
                }
                while (my == pairing && System.currentTimeMillis() < until) {
                    Thread.sleep(2000)
                    val (pc, pt) = http("GET", "$base/api/pair/poll?secret=$secret")
                    if (pc == 410) break
                    if (pc != 200) continue
                    val r = JSONObject(pt)
                    if (r.optString("status") != "ok") continue
                    val cfg = form.copy(
                        host = form.host,
                        htspPort = if (r.isNull("htsp_port")) form.htspPort else r.optInt("htsp_port", form.htspPort),
                        httpPort = r.optInt("http_port", form.httpPort),
                        // pairing hands over an access token: no login needed with it
                        username = "",
                        password = r.getString("token"),
                    )
                    // QR pairing exists only on simply-dvb
                    val saved = ServerConfig.save(this, cfg.copy(name = cfg.name.ifEmpty { cfg.host }, kind = ServerConfig.KIND_SIMPLY))
                    editId = saved.id
                    main.post {
                        findViewById<EditText>(R.id.name).setText(saved.name)
                        panel.visibility = View.GONE
                        findViewById<EditText>(R.id.htsp_port).setText(cfg.htspPort.toString())
                        findViewById<EditText>(R.id.http_port).setText(cfg.httpPort.toString())
                        findViewById<EditText>(R.id.username).setText(cfg.username)
                        findViewById<EditText>(R.id.password).setText(cfg.password)
                        result.setTextColor(getColor(R.color.green))
                        result.text = getString(R.string.pair_done, r.optString("name"))
                    }
                    syncAndFinish(connect)
                    return@thread
                }
                if (my == pairing) main.post {
                    panel.visibility = View.GONE
                    result.setTextColor(getColor(R.color.red))
                    result.text = getString(R.string.pair_expired)
                }
            } catch (e: Exception) {
                main.post {
                    if (my != pairing) return@post
                    panel.visibility = View.GONE
                    result.setTextColor(getColor(R.color.red))
                    result.text = getString(R.string.error, e.message ?: e.toString())
                }
            }
        }
    }

    private fun errorOf(text: String, code: Int): String = try {
        JSONObject(text).optString("error").ifEmpty { "HTTP $code" }
    } catch (_: Exception) {
        "HTTP $code"
    }

    companion object {
        const val EXTRA_SERVER = "server_id"
    }

    override fun onDestroy() {
        super.onDestroy()
        pairing++
    }
}
