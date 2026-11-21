package io.simplytv.card

import android.content.Context
import io.simplytv.R
import io.simplytv.osd.OsdPrefs
import io.simplytv.osd.OsdStyle
import io.simplytv.osd.Panel

/**
 * Every adjustable property of a tuner card style. Each style keeps its own copy, starting
 * from the style's defaults (shared preferences "live", keys "card_<style>_*").
 */
data class CardLook(
    val signal: Boolean = true,
    val cpu: Boolean = true,
    val rate: Boolean = true,
    val video: Boolean = true,
    val details: Boolean = true,
    val charts: Boolean = true,
    /** Chart history, seconds. */
    val window: Int = 180,
    val panel: Panel = Panel.TRANSLUCENT,
    val opacity: Int = 100,
    /** 0 top right, 1 top left, 2 bottom right, 3 bottom left. */
    val corner: Int = 0,
    /** 0 narrow, 1 normal, 2 wide. */
    val width: Int = 0,
    val radius: Int = 8,
    /** Text size step: 0 = S, 1 = M, 2 = L, 3 = XL. */
    val size: Int = 1,
    /** 0 original, 1 warm, 2 mono. */
    val palette: Int = 0,
    /** 0 = the app's accent, otherwise one of [ACCENTS]. */
    val accent: Int = 0,
) {
    val textScale get() = SIZES[size.coerceIn(0, SIZES.lastIndex)]
    val right get() = corner == 0 || corner == 2
    val top get() = corner == 0 || corner == 1

    companion object {
        val SIZES = floatArrayOf(0.85f, 1f, 1.18f, 1.36f)
        val SIZE_NAMES = arrayOf("S", "M", "L", "XL")
        val WINDOWS = intArrayOf(60, 120, 180, 300)
        val OPACITIES = intArrayOf(100, 85, 70, 55)
        val WIDTHS = intArrayOf(270, 320, 370)
        val RADII = intArrayOf(0, 4, 8, 12, 16, 20, 24)
        val ACCENTS = intArrayOf(0, 0xfff69b74.toInt(), 0xffe7c45c.toInt(), 0xff5ccac0.toInt(), 0xff7aa7ff.toInt())
    }
}

/** The tuner card styles; each matches an OSD style and has its own look defaults. */
enum class CardStyle(
    val key: String,
    val title: Int,
    val desc: Int,
    /** Width relative to the narrow classic card (270 dp). */
    val widthFactor: Float,
    val defaults: CardLook,
) {
    CLASSIC("classic", R.string.card_style_classic, R.string.card_style_classic_desc, 1f, CardLook()),
    METER("meter", R.string.card_style_meter, R.string.card_style_meter_desc, 1.55f,
        CardLook(panel = Panel.SOLID, radius = 0, charts = false)),
    GAUGES("gauges", R.string.card_style_gauges, R.string.card_style_gauges_desc, 1.25f,
        CardLook(panel = Panel.TRANSLUCENT, radius = 16, charts = false)),
    CHARTS("charts", R.string.card_style_charts, R.string.card_style_charts_desc, 1.7f,
        CardLook(panel = Panel.TRANSLUCENT, radius = 16)),
    OLED("oled", R.string.card_style_oled, R.string.card_style_oled_desc, 1.2f,
        CardLook(panel = Panel.NONE, details = false, radius = 12)),
    CAPSULE("capsule", R.string.card_style_capsule, R.string.card_style_capsule_desc, 1f,
        CardLook(panel = Panel.TRANSLUCENT, details = false, radius = 24));

    companion object {
        fun byKey(k: String?) = entries.firstOrNull { it.key == k }

        /** The card that suits an OSD style ("Automatic"). */
        fun forOsd(s: OsdStyle): CardStyle = when (s) {
            OsdStyle.CLASSIC -> CLASSIC
            OsdStyle.DECODER -> METER
            OsdStyle.CARD -> GAUGES
            OsdStyle.CINEMA -> CHARTS
            OsdStyle.OLED -> OLED
            OsdStyle.CAPSULE -> CAPSULE
        }
    }
}

object CardPrefs {
    const val AUTO = "auto"

    private fun p(ctx: Context) = ctx.getSharedPreferences("live", Context.MODE_PRIVATE)

    fun choice(ctx: Context): String = p(ctx).getString("card_style", AUTO)!!.let { if (it == AUTO || CardStyle.byKey(it) != null) it else AUTO }

