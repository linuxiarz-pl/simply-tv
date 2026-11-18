package io.simplytv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import io.simplytv.R
import io.simplytv.Server
import io.simplytv.ServerConfig
import io.simplytv.htsp.HtsMsg
import io.simplytv.tif.EpgSync
import io.simplytv.tif.HChannel
import io.simplytv.tif.HDvr
import io.simplytv.tif.HEvent
import io.simplytv.tif.SyncWorker
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/** Programme guide by channel with recording (scheduled on the server). */
class GuideActivity : LookActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var grid: EpgGridView
    private var channels: List<HChannel> = emptyList()
    private var events: Map<Long, List<HEvent>> = emptyMap()
    private var dvr: MutableList<HDvr> = mutableListOf()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_guide)
        grid = findViewById(R.id.grid)
        grid.hint = getString(R.string.epg_grid_hint)
        grid.isScheduled = { scheduledFor(it) != null }
        grid.listener = object : EpgGridView.Listener {
            override fun onEvent(ch: HChannel, e: HEvent) = ask(e)
            override fun onChannel(ch: HChannel) = watch(ch)
            override fun onRecord(e: HEvent) {
                val r = scheduledFor(e)
                if (r != null) cancel(r) else record(e)
            }
        }
        findViewById<TextView>(R.id.hint).text = getString(R.string.loading)
        load()
    }

    private fun load() {
        thread(name = "guide") {
            try {
                val snap = EpgSync.fetch(this)
                main.post {
                    channels = snap.channels
                    events = snap.events.groupBy { it.channelId }.mapValues { (_, l) -> l.sortedBy { it.start } }
                    dvr = snap.dvr.toMutableList()
                    findViewById<TextView>(R.id.hint).visibility = View.GONE
                    val sid = ServerConfig.activeId(this) ?: ""
                    val last = getSharedPreferences("live", MODE_PRIVATE).getLong("last_channel_$sid", -1)
                    grid.setData(channels, events, channels.indexOfFirst { it.id == last }.coerceAtLeast(0))
                    grid.visibility = View.VISIBLE
                    grid.requestFocus()
                }
            } catch (e: Exception) {
                main.post { findViewById<TextView>(R.id.hint).text = getString(R.string.error, e.message ?: e.toString()) }
            }
        }
    }

    /** Opens the own player on this channel. */
    private fun watch(ch: HChannel) {
        val sid = ServerConfig.activeId(this) ?: ""
        getSharedPreferences("live", MODE_PRIVATE).edit().putLong("last_channel_$sid", ch.id).apply()
        startActivity(Intent(this, LiveActivity::class.java))
    }

    private fun nowTitle(channelId: Long): String {
        val t = System.currentTimeMillis() / 1000
        return events[channelId]?.firstOrNull { it.start <= t && it.stop > t }?.title ?: ""
    }

    private fun scheduledFor(e: HEvent): HDvr? = dvr.firstOrNull {
        it.channelId == e.channelId && it.start == e.start && (it.state == "scheduled" || it.state == "recording")
    }

    private fun ask(e: HEvent) {
        val rec = scheduledFor(e)
        val b = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(e.title)
            .setMessage(listOf(e.summary, e.description).filter { it.isNotEmpty() }.joinToString("\n\n").take(800))
            .setNegativeButton(R.string.close, null)
        val t = System.currentTimeMillis() / 1000
        val ch = channels.firstOrNull { it.id == e.channelId }
        if (ch != null && e.start <= t && e.stop > t) {
            // For a programme on air, OK should immediately select Watch.
            b.setPositiveButton(R.string.watch) { _, _ -> watch(ch) }
            if (rec == null) b.setNeutralButton(R.string.record) { _, _ -> record(e) }
            else b.setNeutralButton(R.string.cancel_recording) { _, _ -> cancel(rec) }
        } else {
            // For a future programme, OK should select Record (or Cancel recording).
            if (rec == null) b.setPositiveButton(R.string.record) { _, _ -> record(e) }
            else b.setPositiveButton(R.string.cancel_recording) { _, _ -> cancel(rec) }
        }
        b.show().getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun record(e: HEvent) {
        thread(name = "record") {
            try {
                val r = Server.session(this) { it.request(HtsMsg.method("addDvrEntry").put("eventId", e.id)) }
                if (r.int("success") != 1) throw IllegalStateException(r.str("error") ?: "rejected")
                val id = r.long("id") ?: 0
                main.post {
                    dvr.add(HDvr(id, e.channelId, "", e.title, "", e.start, e.stop, "scheduled", 0))
                    grid.refresh()
                    Toast.makeText(this, getString(R.string.recording_scheduled, e.title), Toast.LENGTH_SHORT).show()
                }
            } catch (ex: Exception) {
                main.post { Toast.makeText(this, getString(R.string.error, ex.message), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun cancel(r: HDvr) {
        thread(name = "cancel") {
            try {
                val method = if (r.state == "recording") "stopDvrEntry" else "cancelDvrEntry"
                Server.session(this) { it.request(HtsMsg.method(method).put("id", r.id)) }
                main.post {
                    dvr.removeAll { it.id == r.id }
                    grid.refresh()
                    Toast.makeText(this, R.string.recording_cancelled, Toast.LENGTH_SHORT).show()
                    SyncWorker.now(this)
                }
            } catch (ex: Exception) {
                main.post { Toast.makeText(this, getString(R.string.error, ex.message), Toast.LENGTH_LONG).show() }
            }
        }
    }
}
