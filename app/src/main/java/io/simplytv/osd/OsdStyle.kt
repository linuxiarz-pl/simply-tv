package io.simplytv.osd

import android.content.Context
import io.simplytv.R
import io.simplytv.ui.Look

/** How much the OSD shows: the channel and programme only, plus the next one, or everything. */
enum class Detail { MINIMAL, STANDARD, FULL }

enum class Panel { NONE, TRANSLUCENT, SOLID }

enum class Bar { LINE, THICK, SEGMENTS, HIDDEN }

enum class Font { ROBOTO, CONDENSED, MONO }

/**
 * Every adjustable property of an OSD style. Each style keeps its own copy (one set of
 * preferences per style), starting from the style's defaults.
 */
data class OsdLook(
    val detail: Detail = Detail.FULL,
    val logo: Boolean = true,
    val tech: Boolean = true,
    val desc: Boolean = true,
    val clock: Boolean = true,
    val gradient: Boolean = true,
    val panel: Panel = Panel.NONE,
    val opacity: Int = 100,
    val top: Boolean = false,
    val width: Int = 100,
    val margin: Int = 48,
    val radius: Int = 8,
    /** Text size step: 0 = S, 1 = M, 2 = L, 3 = XL. */
    val size: Int = 1,
    val font: Font = Font.ROBOTO,
    val shadow: Boolean = false,
    val bar: Bar = Bar.THICK,
    /** The style's own switch: colour keys (Decoder), letterbox bars (Cinema), neighbour channels (Card), centred text (OLED). */
    val extra: Boolean = true,
) {
    val textScale get() = SIZES[size.coerceIn(0, SIZES.lastIndex)]

    companion object {
        val SIZES = floatArrayOf(0.85f, 1f, 1.18f, 1.36f)
        val SIZE_NAMES = arrayOf("S", "M", "L", "XL")
        val OPACITIES = intArrayOf(100, 90, 80, 70, 55)
        val WIDTHS = intArrayOf(100, 90, 80)
        val MARGINS = intArrayOf(24, 36, 48, 60)
        val RADII = intArrayOf(0, 4, 8, 12, 16, 20, 24)
    }
}

/** The OSD styles; each matches home styles and has its own look defaults. */
enum class OsdStyle(
    val key: String,
    val title: Int,
    val desc: Int,
    val layout: Int,
    /** Name of this style's own switch in the settings, 0 when it has none. */
    val extraName: Int,
    val defaults: OsdLook,
) {
    CLASSIC("classic", R.string.osd_style_classic, R.string.osd_style_classic_desc, R.layout.osd_classic, 0,
        OsdLook(gradient = true, panel = Panel.NONE, bar = Bar.THICK, radius = 8)),
    DECODER("decoder", R.string.osd_style_decoder, R.string.osd_style_decoder_desc, R.layout.osd_decoder, R.string.osd_extra_keys,
        OsdLook(gradient = false, panel = Panel.SOLID, bar = Bar.SEGMENTS, radius = 0, margin = 36, font = Font.CONDENSED)),
    CINEMA("cinema", R.string.osd_style_cinema, R.string.osd_style_cinema_desc, R.layout.osd_cinema, R.string.osd_extra_bars,
        OsdLook(gradient = true, panel = Panel.NONE, bar = Bar.LINE, shadow = true, radius = 12)),
    CARD("card", R.string.osd_style_card, R.string.osd_style_card_desc, R.layout.osd_card, R.string.osd_extra_neighbours,
        OsdLook(gradient = false, panel = Panel.TRANSLUCENT, bar = Bar.THICK, radius = 16, margin = 36)),
    OLED("oled", R.string.osd_style_oled, R.string.osd_style_oled_desc, R.layout.osd_oled, R.string.osd_extra_center,
        OsdLook(gradient = true, panel = Panel.NONE, bar = Bar.LINE, shadow = true, radius = 12)),
    CAPSULE("capsule", R.string.osd_style_capsule, R.string.osd_style_capsule_desc, R.layout.osd_capsule, 0,
        OsdLook(detail = Detail.STANDARD, gradient = false, panel = Panel.TRANSLUCENT, bar = Bar.THICK, top = true, margin = 36, radius = 24));

    companion object {
        fun byKey(k: String?) = entries.firstOrNull { it.key == k }

        /** The style that suits a home style ("Automatic"). */
        fun forHome(homeKey: String): OsdStyle = when (homeKey) {
            "broadcast", "multiview" -> DECODER
            "cinema" -> CINEMA
            "surf", "wall" -> CARD
            "minimal", "ambient" -> OLED
            "window", "orbit" -> CAPSULE
            else -> CLASSIC
        }
    }
}

