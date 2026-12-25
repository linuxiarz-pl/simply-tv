package io.simplytv

import android.content.Context

/** Optional player personalization. */
object Customization {
    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)
    private fun selected(ctx: Context, key: String, allowed: IntArray, fallback: Int): Int =
        p(ctx).getInt(key, fallback).takeIf { it in allowed } ?: fallback

    // The OSD's own look lives in io.simplytv.osd (OsdStyle, OsdPrefs).

    // The tuner card's look lives in io.simplytv.card (CardStyle, CardPrefs).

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
    const val SLEEP = 11

    /** Sleep timer steps (0 = off). */
    val SLEEP_MINUTES = intArrayOf(0, 30, 60, 90, 120)
    val LONG_ACTIONS = intArrayOf(NONE, SHOW_OSD, SHOW_CARD, OPEN_LIST, OPEN_GUIDE, CHOOSE_SERVER, LAST_CHANNEL, AUDIO, SUBTITLES, RECORD, SLEEP)
    val COLOUR_ACTIONS = intArrayOf(ORIGINAL, NONE, SHOW_OSD, SHOW_CARD, OPEN_LIST, OPEN_GUIDE, CHOOSE_SERVER, LAST_CHANNEL, AUDIO, SUBTITLES, RECORD, SLEEP)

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


    fun resetRemote(ctx: Context) = clear(ctx, arrayOf(LONG_OK, LONG_LEFT, LONG_RIGHT, GREEN, YELLOW, BLUE))

    private fun clear(ctx: Context, keys: Array<String>) {
        val edit = p(ctx).edit()
        keys.forEach { edit.remove(it) }
        edit.apply()
    }
}
