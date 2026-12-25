package io.simplytv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.htsp.HtsMsg
import io.simplytv.tif.EpgSync
import io.simplytv.tif.HDvr
import io.simplytv.tif.SyncWorker
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/** Recordings on the server: play, cancel scheduled ones, delete finished ones. */
class RecordingsActivity : LookActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var adapter: RowAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recordings)
        findViewById<TextView>(R.id.title).setText(R.string.recordings)
        findViewById<ListView>(R.id.left).visibility = View.GONE
        val list = findViewById<ListView>(R.id.right)
        adapter = RowAdapter(this)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> (adapter.getItem(pos).tag as? HDvr)?.let { ask(it) } }
        list.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun stateText(s: String) = when (s) {
        "scheduled" -> getString(R.string.state_scheduled)
        "recording" -> getString(R.string.state_recording)
        "completed" -> getString(R.string.state_completed)
        else -> getString(R.string.state_failed)
    }

    private fun load() {
        findViewById<TextView>(R.id.hint).text = getString(R.string.loading)
        thread(name = "recordings") {
            try {
                val dvr = EpgSync.fetch(this, withEpg = false).dvr
                    .sortedWith(compareBy<HDvr> { if (it.state == "completed") 1 else 0 }.thenByDescending { it.start })
                val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                Resume.prune(this, dvr.map { it.id }.toSet())
                main.post {
                    findViewById<TextView>(R.id.hint).text = ""
                    adapter.rows = if (dvr.isEmpty()) listOf(Row(getString(R.string.no_recordings))) else dvr.map { r ->
                        Row(
                            r.title,
                            listOf(r.channelName, fmt.format(Date(r.start * 1000)), stateText(r.state),
                                if (r.size > 0) Formatter.formatShortFileSize(this, r.size) else "")
                                .filter { it.isNotEmpty() }.joinToString(" · "),
                            icon = when (r.state) {
                                "completed" -> R.drawable.ic_play
                                "recording", "scheduled" -> R.drawable.ic_record
                                else -> 0
                            },
                            tag = r,
                        )
                    }
                }
            } catch (e: Exception) {
                main.post { findViewById<TextView>(R.id.hint).text = getString(R.string.error, e.message ?: e.toString()) }
            }
        }
    }

    /** Play, or "Resume from 41:20" with "From the beginning" in place of Close (Back closes). */
    private fun playButtons(b: AlertDialog.Builder, r: HDvr) {
        fun open(fromStart: Boolean) = startActivity(Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.DVR_ID, r.id).putExtra(PlayerActivity.FROM_START, fromStart))
        val at = Resume.get(this, r.id)
        if (at > 0) {
            b.setPositiveButton(getString(R.string.resume_from, DateUtils.formatElapsedTime(at / 1000))) { _, _ -> open(false) }
            b.setNegativeButton(R.string.from_start) { _, _ -> open(true) }
        } else {
            b.setPositiveButton(R.string.play) { _, _ -> open(true) }
        }
    }

    private fun ask(r: HDvr) {
        val b = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(r.title)
            .setMessage(r.description.take(600))
            .setNegativeButton(R.string.close, null)
        when (r.state) {
            "completed" -> {
                playButtons(b, r)
                b.setNeutralButton(R.string.delete) { _, _ -> confirmDelete(r) }
            }
            "recording" -> {
                playButtons(b, r)
                b.setNeutralButton(R.string.stop) { _, _ -> action("stopDvrEntry", r) }
            }
            "scheduled" -> b.setPositiveButton(R.string.cancel_recording) { _, _ -> action("cancelDvrEntry", r) }
            else -> b.setNeutralButton(R.string.delete) { _, _ -> action("deleteDvrEntry", r) }
        }
        b.show()
    }

    private fun confirmDelete(r: HDvr) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setMessage(getString(R.string.delete_confirm, r.title))
            .setPositiveButton(R.string.delete) { _, _ -> action("deleteDvrEntry", r) }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun action(method: String, r: HDvr) {
        thread(name = "dvr") {
            try {
                Server.session(this) { it.request(HtsMsg.method(method).put("id", r.id)) }
                main.post {
                    load()
                    SyncWorker.now(this)
                }
            } catch (e: Exception) {
                main.post { Toast.makeText(this, getString(R.string.error, e.message), Toast.LENGTH_LONG).show() }
            }
        }
    }
}
