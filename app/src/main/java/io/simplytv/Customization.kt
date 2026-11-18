package io.simplytv

import android.content.Context

/** Optional player personalization. */
object Customization {
    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)
    private fun selected(ctx: Context, key: String, allowed: IntArray, fallback: Int): Int =
        p(ctx).getInt(key, fallback).takeIf { it in allowed } ?: fallback

    const val OSD_MINIMAL = 0
    const val OSD_STANDARD = 1
    const val OSD_EXPANDED = 2
    val OSD_MODES = intArrayOf(OSD_EXPANDED, OSD_STANDARD, OSD_MINIMAL)
    val OSD_OPACITIES = intArrayOf(100, 90, 80, 70, 55)
    val OSD_WIDTHS = intArrayOf(100, 90, 80)
    val OSD_POSITIONS = intArrayOf(0, 1) // bottom, top
    val OSD_PADDINGS = intArrayOf(48, 36, 24, 60)
    val OSD_GAPS = intArrayOf(24, 12, 36)
    val OSD_TITLES = intArrayOf(22, 18, 20, 24, 28)
    val OSD_EPG_SIZES = intArrayOf(14, 12, 16, 18)

    fun osdMode(ctx: Context) = selected(ctx, "personal_osd_mode", OSD_MODES, OSD_EXPANDED)
    fun osdOpacity(ctx: Context) = selected(ctx, "personal_osd_opacity", OSD_OPACITIES, 100)
    fun osdWidth(ctx: Context) = selected(ctx, "personal_osd_width", OSD_WIDTHS, 100)
    fun osdPosition(ctx: Context) = selected(ctx, "personal_osd_position", OSD_POSITIONS, 0)
    fun osdPadding(ctx: Context) = selected(ctx, "personal_osd_padding", OSD_PADDINGS, 48)
    fun osdGap(ctx: Context) = selected(ctx, "personal_osd_gap", OSD_GAPS, 24)
    fun osdTitle(ctx: Context) = selected(ctx, "personal_osd_title", OSD_TITLES, 22)
    fun osdEpgSize(ctx: Context) = selected(ctx, "personal_osd_epg", OSD_EPG_SIZES, 14)
    fun osdClock(ctx: Context) = p(ctx).getBoolean("personal_osd_clock", true)
    fun osdLater(ctx: Context) = p(ctx).getBoolean("personal_osd_later", true)

    val CARD_WINDOWS = intArrayOf(180, 60, 120, 300)
    val CARD_WIDTHS = intArrayOf(270, 320, 370)
    val CARD_OPACITIES = intArrayOf(100, 85, 70)
    val CARD_PALETTES = intArrayOf(0, 1, 2)
    fun cardWindow(ctx: Context) = selected(ctx, "personal_card_window", CARD_WINDOWS, 180)
    fun cardWidth(ctx: Context) = selected(ctx, "personal_card_width", CARD_WIDTHS, 270)
    fun cardOpacity(ctx: Context) = selected(ctx, "personal_card_opacity", CARD_OPACITIES, 100)
    fun cardPalette(ctx: Context) = selected(ctx, "personal_card_palette", CARD_PALETTES, 0)
    fun cardSignal(ctx: Context) = p(ctx).getBoolean("personal_card_signal", true)
    fun cardCpu(ctx: Context) = p(ctx).getBoolean("personal_card_cpu", true)
    fun cardRate(ctx: Context) = p(ctx).getBoolean("personal_card_rate", true)
    fun cardVideo(ctx: Context) = p(ctx).getBoolean("personal_card_video", true)
    fun cardDetails(ctx: Context) = p(ctx).getBoolean("personal_card_details", true)

    // Separate bindings for short colour keys and optional long presses.
    // A long press is disabled by default; no original D-pad/OK behaviour is delayed.
    const val NONE = 0
    const val ORIGINAL = 1
    const val SHOW_OSD = 2
    const val SHOW_CARD = 3
    const val OPEN_LIST = 4
    const val OPEN_GUIDE = 5
    const val CHOOSE_SERVER = 6
    const val LAST_CHANNEL = 7
    const val AUDIO = 8
    const val SUBTITLES = 9
    const val RECORD = 10
    val LONG_ACTIONS = intArrayOf(NONE, SHOW_OSD, SHOW_CARD, OPEN_LIST, OPEN_GUIDE, CHOOSE_SERVER, LAST_CHANNEL, AUDIO, SUBTITLES, RECORD)
    val COLOUR_ACTIONS = intArrayOf(ORIGINAL, NONE, SHOW_OSD, SHOW_CARD, OPEN_LIST, OPEN_GUIDE, CHOOSE_SERVER, LAST_CHANNEL, AUDIO, SUBTITLES, RECORD)

    const val LONG_OK = "personal_key_long_ok"
    const val LONG_LEFT = "personal_key_long_left"
    const val LONG_RIGHT = "personal_key_long_right"
    const val GREEN = "personal_key_green"
    const val YELLOW = "personal_key_yellow"
    const val BLUE = "personal_key_blue"

    fun binding(ctx: Context, key: String): Int {
        val longKey = key == LONG_OK || key == LONG_LEFT || key == LONG_RIGHT
        val allowed = if (longKey) LONG_ACTIONS else COLOUR_ACTIONS
        return selected(ctx, key, allowed, if (longKey) NONE else ORIGINAL)
    }

    fun resetOsd(ctx: Context) = clear(ctx, arrayOf(
        "personal_osd_mode", "personal_osd_opacity", "personal_osd_width", "personal_osd_position",
        "personal_osd_padding", "personal_osd_gap", "personal_osd_title", "personal_osd_epg",
        "personal_osd_clock", "personal_osd_later",
    ))

    fun resetCard(ctx: Context) = clear(ctx, arrayOf(
        "personal_card_window", "personal_card_width", "personal_card_opacity", "personal_card_palette",
        "personal_card_signal", "personal_card_cpu", "personal_card_rate", "personal_card_video", "personal_card_details",
    ))

    fun resetRemote(ctx: Context) = clear(ctx, arrayOf(LONG_OK, LONG_LEFT, LONG_RIGHT, GREEN, YELLOW, BLUE))

    private fun clear(ctx: Context, keys: Array<String>) {
        val edit = p(ctx).edit()
        keys.forEach { edit.remove(it) }
        edit.apply()
    }
}
