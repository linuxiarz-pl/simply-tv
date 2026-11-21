package io.simplytv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.ui.PlayerView
import io.simplytv.R
import java.text.DateFormat
import java.util.Date

/**
 * Draws a home style with sample content for the style picker: the style's real layout,
 * with a still picture where the live video would play. Nothing in it can take the focus.
 */
internal object HomeSample {
    private val time = DateFormat.getTimeInstance(DateFormat.SHORT)

    private fun channels(ctx: Context): List<LineupChannel> {
        val t = System.currentTimeMillis() / 1000
        val titles = listOf(
            R.string.osd_sample_title, R.string.osd_sample_prev, R.string.osd_sample_next,
            R.string.osd_sample_later, R.string.osd_sample_title, R.string.osd_sample_next,
            R.string.osd_sample_prev, R.string.osd_sample_later,
        )
        val names = listOf("Panorama HD", "Rodzina TV", "Kanał Przyroda", "Sport Plus", "Kino Klasyka", "Info 24", "Muzyka HD", "Junior")
        return names.mapIndexed { i, n ->
            val start = t - 600 - i * 420
            LineupChannel(
                id = i + 1L, number = i + 1, name = n,
                now = Prog(ctx.getString(titles[i]), start, start + 1800 + i * 300, ctx.getString(R.string.osd_sample_desc)),
                next = Prog(ctx.getString(titles[(i + 2) % titles.size]), start + 1800 + i * 300, start + 3600 + i * 300),
                onAir = i < 3, recording = i == 1,
            )
        }
    }

