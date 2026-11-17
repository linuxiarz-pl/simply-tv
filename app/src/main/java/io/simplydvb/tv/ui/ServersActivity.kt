package io.simplydvb.tv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import io.simplydvb.tv.R
import io.simplydvb.tv.ServerConfig
import io.simplydvb.tv.tif.EpgSync
import io.simplydvb.tv.tif.SyncWorker
import kotlin.concurrent.thread

/**
 * Server list: add/edit/remove servers, pick the active one (player, guide, recordings) and
 * choose which ones feed the TV's own TV app. Also the setup screen the TV app opens.
 */
class ServersActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var adapter: RowAdapter
    private var openedNew = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_servers)
        val list = findViewById<ListView>(R.id.list)
        adapter = RowAdapter(this)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> (adapter.getItem(pos).tag as? ServerConfig)?.let { ask(it) } }
        findViewById<Button>(R.id.add).setOnClickListener { startActivity(Intent(this, SetupActivity::class.java)) }
        findViewById<Button>(R.id.load).setOnClickListener { loadIntoTv() }
    }

    override fun onResume() {
        super.onResume()
        val servers = ServerConfig.all(this)
        if (servers.isEmpty() && !openedNew) {
            openedNew = true
            startActivity(Intent(this, SetupActivity::class.java))
            return
        }
        val active = ServerConfig.activeId(this)
        adapter.rows = servers.map { s ->
            Row(
                s.label + if (s.id == active) "  ·  " + getString(R.string.active) else "",
                "${s.host}  ·  HTSP ${s.htspPort} / HTTP ${s.httpPort}  ·  " +
                    getString(if (s.tvInput) R.string.tv_source_on else R.string.tv_source_off),
                icon = if (s.id == active) R.drawable.ic_play else if (s.tvInput) R.drawable.ic_tv else 0,
                tag = s,
            )
        }
        if (servers.isNotEmpty()) findViewById<ListView>(R.id.list).requestFocus()
    }

    private fun ask(s: ServerConfig) {
        val items = arrayOf(
            getString(R.string.use_in_player),
            getString(if (s.tvInput) R.string.tv_source_off else R.string.tv_source_on),
            getString(R.string.edit),
            getString(R.string.delete),
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(s.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        ServerConfig.setActive(this, s.id)
                        onResume()
                    }
                    1 -> {
                        ServerConfig.save(this, s.copy(tvInput = !s.tvInput))
                        onResume()
                        SyncWorker.now(this)
                    }
                    2 -> startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_SERVER, s.id))
                    3 -> AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setMessage(getString(R.string.delete_server_confirm, s.label))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            ServerConfig.delete(this, s.id)
                            onResume()
                            SyncWorker.now(this)
                        }
                        .setNegativeButton(R.string.close, null)
                        .show()
                }
            }
            .show()
    }

    private fun loadIntoTv() {
        val result = findViewById<TextView>(R.id.result)
        val btn = findViewById<Button>(R.id.load)
        btn.isEnabled = false
        result.setTextColor(getColor(R.color.muted))
        result.text = getString(R.string.loading)
        thread(name = "load") {
            try {
                val n = EpgSync.run(this)
                SyncWorker.schedule(this)
                main.post {
                    result.setTextColor(getColor(R.color.green))
                    result.text = getString(R.string.sync_done, n)
                    btn.isEnabled = true
                    setResult(RESULT_OK)
                    // opened by the TV app ("set up channels"): back to it
                    if (callingActivity != null) main.postDelayed({ finish() }, 1500)
                }
            } catch (e: Exception) {
                main.post {
                    result.setTextColor(getColor(R.color.red))
                    result.text = getString(R.string.error, e.message ?: e.toString())
                    btn.isEnabled = true
                }
            }
        }
    }
}
