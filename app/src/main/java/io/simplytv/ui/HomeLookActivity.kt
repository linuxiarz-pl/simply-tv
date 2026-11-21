package io.simplytv.ui

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.simplytv.R

/**
 * Home screen style picker: the styles on the left; the one with the focus is drawn on the
 * right from its real layout with sample content (HomeSample). OK uses it.
 */
class HomeLookActivity : LookActivity() {
    private lateinit var rows: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var host: FrameLayout
    private var shown: Look.HomeStyle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home_look)
        rows = findViewById(R.id.look_rows)
        frame = findViewById(R.id.look_frame)
        host = findViewById(R.id.look_host)
        build()
        findViewById<View>(R.id.look_right).addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) frame.post { place() }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun build() {
        rows.removeAllViews()
        val chosen = Look.chosenStyle(this)
        var focus: View? = null
        for (s in Look.HOME_STYLES) {
            val row = row(s, s.key == chosen.key)
            rows.addView(row)
            if (s.key == chosen.key) focus = row
        }
        focus?.requestFocus()
        show(chosen)
    }

    private fun row(s: Look.HomeStyle, chosen: Boolean): View {
        val ok = Look.available(this, s)
        val title = SpannableStringBuilder(getString(s.name))
        fun tag(text: String, color: Int) {
            val start = title.length
            title.append("   ").append(text)
            title.setSpan(ForegroundColorSpan(color), start, title.length, 0)
            title.setSpan(RelativeSizeSpan(0.7f), start, title.length, 0)
        }
        if (chosen) tag("✓ " + getString(R.string.home_look_chosen), getColor(R.color.green))
        if (!ok) tag(getString(R.string.style_needs_simply), getColor(R.color.muted))
        else if (s.live) tag(getString(R.string.style_live_tag), Look.color(this))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.setting_row)
            isFocusable = true
            isClickable = true
            alpha = if (ok) 1f else 0.5f
            setPadding(dp(14), dp(9), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTextColor(getColor(R.color.text))
            isSingleLine = true
        })
        box.addView(TextView(this).apply {
            setText(s.desc)
            textSize = 11f
            maxLines = 2
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(2), 0, 0)
        })
        box.setOnFocusChangeListener { _, has -> if (has) show(s) }
        box.setOnClickListener {
            if (!ok) {
                Toast.makeText(this, R.string.style_needs_simply, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Look.setHomeStyle(this, s)
            val index = rows.indexOfChild(box)
            build()
            rows.getChildAt(index)?.requestFocus()
        }
        return box
    }

    private fun show(s: Look.HomeStyle) {
        if (shown?.key == s.key) return
        shown = s
        findViewById<TextView>(R.id.look_note).text = getString(s.name) + "  ·  " + getString(R.string.home_look_note)
        findViewById<TextView>(R.id.look_style_desc).setText(s.desc)
        HomeSample.render(this, host, s.layout)
        frame.post { place() }
    }

    /** A screen-sized home, scaled into the right column. */
    private fun place() {
        val dm = resources.displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels
        host.layoutParams = (host.layoutParams as FrameLayout.LayoutParams).apply { width = sw; height = sh }
        host.pivotX = 0f
        host.pivotY = 0f
        val right = findViewById<View>(R.id.look_right)
        val desc = findViewById<View>(R.id.look_style_desc)
        if (right.width == 0) return
        val w = right.width - right.paddingLeft - right.paddingRight
        val scale = w.toFloat() / sw
        frame.layoutParams = (frame.layoutParams as FrameLayout.LayoutParams).apply {
            width = w
            height = (sh * scale).toInt()
            leftMargin = right.left + right.paddingLeft
            topMargin = desc.bottom + dp(12)
        }
        host.scaleX = scale
        host.scaleY = scale
    }
}
