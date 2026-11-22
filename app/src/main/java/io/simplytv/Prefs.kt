package io.simplytv

import android.content.Context

/** Player and app settings (shared preferences "live", as before). */
object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)

    /** OSD with the programme info on every channel change. */
    fun osdOnZap(ctx: Context) = p(ctx).getBoolean("osd_on_zap", true)

    /** How long the OSD stays (seconds). */
    fun osdSeconds(ctx: Context) = p(ctx).getInt("osd_seconds", 6)
    val OSD_SECONDS = intArrayOf(3, 6, 10, 15)

    /** Detailed tuner card (top right) on every channel change. */
    fun tunerCard(ctx: Context) = p(ctx).getBoolean("tuner_info", false)

    /** The app icon opens the player (last channel) instead of the home screen. */
    fun launchLive(ctx: Context) = p(ctx).getBoolean("launch_live", false)

    // ---- system TV app (channels handed over through the TV input framework)

    /** Tunnelled playback in the system TV app (prevents stutter on 50i DVB-T channels). */
    fun tifTunneling(ctx: Context) = p(ctx).getBoolean("tif_tunneling", true)

    /** Milliseconds buffered before the system TV app shows the picture (longer = steadier over slow links). */
    fun tifBufferMs(ctx: Context) = p(ctx).getInt("tif_buffer_ms", 1500)
    val TIF_BUFFERS = intArrayOf(1500, 3000, 6000)

    /** Channel logos in the system TV app. */
    fun tifLogos(ctx: Context) = p(ctx).getBoolean("tif_logos", true)

    /** Days of programme guide handed to the TV app (0 = none). */
    fun tifEpgDays(ctx: Context) = p(ctx).getInt("tif_epg_days", 7)
    val TIF_EPG_DAYS = intArrayOf(0, 2, 4, 7, 14)

    /** Radio channels in the system TV app. */
    fun tifRadio(ctx: Context) = p(ctx).getBoolean("tif_radio", true)

    /** Server recordings in the system TV app. */
    fun tifRecordings(ctx: Context) = p(ctx).getBoolean("tif_recordings", true)

    /** Hours between background syncs of channels, guide and recordings. */
    fun syncHours(ctx: Context) = p(ctx).getInt("sync_hours", 1)
    val SYNC_HOURS = intArrayOf(1, 3, 6, 12)

    fun set(ctx: Context, key: String, value: Boolean) = p(ctx).edit().putBoolean(key, value).apply()
    fun set(ctx: Context, key: String, value: Int) = p(ctx).edit().putInt(key, value).apply()
    fun bool(ctx: Context, key: String, def: Boolean) = p(ctx).getBoolean(key, def)
}