    fun setChoice(ctx: Context, v: String) = p(ctx).edit().putString("card_style", v).apply()

    /** The style the player uses now. */
    fun style(ctx: Context): CardStyle = CardStyle.byKey(choice(ctx)) ?: CardStyle.forOsd(OsdPrefs.style(ctx))

    fun look(ctx: Context, s: CardStyle = style(ctx)): CardLook {
        val d = s.defaults
        val pr = p(ctx)
        val k = "card_${s.key}_"
        fun i(name: String, def: Int, allowed: IntArray? = null) = pr.getInt(k + name, def).let { if (allowed == null || it in allowed) it else def }
        return CardLook(
            signal = pr.getBoolean(k + "signal", d.signal),
            cpu = pr.getBoolean(k + "cpu", d.cpu),
            rate = pr.getBoolean(k + "rate", d.rate),
            video = pr.getBoolean(k + "video", d.video),
            details = pr.getBoolean(k + "details", d.details),
            charts = pr.getBoolean(k + "charts", d.charts),
            window = i("window", d.window, CardLook.WINDOWS),
            panel = Panel.entries.firstOrNull { it.name == pr.getString(k + "panel", null) } ?: d.panel,
            opacity = i("opacity", d.opacity, CardLook.OPACITIES),
            corner = i("corner", d.corner).coerceIn(0, 3),
            width = i("width", d.width).coerceIn(0, 2),
            radius = i("radius", d.radius, CardLook.RADII),
            size = i("size", d.size).coerceIn(0, 3),
            palette = i("palette", d.palette).coerceIn(0, 2),
            accent = i("accent", d.accent).coerceIn(0, CardLook.ACCENTS.lastIndex),
        )
    }

    fun save(ctx: Context, s: CardStyle, l: CardLook) {
        val k = "card_${s.key}_"
        p(ctx).edit()
            .putBoolean(k + "signal", l.signal).putBoolean(k + "cpu", l.cpu).putBoolean(k + "rate", l.rate)
            .putBoolean(k + "video", l.video).putBoolean(k + "details", l.details).putBoolean(k + "charts", l.charts)
            .putInt(k + "window", l.window).putString(k + "panel", l.panel.name).putInt(k + "opacity", l.opacity)
            .putInt(k + "corner", l.corner).putInt(k + "width", l.width).putInt(k + "radius", l.radius)
            .putInt(k + "size", l.size).putInt(k + "palette", l.palette).putInt(k + "accent", l.accent)
            .apply()
    }

    fun reset(ctx: Context, s: CardStyle) {
        val e = p(ctx).edit()
        p(ctx).all.keys.filter { it.startsWith("card_${s.key}_") }.forEach { e.remove(it) }
        e.apply()
    }

    /** Version 0.14 card settings ("personal_card_*") become the Classic card's look. */
    fun migrate(ctx: Context) {
        val pr = p(ctx)
        if (pr.getBoolean("card_migrated", false)) return
        val old = listOf("window", "width", "opacity", "palette", "signal", "cpu", "rate", "video", "details")
            .map { "personal_card_$it" }.filter { pr.contains(it) }
        if (old.isNotEmpty()) {
            val d = CardStyle.CLASSIC.defaults
            val opacity = pr.getInt("personal_card_opacity", 100)
            save(ctx, CardStyle.CLASSIC, d.copy(
                window = pr.getInt("personal_card_window", 180).takeIf { it in CardLook.WINDOWS } ?: 180,
                width = CardLook.WIDTHS.indexOf(pr.getInt("personal_card_width", 270)).coerceAtLeast(0),
                opacity = CardLook.OPACITIES.minByOrNull { kotlin.math.abs(it - opacity) } ?: 100,
                palette = pr.getInt("personal_card_palette", 0).coerceIn(0, 2),
                signal = pr.getBoolean("personal_card_signal", true),
                cpu = pr.getBoolean("personal_card_cpu", true),
                rate = pr.getBoolean("personal_card_rate", true),
                video = pr.getBoolean("personal_card_video", true),
                details = pr.getBoolean("personal_card_details", true),
            ))
            setChoice(ctx, CardStyle.CLASSIC.key)
            val e = pr.edit()
            old.forEach { e.remove(it) }
            e.apply()
        }
        pr.edit().putBoolean("card_migrated", true).apply()
    }
}