    /** Inflates [layout] into [host] and fills it with sample content. */
    fun render(ctx: Context, host: FrameLayout, layout: Int) {
        host.removeAllViews()
        val root = LayoutInflater.from(ctx).inflate(layout, host, false)
        host.addView(root)
        (root as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val list = channels(ctx)
        val first = list[0]
        val now = first.current()!!
        val span = time.format(Date(now.start * 1000)) + "–" + time.format(Date(now.stop * 1000))
        fun tv(id: Int) = root.findViewById<TextView>(id)
        fun bar(id: Int, p: Int) = root.findViewById<ProgressBar>(id)?.apply { progress = p; visibility = View.VISIBLE }

        tv(R.id.m_clock)?.text = time.format(Date())
        tv(R.id.m_date)?.text = DateFormat.getDateInstance(DateFormat.FULL).format(Date())
        tv(R.id.m_now)?.text = ctx.getString(R.string.m_resume, first.label) + "  ·  " + ctx.getString(R.string.m_now_on, now.title, span)
        bar(R.id.m_progress, now.progress() )
        tv(R.id.guide_sub)?.setText(R.string.sub_guide)
        tv(R.id.recordings_sub)?.text = ctx.getString(R.string.sub_recordings, 3)
        tv(R.id.watch_sub)?.setText(R.string.sub_tv_app)
        tv(R.id.settings_sub)?.setText(R.string.sub_settings)
        tv(R.id.server_pill_name)?.text = "Salon"
        tv(R.id.m_multiview_count)?.setText(R.string.home_multiview_hint)
        root.findViewById<LinearLayout>(R.id.server_list)?.let { servers(ctx, it) }

        // still pictures where the live video plays
        stills(ctx, root)
        root.findViewById<LinearLayout>(R.id.preview_grid)?.let { grid ->
            for (i in 0..1) {
                val card = LayoutInflater.from(ctx).inflate(R.layout.home_preview_card, grid, false)
                card.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    .apply { if (i > 0) marginStart = (9 * ctx.resources.displayMetrics.density).toInt() }
                card.findViewById<TextView>(R.id.preview_server_name).text = if (i == 0) "Salon" else "Sypialnia"
                card.findViewById<TextView>(R.id.preview_channel).text = list[i].label + "  ·  " + list[i].now!!.title
                card.findViewById<View>(R.id.preview_message).visibility = View.GONE
                card.findViewById<View>(R.id.preview_live_badge).visibility = View.VISIBLE
                card.findViewById<View>(R.id.preview_selected).visibility = if (i == 0) View.VISIBLE else View.GONE
                stills(ctx, card)
                grid.addView(card)
            }
        }

        // Cinema Live and the OLED styles
        listOf(R.id.cinema_channel to first.label.uppercase(), R.id.amb_channel to first.label.uppercase()).forEach { (id, s) -> tv(id)?.text = s }
        listOf(R.id.cinema_title, R.id.amb_title).forEach { tv(it)?.text = now.title }
        val nextLine = ctx.getString(R.string.lineup_next, time.format(Date(first.next!!.start * 1000)), first.next!!.title)
        listOf(R.id.cinema_meta, R.id.amb_meta).forEach { tv(it)?.text = "$span  ·  $nextLine" }
        bar(R.id.cinema_progress, now.progress())
        bar(R.id.amb_progress, now.progress())
        root.findViewById<View>(R.id.cinema_logo)?.visibility = View.GONE
        root.findViewById<View>(R.id.amb_logo)?.visibility = View.GONE
        root.findViewById<View>(R.id.amb_frame)?.apply {
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        // Channel Surf
        root.findViewById<ListView>(R.id.surf_list)?.let { lv ->
            lv.adapter = ChannelAdapter(R.layout.surf_row) { v, ch ->
                val p = ch.current()
                v.findViewById<TextView>(R.id.s_number).text = ch.number.toString()
                v.findViewById<TextView>(R.id.s_name).text = ch.name
                v.findViewById<TextView>(R.id.s_now).text = p?.title ?: ""
                v.findViewById<ProgressBar>(R.id.s_progress).progress = p?.progress() ?: 0
                v.findViewById<View>(R.id.s_logo).visibility = View.GONE
                v.findViewById<View>(R.id.s_air).visibility = if (ch.onAir) View.VISIBLE else View.GONE
                v.findViewById<View>(R.id.s_rec).visibility = if (ch.recording) View.VISIBLE else View.GONE
            }.apply { items = list }
            lv.setSelection(0)
            root.findViewById<View>(R.id.surf_empty)?.visibility = View.GONE
            tv(R.id.surf_status)?.text = ctx.getString(R.string.lineup_status, list.size, 3)
            tv(R.id.surf_channel)?.text = first.label
            tv(R.id.surf_title)?.text = now.title
            tv(R.id.surf_time)?.text = span
            bar(R.id.surf_progress, now.progress())
            tv(R.id.surf_summary)?.text = now.summary
            tv(R.id.surf_next)?.text = nextLine
            root.findViewById<View>(R.id.surf_badge)?.visibility = View.VISIBLE
            root.findViewById<View>(R.id.surf_message)?.visibility = View.GONE
            root.findViewById<View>(R.id.surf_logo)?.visibility = View.GONE
        }

        // Channel Wall
        root.findViewById<GridView>(R.id.wall_grid)?.let { gv ->
            gv.adapter = ChannelAdapter(R.layout.wall_card) { v, ch ->
                val p = ch.current()
                v.findViewById<TextView>(R.id.w_name).text = ch.label
                v.findViewById<TextView>(R.id.w_now).text = p?.title ?: ""
                v.findViewById<ProgressBar>(R.id.w_progress).progress = p?.progress() ?: 0
                v.findViewById<TextView>(R.id.w_next).text = ch.upcoming()?.let {
                    ctx.getString(R.string.lineup_next, time.format(Date(it.start * 1000)), it.title)
                } ?: ""
                v.findViewById<View>(R.id.w_logo).visibility = View.GONE
                v.findViewById<View>(R.id.w_air).visibility = if (ch.onAir) View.VISIBLE else View.GONE
                v.findViewById<View>(R.id.w_rec).visibility = if (ch.recording) View.VISIBLE else View.GONE
            }.apply { items = list }
            root.findViewById<View>(R.id.wall_empty)?.visibility = View.GONE
            tv(R.id.wall_status)?.text = ctx.getString(R.string.lineup_status, list.size, 3)
        }
    }

    private fun servers(ctx: Context, box: LinearLayout) {
        box.removeAllViews()
        listOf("Salon" to "192.168.1.10", "Sypialnia" to "192.168.1.11").forEachIndexed { i, (name, host) ->
            val v = LayoutInflater.from(ctx).inflate(R.layout.server_row, box, false)
            v.findViewById<TextView>(R.id.r_name).text = "$name  ·  $host  ·  HTSP 9982"
            v.findViewById<TextView>(R.id.r_line).text = ctx.getString(R.string.status_compact, 48, 3120, 2 - i, "5 min")
            v.findViewById<View>(R.id.r_dot).backgroundTintList = ColorStateList.valueOf(ctx.getColor(R.color.green))
            v.findViewById<View>(R.id.r_active).visibility = if (i == 0) View.VISIBLE else View.GONE
            box.addView(v)
        }
    }

    /** A still picture over every video surface (dimmed and softened like the style does it). */
    private fun stills(ctx: Context, root: View) {
        val players = ArrayList<PlayerView>()
        fun walk(v: View) {
            if (v is PlayerView) players.add(v) else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        for (p in players) {
            val parent = p.parent as? ViewGroup ?: continue
            val still = ImageView(ctx).apply {
                setImageResource(R.drawable.osd_preview_dusk)
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = if (p.alpha == 0f) 1f else p.alpha
                if ((p.tag as? String)?.contains("blur") == true && Build.VERSION.SDK_INT >= 31) {
                    setRenderEffect(android.graphics.RenderEffect.createBlurEffect(14f, 14f, android.graphics.Shader.TileMode.CLAMP))
                }
            }
            parent.addView(still, parent.indexOfChild(p) + 1, p.layoutParams)
            p.visibility = View.INVISIBLE
        }
    }
}
