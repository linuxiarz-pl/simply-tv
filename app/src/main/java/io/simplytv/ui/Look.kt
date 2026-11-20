package io.simplytv.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.TypedValue
import java.util.Locale
import io.simplytv.R

/**
 * Appearance chosen in Settings: accent colour scheme, interface scale (percent) and language.
 * Scaling changes the screen density of the app's own screens, so dp and sp grow together;
 * the video and the system TV app are not affected.
 */
object Look {
    class Accent(val key: String, val style: Int, val name: Int, val color: Int)

    val ACCENTS = listOf(
        Accent("coral", R.style.Accent_Coral, R.string.accent_coral, 0xfff69b74.toInt()),
        Accent("gold", R.style.Accent_Gold, R.string.accent_gold, 0xffe7c45c.toInt()),
        Accent("green", R.style.Accent_Green, R.string.accent_green, 0xff9ccf7e.toInt()),
        Accent("teal", R.style.Accent_Teal, R.string.accent_teal, 0xff5ccac0.toInt()),
        Accent("blue", R.style.Accent_Blue, R.string.accent_blue, 0xff7aa7ff.toInt()),
        Accent("violet", R.style.Accent_Violet, R.string.accent_violet, 0xffb39cff.toInt()),
        Accent("pink", R.style.Accent_Pink, R.string.accent_pink, 0xfff28cb5.toInt()),
        Accent("silver", R.style.Accent_Silver, R.string.accent_silver, 0xffd5dad6.toInt()),
    )
    val SCALES = intArrayOf(70, 80, 90, 100, 110)

    /**
     * A home screen style. [live] styles open muted video previews (decoders, tuners) while
     * the home is visible; the others only show text and synchronized data.
     */
    class HomeStyle(
        val key: String,
        val name: Int,
        val desc: Int,
        val layout: Int,
        val live: Boolean = false,
        /** Built on simply-dvb's lineup API (now/next, on-air, tuners): not offered for tvheadend. */
        val simplyOnly: Boolean = false,
    )

    // Distinct layouts only: each one is either a different arrangement or has its own
    // feature (live previews, lineup, clock). New installations start on Standard.
    val HOME_STYLES = listOf(
        HomeStyle("standard", R.string.style_standard, R.string.style_standard_desc, R.layout.activity_main_standard),
        HomeStyle("broadcast", R.string.style_broadcast, R.string.style_broadcast_desc, R.layout.activity_main_broadcast),
        HomeStyle("multiview", R.string.style_multiview, R.string.style_multiview_desc, R.layout.activity_main_multiview, live = true),
        HomeStyle("surf", R.string.style_surf, R.string.style_surf_desc, R.layout.activity_main_surf, live = true, simplyOnly = true),
        HomeStyle("cinema", R.string.style_cinema, R.string.style_cinema_desc, R.layout.activity_main_cinema, live = true, simplyOnly = true),
        HomeStyle("wall", R.string.style_wall, R.string.style_wall_desc, R.layout.activity_main_wall, simplyOnly = true),
        HomeStyle("rail", R.string.style_rail, R.string.style_rail_desc, R.layout.activity_main_rail),
        HomeStyle("minimal", R.string.style_minimal, R.string.style_minimal_desc, R.layout.activity_main_minimal),
        HomeStyle("ambient", R.string.style_ambient, R.string.style_ambient_desc, R.layout.activity_main_ambient, live = true, simplyOnly = true),
        HomeStyle("window", R.string.style_window, R.string.style_window_desc, R.layout.activity_main_window, live = true, simplyOnly = true),
        HomeStyle("orbit", R.string.style_orbit, R.string.style_orbit_desc, R.layout.activity_main_orbit, live = true, simplyOnly = true),
    )

    /** Styles merged into others or removed: an old choice keeps a close match. */
    private val RENAMED = mapOf(
        "rounded" to "standard",
        "studio" to "standard",
        "horizon" to "standard",
        "sharp" to "broadcast",
        "matrix" to "broadcast",
        "netflix" to "cinema",
        "youtube" to "rail",
    )

    /** The style chosen in Settings (kept even while the active server cannot show it). */
    fun chosenStyle(ctx: Context): HomeStyle {
        val stored = p(ctx).getString("home_style", "standard")
        val k = RENAMED[stored] ?: stored
        return HOME_STYLES.firstOrNull { it.key == k } ?: HOME_STYLES[0]
    }

    /** Whether [s] works with the active server (simply-dvb-only styles need simply-dvb). */
    fun available(ctx: Context, s: HomeStyle) = !s.simplyOnly || io.simplytv.ServerConfig.load(ctx).isSimplyDvb

    /**
     * The style the home shows: the chosen one, or Standard while the active server is a
     * tvheadend and the choice needs simply-dvb (switching back to simply-dvb restores it).
     */
    fun homeStyle(ctx: Context): HomeStyle {
        val chosen = chosenStyle(ctx)
        return if (available(ctx, chosen)) chosen else HOME_STYLES[0]
    }

    fun setHomeStyle(ctx: Context, s: HomeStyle) = p(ctx).edit().putString("home_style", s.key).apply()

    /** Interface language: "" follows the system, otherwise a language code. */
    val LANGUAGES = listOf("" to R.string.lang_system, "pl" to R.string.lang_pl, "en" to R.string.lang_en)

    fun language(ctx: Context) = p(ctx).getString("ui_lang", "")!!.takeIf { l -> LANGUAGES.any { it.first == l } } ?: ""

    fun setLanguage(ctx: Context, v: String) = p(ctx).edit().putString("ui_lang", v).apply()

    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)

    fun accent(ctx: Context): Accent {
        val k = p(ctx).getString("accent", "coral")
        return ACCENTS.firstOrNull { it.key == k } ?: ACCENTS[0]
    }

    fun setAccent(ctx: Context, a: Accent) = p(ctx).edit().putString("accent", a.key).apply()

    fun scale(ctx: Context) = p(ctx).getInt("ui_scale", 80).coerceIn(SCALES.first(), SCALES.last())

    fun setScale(ctx: Context, v: Int) = p(ctx).edit().putInt("ui_scale", v).apply()

    /** Identifies the current look, so open screens can notice a change and rebuild. */
    fun signature(ctx: Context) = accent(ctx).key + "/" + scale(ctx) + "/" + language(ctx) + "/" + homeStyle(ctx).key

    /** Accent colour from the activity theme (for views that draw by hand). */
    fun color(ctx: Context): Int {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(R.attr.accent, tv, true)) tv.data else accent(ctx).color
    }

    fun hex(color: Int) = String.format("#%06x", color and 0xffffff)
}

/** Base of every screen: applies the accent scheme and the interface scale. */
open class LookActivity : Activity() {
    private var look = ""

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val scale = Look.scale(newBase)
        val lang = Look.language(newBase)
        if (scale != 100 || lang.isNotEmpty()) {
            val dpi = newBase.resources.configuration.densityDpi
            applyOverrideConfiguration(Configuration().apply {
                if (scale != 100) densityDpi = dpi * scale / 100
                if (lang.isNotEmpty()) setLocale(Locale(lang))
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(Look.accent(this).style, true)
        look = Look.signature(this)
        super.onCreate(savedInstanceState)
    }

    override fun onResume() {
        super.onResume()
        // the look was changed in Settings while this screen was in the background
        if (look != Look.signature(this)) recreate()
    }
}
