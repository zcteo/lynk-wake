package io.github.zcteo.lynkwake

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.ScrollView
import android.widget.TextView

/** 首页和二级页面共用的轻量卡片样式，使用系统控件，不引入 UI 依赖。 */
class DashboardUi(private val context: Context) {
    data class Entry(val view: LinearLayout, val subtitle: TextView)
    data class DialogAction(val label: String, val onClick: () -> Unit = {})
    private var activeDialog: Dialog? = null

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun text(value: String, size: Float = 16f, color: Int = TEXT): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            setLineSpacing(dp(2).toFloat(), 1f)
        }

    fun column(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun shape(color: Int, radius: Int = 20): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    fun clickable(view: View, radius: Int = 20, color: Int = CARD, action: () -> Unit) {
        view.background = RippleDrawable(
            ColorStateList.valueOf(0x22515F8E), shape(color, radius), shape(-1, radius)
        )
        view.isFocusable = true
        view.setOnClickListener { action() }
    }

    fun icon(kind: DashboardIcon, size: Int = 24, tint: Int = PRIMARY): View =
        IconView(context, kind, tint).apply {
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    fun entry(
        title: String,
        summary: String,
        kind: DashboardIcon,
        trailing: View? = null,
        showArrow: Boolean = true,
        action: (() -> Unit)? = null
    ): Entry {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(76)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = shape(CARD)
        }
        val badge = android.widget.FrameLayout(context).apply {
            background = shape(ICON_BACKGROUND, 20)
            addView(icon(kind), android.widget.FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        row.addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)))
        val labels = column()
        labels.addView(text(title, 18f))
        val subtitle = text(summary, 14f, MUTED).apply {
            setPadding(0, dp(3), 0, 0)
        }
        labels.addView(subtitle)
        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(16)
            marginEnd = dp(8)
        })
        if (trailing != null) {
            row.addView(trailing)
        } else if (action != null && showArrow) {
            row.addView(icon(DashboardIcon.NEXT, 20, MUTED))
        }
        if (action != null) clickable(row, action = action)
        return Entry(row, subtitle)
    }

    fun recordCard(title: String, kind: DashboardIcon, action: () -> Unit): Entry {
        val card = column().apply { setPadding(dp(16), dp(12), dp(16), dp(12)) }
        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(icon(kind, 24), LinearLayout.LayoutParams(dp(24), dp(24)))
        top.addView(text(title, 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
        })
        top.addView(icon(DashboardIcon.NEXT, 18, MUTED))
        card.addView(top)
        val subtitle = text("暂无记录", 13f, MUTED).apply { setPadding(0, dp(6), 0, 0) }
        card.addView(subtitle)
        clickable(card, action = action)
        return Entry(card, subtitle)
    }

    fun section(parent: LinearLayout, title: String, body: String) {
        val card = column().apply {
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = shape(CARD)
        }
        card.addView(text(title, 17f))
        card.addView(text(body, 14f, MUTED).apply {
            setPadding(0, dp(8), 0, 0)
            setLineSpacing(dp(5).toFloat(), 1f)
        })
        add(parent, card)
    }

    fun add(parent: LinearLayout, view: View) {
        parent.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })
    }

    fun wakeLogItem(title: String, summary: String, success: Boolean): View {
        val statusColor = if (success) 0xFF287448.toInt() else 0xFFBA1A1A.toInt()
        val item = column()
        val row = LinearLayout(context).apply {
            gravity = Gravity.TOP
            setPadding(dp(4), dp(16), dp(4), dp(16))
        }
        row.addView(View(context).apply {
            background = shape(statusColor, 4)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { topMargin = dp(8) })
        val details = column()
        details.addView(text(title, 16f, statusColor))
        details.addView(text(summary, 13f, MUTED).apply { setPadding(0, dp(4), 0, 0) })
        row.addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(16)
        })
        item.addView(row)
        item.addView(View(context).apply { setBackgroundColor(0xFFDAD9E3.toInt()) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(28) })
        return item
    }

    fun showDialog(
        title: String,
        message: String = "",
        positive: DialogAction = DialogAction("知道了"),
        negative: DialogAction? = null,
        neutral: DialogAction? = null,
        content: View? = null,
        onDismiss: () -> Unit = {}
    ): Dialog {
        activeDialog?.dismiss()
        val dialog = Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        activeDialog = dialog
        val root = column().apply {
            setPadding(dp(24), dp(24), dp(24), dp(16))
            background = shape(DIALOG, 28)
        }
        root.addView(text(title, 24f).apply { isAccessibilityHeading = true })
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHeight = (resources.displayMetrics.heightPixels - dp(240)).coerceAtLeast(dp(64))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            addView(content ?: text(message, 14f, MUTED).apply {
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) })
        val buttons = LinearLayout(context).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        for (action in listOfNotNull(neutral, negative, positive)) {
            buttons.addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                stateListAnimator = null
                elevation = 0f
                translationZ = 0f
                outlineProvider = null
                backgroundTintList = null
                text = action.label
                textSize = 14f
                isAllCaps = false
                setTextColor(PRIMARY)
                minWidth = dp(64)
                minimumWidth = dp(64)
                minHeight = dp(48)
                minimumHeight = dp(48)
                setPadding(dp(12), 0, dp(12), 0)
                clickable(this, 24, DIALOG) {
                    dialog.dismiss()
                    action.onClick()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (buttons.childCount > 0) marginStart = dp(8)
            })
        }
        root.addView(buttons, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) })
        dialog.setContentView(root)
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
            onDismiss()
        }
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.6f)
        }
        dialog.show()
        dialog.window?.setLayout(
            (context.resources.displayMetrics.widthPixels - dp(40)).coerceAtMost(dp(560)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        return dialog
    }

    fun dismissDialog() {
        activeDialog?.dismiss()
    }

    companion object {
        const val BACKGROUND = 0xFFFAF8FF.toInt()
        const val DIALOG = 0xFFE8E7F1.toInt()
        const val CARD = 0xFFEEEDF5.toInt()
        const val ICON_BACKGROUND = 0xFFB2C1F5.toInt()
        const val PRIMARY = 0xFF505F8E.toInt()
        const val TEXT = 0xFF303139.toInt()
        const val MUTED = 0xFF60616C.toInt()
    }
}

