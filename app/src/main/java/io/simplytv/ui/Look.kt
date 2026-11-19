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

    class HomeStyle(val key: String, val name: Int, val layout: Int)

    // New installations use a compact DVB tuner home; never overwrite an explicit choice.
    val HOME_STYLES = listOf(
        HomeStyle("broadcast", R.string.style_broadcast, R.layout.activity_main_broadcast),
        HomeStyle("multiview", R.string.style_multiview, R.layout.activity_main_multiview),
        HomeStyle("minimal", R.string.style_minimal, R.layout.activity_main_minimal),
        HomeStyle("rounded", R.string.style_rounded, R.layout.activity_main),
        HomeStyle("horizon", R.string.style_horizon, R.layout.activity_main_horizon),
        HomeStyle("studio", R.string.style_studio, R.layout.activity_main_studio),
        HomeStyle("matrix", R.string.style_matrix, R.layout.activity_main_matrix),
        HomeStyle("youtube", R.string.style_youtube, R.layout.activity_main_youtube),
        HomeStyle("netflix", R.string.style_netflix, R.layout.activity_main_netflix),
        HomeStyle("sharp", R.string.style_sharp, R.layout.activity_main_sharp),
    )

    fun homeStyle(ctx: Context): HomeStyle {
        val k = p(ctx).getString("home_style", "broadcast")
        return HOME_STYLES.firstOrNull { it.key == k } ?: HOME_STYLES[0]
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
