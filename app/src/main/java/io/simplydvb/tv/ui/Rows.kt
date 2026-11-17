package io.simplydvb.tv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import io.simplydvb.tv.R

/** One list row: icon (optional), two lines of text and a badge on the right. */
data class Row(
    val line1: String,
    val line2: String = "",
    val badge: String = "",
    val icon: Int = 0,
    val tag: Any? = null,
)

class RowAdapter(private val ctx: Context) : BaseAdapter() {
    var rows: List<Row> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }

    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView ?: LayoutInflater.from(ctx).inflate(R.layout.row, parent, false)
        val r = rows[position]
        v.findViewById<TextView>(R.id.line1).text = r.line1
        v.findViewById<TextView>(R.id.line2).apply {
            text = r.line2
            visibility = if (r.line2.isEmpty()) View.GONE else View.VISIBLE
        }
        v.findViewById<TextView>(R.id.badge).text = r.badge
        v.findViewById<ImageView>(R.id.icon).apply {
            if (r.icon != 0) {
                setImageResource(r.icon)
                visibility = View.VISIBLE
            } else {
                visibility = View.GONE
            }
        }
        return v
    }
}