/** Stored choice and per-style looks (shared preferences "live", keys "osd_*"). */
object OsdPrefs {
    const val AUTO = "auto"

    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)

    /** "auto" or a style key. */
    fun choice(ctx: Context): String = p(ctx).getString("osd_style", AUTO)!!.let { if (it == AUTO || OsdStyle.byKey(it) != null) it else AUTO }

    fun setChoice(ctx: Context, v: String) = p(ctx).edit().putString("osd_style", v).apply()

    /** The style the player uses now. */
    fun style(ctx: Context): OsdStyle = OsdStyle.byKey(choice(ctx)) ?: OsdStyle.forHome(Look.homeStyle(ctx).key)

    fun look(ctx: Context, s: OsdStyle = style(ctx)): OsdLook {
        val d = s.defaults
        val pr = p(ctx)
        val k = "osd_${s.key}_"
        fun <T : Enum<T>> e(name: String, values: Array<T>, def: T) = values.firstOrNull { it.name == pr.getString(k + name, null) } ?: def
        return OsdLook(
            detail = e("detail", Detail.entries.toTypedArray(), d.detail),
            logo = pr.getBoolean(k + "logo", d.logo),
            tech = pr.getBoolean(k + "tech", d.tech),
            desc = pr.getBoolean(k + "desc", d.desc),
            clock = pr.getBoolean(k + "clock", d.clock),
            gradient = pr.getBoolean(k + "gradient", d.gradient),
            panel = e("panel", Panel.entries.toTypedArray(), d.panel),
            opacity = pr.getInt(k + "opacity", d.opacity),
            top = pr.getBoolean(k + "top", d.top),
            width = pr.getInt(k + "width", d.width),
            margin = pr.getInt(k + "margin", d.margin),
            radius = pr.getInt(k + "radius", d.radius),
            size = pr.getInt(k + "size", d.size),
            font = e("font", Font.entries.toTypedArray(), d.font),
            shadow = pr.getBoolean(k + "shadow", d.shadow),
            bar = e("bar", Bar.entries.toTypedArray(), d.bar),
            extra = pr.getBoolean(k + "extra", d.extra),
        )
    }

    fun save(ctx: Context, s: OsdStyle, l: OsdLook) {
        val k = "osd_${s.key}_"
        p(ctx).edit()
            .putString(k + "detail", l.detail.name).putBoolean(k + "logo", l.logo).putBoolean(k + "tech", l.tech)
            .putBoolean(k + "desc", l.desc).putBoolean(k + "clock", l.clock).putBoolean(k + "gradient", l.gradient)
            .putString(k + "panel", l.panel.name).putInt(k + "opacity", l.opacity).putBoolean(k + "top", l.top)
            .putInt(k + "width", l.width).putInt(k + "margin", l.margin).putInt(k + "radius", l.radius)
            .putInt(k + "size", l.size).putString(k + "font", l.font.name).putBoolean(k + "shadow", l.shadow)
            .putString(k + "bar", l.bar.name).putBoolean(k + "extra", l.extra)
            .apply()
    }

    fun reset(ctx: Context, s: OsdStyle) {
        val e = p(ctx).edit()
        p(ctx).all.keys.filter { it.startsWith("osd_${s.key}_") }.forEach { e.remove(it) }
        e.apply()
    }

    /**
     * Version 0.14 settings (one OSD, "personal_osd_*") become the Classic style's look on the
     * first start, so nobody loses their tuned OSD.
     */
    fun migrate(ctx: Context) {
        val pr = p(ctx)
        if (pr.getBoolean("osd_migrated", false)) return
        val old = pr.all.keys.any { it.startsWith("personal_osd_") || it == "osd_tech" || it == "osd_desc" }
        if (old) {
            val d = OsdStyle.CLASSIC.defaults
            val title = pr.getInt("personal_osd_title", 22)
            save(ctx, OsdStyle.CLASSIC, d.copy(
                detail = when (pr.getInt("personal_osd_mode", 2)) { 0 -> Detail.MINIMAL; 1 -> Detail.STANDARD; else -> Detail.FULL },
                opacity = pr.getInt("personal_osd_opacity", 100),
                width = pr.getInt("personal_osd_width", 100),
                top = pr.getInt("personal_osd_position", 0) == 1,
                margin = pr.getInt("personal_osd_padding", 48),
                clock = pr.getBoolean("personal_osd_clock", true),
                tech = pr.getBoolean("osd_tech", true),
                desc = pr.getBoolean("osd_desc", true),
                size = when { title <= 18 -> 0; title <= 22 -> 1; title <= 24 -> 2; else -> 3 },
            ))
            // the user had tuned the OSD: keep using it as it was, not an automatic one
            if (pr.all.keys.any { it.startsWith("personal_osd_") }) setChoice(ctx, OsdStyle.CLASSIC.key)
        }
        pr.edit().putBoolean("osd_migrated", true).apply()
    }
}
