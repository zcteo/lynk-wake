package io.github.zcteo.lynkwake

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** 只负责资源布局的实例化和动态内容绑定，不在代码中定义界面样式。 */
class DashboardUi(private val context: Context) {
    data class Entry(val view: DashboardEntry, val subtitle: TextView)
    data class DialogAction(val label: String, val onClick: () -> Unit = {})
    private val inflater = LayoutInflater.from(context)
    private var activeDialog: Dialog? = null

    fun inflate(layout: Int, parent: ViewGroup? = null): View = inflater.inflate(layout, parent, false)

    fun entry(title: String, summary: String, icon: Int, action: (() -> Unit)? = null): Entry {
        val row = DashboardEntry(context)
        row.title.text = title
        row.subtitle.text = summary
        row.icon.setImageResource(icon)
        row.showArrow(action != null)
        if (action != null) {
            row.isFocusable = true
            row.setOnClickListener { action() }
        }
        return Entry(row, row.subtitle)
    }

    fun section(parent: LinearLayout, title: String, body: String) {
        val card = DashboardSection(context)
        card.title.text = title
        card.body.text = body
        add(parent, card)
    }

    fun add(parent: LinearLayout, view: View) {
        parent.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.resources.getDimensionPixelSize(R.dimen.card_spacing) })
    }

    fun wakeLogItem(title: String, summary: String, success: Boolean): View =
        inflate(R.layout.item_wake_log).apply {
            val color = context.getColor(if (success) R.color.success else R.color.failure)
            findViewById<View>(R.id.log_dot).backgroundTintList = android.content.res.ColorStateList.valueOf(color)
            findViewById<TextView>(R.id.log_title).apply {
                text = title
                setTextColor(color)
            }
            findViewById<TextView>(R.id.log_summary).text = summary
        }

    fun showDialog(
        title: String,
        message: String = "",
        positive: DialogAction = DialogAction(context.getString(R.string.action_ok)),
        negative: DialogAction? = null,
        neutral: DialogAction? = null,
        content: View? = null,
        onDismiss: () -> Unit = {}
    ): Dialog {
        activeDialog?.dismiss()
        val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        activeDialog = dialog
        val root = inflate(R.layout.dialog_dashboard)
        root.findViewById<TextView>(R.id.dialog_title).text = title
        val scroll = root.findViewById<DialogScrollView>(R.id.dialog_scroll)
        if (content == null) {
            root.findViewById<TextView>(R.id.dialog_message).text = message
        } else {
            scroll.removeAllViews()
            scroll.addView(content)
        }
        val actions = listOf(
            R.id.dialog_neutral to neutral,
            R.id.dialog_negative to negative,
            R.id.dialog_positive to positive
        )
        var hasPreviousButton = false
        for ((id, action) in actions) {
            val button = root.findViewById<Button>(id)
            if (action == null) continue
            button.visibility = View.VISIBLE
            button.text = action.label
            button.outlineProvider = null
            button.setOnClickListener {
                dialog.dismiss()
                action.onClick()
            }
            // 跳过隐藏按钮，仍保持相邻可见按钮之间的间距。
            if (!hasPreviousButton) {
                (button.layoutParams as LinearLayout.LayoutParams).marginStart = 0
            }
            hasPreviousButton = true
        }
        dialog.setContentView(root)
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
            onDismiss()
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(context.resources.getFraction(R.fraction.dialog_dim, 1, 1))
        }
        dialog.show()
        val resources = context.resources
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels - resources.getDimensionPixelSize(R.dimen.dialog_horizontal_inset))
                .coerceAtMost(resources.getDimensionPixelSize(R.dimen.dialog_max_width)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dialog
    }

    fun dismissDialog() {
        activeDialog?.dismiss()
    }
}
