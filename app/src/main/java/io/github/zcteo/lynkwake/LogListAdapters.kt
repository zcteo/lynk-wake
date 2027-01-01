package io.github.zcteo.lynkwake

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WakeLogDisplay(val title: String, val summary: String, val success: Boolean)

class SignalLogAdapter(private val context: Context) : BaseAdapter() {
    private val inflater = LayoutInflater.from(context)
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private val items = ArrayList<WakeState.SignalLog>()

    fun replace(rows: List<WakeState.SignalLog>) {
        items.clear()
        items.addAll(rows)
        notifyDataSetChanged()
    }

    fun append(rows: List<WakeState.SignalLog>) {
        if (rows.isEmpty()) return
        items.addAll(rows)
        notifyDataSetChanged()
    }

    fun lastId(): Long? = items.lastOrNull()?.id

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): WakeState.SignalLog = items[position]

    override fun getItemId(position: Int): Long = items[position].id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: inflater.inflate(R.layout.item_signal_log, parent, false).also {
            it.tag = Holder(it.findViewById(R.id.signal_entry))
        }
        val holder = view.tag as Holder
        val log = items[position]
        holder.entry.title.apply {
            text = "${timeFormat.format(Date(log.time))} · ${
                context.getString(R.string.signal_strength, log.rssi)
            }"
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        holder.entry.subtitle.visibility = View.GONE
        return view
    }

    private class Holder(val entry: DashboardEntry)
}

class WakeLogAdapter(
    private val context: Context,
    private val format: (WakeState.WakeLog) -> WakeLogDisplay
) : BaseAdapter() {
    private val inflater = LayoutInflater.from(context)
    private val items = ArrayList<WakeState.WakeLog>()

    fun replace(rows: List<WakeState.WakeLog>) {
        items.clear()
        items.addAll(rows)
        notifyDataSetChanged()
    }

    fun append(rows: List<WakeState.WakeLog>) {
        if (rows.isEmpty()) return
        items.addAll(rows)
        notifyDataSetChanged()
    }

    fun lastId(): Long? = items.lastOrNull()?.id

    override fun getCount(): Int = items.size

    override fun getItem(position: Int): WakeState.WakeLog = items[position]

    override fun getItemId(position: Int): Long = items[position].id

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: inflater.inflate(R.layout.item_wake_log, parent, false).also {
            it.tag = Holder(
                dot = it.findViewById(R.id.log_dot),
                title = it.findViewById(R.id.log_title),
                summary = it.findViewById(R.id.log_summary)
            )
        }
        val holder = view.tag as Holder
        val display = format(items[position])
        val color = context.getColor(if (display.success) R.color.success else R.color.failure)
        holder.dot.backgroundTintList = ColorStateList.valueOf(color)
        holder.title.text = display.title
        holder.title.setTextColor(color)
        holder.summary.text = display.summary
        return view
    }

    private class Holder(val dot: View, val title: TextView, val summary: TextView)
}