enum class DashboardIcon { SERVICE, CAR, SCAN, HISTORY, SHIELD, HELP, NEXT, BACK, BLUETOOTH, BATTERY, EYE }

// 图标仅由 Kotlin 创建，不经 XML 加载。
@SuppressLint("ViewConstructor")
private class IconView(context: Context, private val kind: DashboardIcon, private val tint: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val save = canvas.save()
        val scale = minOf(width, height) / 24f
        canvas.translate((width - 24 * scale) / 2, (height - 24 * scale) / 2)
        canvas.scale(scale, scale)
        path.reset()
        fun line(vararg points: Float) {
            path.moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
        }
        when (kind) {
            DashboardIcon.SERVICE -> {
                canvas.drawRoundRect(6f, 6f, 18f, 18f, 1f, 1f, paint)
                canvas.drawRect(10f, 10f, 14f, 14f, paint)
                for (v in listOf(9f, 15f)) {
                    line(v, 3f, v, 6f); line(v, 18f, v, 21f)
                    line(3f, v, 6f, v); line(18f, v, 21f, v)
                }
            }
            DashboardIcon.CAR -> {
                line(4f, 11f, 6.5f, 5f, 17.5f, 5f, 20f, 11f)
                canvas.drawRoundRect(3f, 11f, 21f, 18f, 2f, 2f, paint)
                line(5f, 18f, 5f, 20f); line(19f, 18f, 19f, 20f)
                line(6f, 14f, 8f, 14f); line(16f, 14f, 18f, 14f)
            }
            DashboardIcon.SCAN -> {
                canvas.drawCircle(12f, 12f, 8.5f, paint)
                canvas.drawArc(7f, 7f, 17f, 17f, 0f, 270f, false, paint)
                line(12f, 12f, 18f, 6f)
                canvas.drawCircle(12f, 12f, 1f, paint)
            }
            DashboardIcon.HISTORY -> {
                canvas.drawArc(4f, 4f, 21f, 21f, 210f, 310f, false, paint)
                line(3f, 5f, 3f, 11f, 9f, 11f)
                line(12f, 8f, 12f, 13f, 16f, 15f)
            }
            DashboardIcon.SHIELD -> {
                line(12f, 3f, 20f, 6f, 20f, 12f)
                path.cubicTo(20f, 16f, 17f, 19f, 12f, 22f)
                path.cubicTo(7f, 19f, 4f, 16f, 4f, 12f)
                line(4f, 12f, 4f, 6f, 12f, 3f)
                line(8f, 12f, 11f, 15f, 16f, 10f)
            }
            DashboardIcon.HELP -> {
                canvas.drawCircle(12f, 12f, 9f, paint)
                path.moveTo(9f, 9f)
                path.cubicTo(9f, 5f, 17f, 6f, 15f, 10f)
                path.cubicTo(14f, 12f, 12f, 11f, 12f, 14f)
                line(12f, 17f, 12f, 17.2f)
            }
            DashboardIcon.NEXT -> line(9f, 6f, 15f, 12f, 9f, 18f)
            DashboardIcon.BACK -> { line(14f, 5f, 7f, 12f, 14f, 19f); line(7f, 12f, 21f, 12f) }
            DashboardIcon.BLUETOOTH -> line(7f, 7f, 17f, 17f, 12f, 22f, 12f, 2f, 17f, 7f, 7f, 17f)
            DashboardIcon.BATTERY -> {
                canvas.drawRoundRect(3f, 6f, 20f, 18f, 2f, 2f, paint)
                line(22f, 10f, 22f, 14f); line(7f, 12f, 16f, 12f)
            }
            DashboardIcon.EYE -> {
                path.moveTo(2f, 12f)
                path.cubicTo(7f, 3f, 17f, 3f, 22f, 12f)
                path.cubicTo(17f, 21f, 7f, 21f, 2f, 12f)
                canvas.drawCircle(12f, 12f, 3f, paint)
            }
        }
        canvas.drawPath(path, paint)
        canvas.restoreToCount(save)
    }
}

/** 保留系统 Switch 的点击、键盘和无障碍语义，仅绘制与卡片匹配的外观。 */
@Suppress("UseSwitchCompatOrMaterialCode")
class DashboardSwitch(context: Context) : Switch(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    init {
        showText = false
        background = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((56 * density).toInt(), (48 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate((width - 52 * density) / 2, (height - 32 * density) / 2)
        canvas.scale(density, density)
        paint.style = Paint.Style.FILL
        paint.color = if (isChecked) DashboardUi.PRIMARY else 0xFFE2E1EB.toInt()
        canvas.drawRoundRect(0f, 0f, 52f, 32f, 16f, 16f, paint)
        if (!isChecked) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = 0xFF7B7B86.toInt()
            canvas.drawRoundRect(1f, 1f, 51f, 31f, 15f, 15f, paint)
        }
        paint.style = Paint.Style.FILL
        paint.color = if (isChecked) DashboardUi.BACKGROUND else 0xFF7B7B86.toInt()
        canvas.drawCircle(if (isChecked) 36f else 16f, 16f, if (isChecked) 12f else 8f, paint)
        canvas.restoreToCount(save)
    }
}
