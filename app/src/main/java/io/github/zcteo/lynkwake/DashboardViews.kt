package io.github.zcteo.lynkwake

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** XML 卡片属性与内部视图的轻量绑定，仍使用原生控件。 */
class DashboardEntry @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs, 0, entryStyle(context, attrs)) {
    val title: TextView
    val subtitle: TextView
    val icon: ImageView
    private val arrow: ImageView

    init {
        val values = context.obtainStyledAttributes(attrs, R.styleable.DashboardEntry)
        try {
            val compact = values.getBoolean(R.styleable.DashboardEntry_entryCompact, false)
            LayoutInflater.from(context).inflate(
                if (compact) R.layout.item_record_content else R.layout.item_entry_content, this, true
            )
            title = findViewById(R.id.entry_title)
            subtitle = findViewById(R.id.entry_summary)
            icon = findViewById(R.id.entry_icon)
            arrow = findViewById(R.id.entry_arrow)
            title.text = values.getText(R.styleable.DashboardEntry_entryTitle) ?: ""
            if (values.hasValue(R.styleable.DashboardEntry_entrySummary)) {
                subtitle.text = values.getText(R.styleable.DashboardEntry_entrySummary)
            }
            icon.setImageResource(values.getResourceId(R.styleable.DashboardEntry_entryIcon, 0))
            showArrow(values.getBoolean(R.styleable.DashboardEntry_entryArrow, false))
        } finally {
            values.recycle()
        }
    }

    fun showArrow(show: Boolean) {
        arrow.visibility = if (show) VISIBLE else GONE
    }
}

private fun entryStyle(context: Context, attrs: AttributeSet?): Int {
    val values = context.obtainStyledAttributes(attrs, R.styleable.DashboardEntry)
    return try {
        if (values.getBoolean(R.styleable.DashboardEntry_entryCompact, false)) {
            R.style.RecordContainer
        } else {
            R.style.EntryContainer
        }
    } finally {
        values.recycle()
    }
}

class DashboardSection @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs, 0, R.style.SectionContainer) {
    val title: TextView
    val body: TextView

    init {
        LayoutInflater.from(context).inflate(R.layout.item_section, this, true)
        title = findViewById(R.id.section_title)
        body = findViewById(R.id.section_body)
        val values = context.obtainStyledAttributes(attrs, R.styleable.DashboardSection)
        try {
            title.text = values.getText(R.styleable.DashboardSection_sectionTitle) ?: ""
            body.text = values.getText(R.styleable.DashboardSection_sectionBody) ?: ""
        } finally {
            values.recycle()
        }
    }
}

/** 保留系统 Switch 的交互、键盘和无障碍语义，外观交给 drawable 资源。 */
@Suppress("UseSwitchCompatOrMaterialCode")
class DashboardSwitch @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    Switch(context, attrs) {
    private val artwork = requireNotNull(context.getDrawable(R.drawable.switch_state))

    init {
        showText = false
        background = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resources.getDimension(R.dimen.switch_width).toInt(),
            resources.getDimension(R.dimen.switch_height).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        val trackWidth = resources.getDimension(R.dimen.switch_track_width)
        val trackHeight = resources.getDimension(R.dimen.switch_track_height)
        val save = canvas.save()
        canvas.translate((width - trackWidth) / 2, (height - trackHeight) / 2)
        artwork.state = drawableState
        artwork.setBounds(0, 0, trackWidth.toInt(), trackHeight.toInt())
        artwork.draw(canvas)
        canvas.restoreToCount(save)
    }
}

/** 仅保留运行时屏幕高度约束；间距和最大高度策略来自资源。 */
class DialogScrollView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ScrollView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxHeight = (resources.displayMetrics.heightPixels -
            resources.getDimensionPixelSize(R.dimen.dialog_reserved_height))
            .coerceAtLeast(resources.getDimensionPixelSize(R.dimen.dialog_min_content_height))
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
    }
}
