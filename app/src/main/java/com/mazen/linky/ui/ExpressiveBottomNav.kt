package com.mazen.linky.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.mazen.linky.R
import com.mazen.linky.util.applyType

class ExpressiveBottomNav @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    data class Tab(val iconRes: Int, val label: String)

    var onTabSelected: ((Int) -> Unit)? = null

    private val tabViews = mutableListOf<LinearLayout>()
    private val iconViews = mutableListOf<ImageView>()
    private val labelViews = mutableListOf<TextView>()
    private val labelWidths = mutableListOf<Int>()

    private var selectedIndex = 0
    private var widthAnimator: ValueAnimator? = null

    private val sidePadding = 17.dp
    private val iconSize = 22.dp
    private val iconLabelGap = 8.dp
    private val compactWidthPx get() = (sidePadding * 2) + iconSize

    private val colorTrack by lazy {
        ContextCompat.getColor(context, R.color.primaryContainer)
    }

    private val colorIndicator by lazy {
        ContextCompat.getColor(context, R.color.primary)
    }

    private val colorIconUnselected by lazy {
        ContextCompat.getColor(context, R.color.primary)
    }

    private val colorIconSelected by lazy {
        ContextCompat.getColor(context, R.color.onPrimary)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        setPadding(6.dp, 6.dp, 6.dp, 6.dp)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(colorTrack)
        }
    }

    fun setTabs(tabs: List<Tab>, initiallySelected: Int = 0) {
        removeAllViews()
        tabViews.clear()
        iconViews.clear()
        labelViews.clear()
        labelWidths.clear()
        selectedIndex = initiallySelected.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))

        tabs.forEachIndexed { index, tab ->
            val tabLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                isSelected = (index == selectedIndex)
                setPadding(sidePadding, 0, sidePadding, 0)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f
                    setColor(if (index == selectedIndex) colorIndicator else Color.TRANSPARENT)
                }
                layoutParams = LayoutParams(compactWidthPx, LayoutParams.MATCH_PARENT)
            }

            val icon = ImageView(context).apply {
                setImageResource(tab.iconRes)
                setColorFilter(if (index == selectedIndex) colorIconSelected else colorIconUnselected)
                contentDescription = tab.label
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }

            val label = TextView(context).apply {
                text = tab.label
                setTextColor(if (index == selectedIndex) colorIconSelected else colorIconUnselected)
                textSize = 14f
                maxLines = 1
                isSingleLine = true

                applyType(com.mazen.linky.util.TypeRole.Title)

                visibility = VISIBLE
                alpha = if (index == selectedIndex) 1f else 0f
                layoutParams = LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
                ).apply { marginStart = iconLabelGap }
            }

            label.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            labelWidths += label.measuredWidth + 4.dp

            if (index != selectedIndex) {
                label.visibility = GONE
            }

            tabLayout.addView(icon)
            tabLayout.addView(label)
            tabLayout.setOnClickListener { selectTab(index, animate = true) }

            addView(tabLayout)
            tabViews += tabLayout
            iconViews += icon
            labelViews += label
        }

        applyWidths(selectedIndex, animate = false)
    }

    fun selectTab(index: Int, animate: Boolean = true) {
        if (index !in tabViews.indices) return
        if (index == selectedIndex) return
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        val previous = selectedIndex
        selectedIndex = index
        applyWidths(index, animate)
        animateColors(previous, index, animate)
        onTabSelected?.invoke(index)
    }

    private fun expandedWidth(index: Int) = compactWidthPx + iconLabelGap + labelWidths[index] + 12.dp

    private fun applyWidths(selected: Int, animate: Boolean) {
        val targetWidths = tabViews.indices.map { if (it == selected) expandedWidth(it) else compactWidthPx }
        val currentWidths = tabViews.map { tabView -> tabView.width.takeIf { w -> w > 0 } ?: compactWidthPx }

        if (!animate) {
            tabViews.forEachIndexed { i, v ->
                v.layoutParams = (v.layoutParams as LayoutParams).apply { width = targetWidths[i] }
            }
            requestLayout()
            return
        }

        widthAnimator?.cancel()
        widthAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                tabViews.forEachIndexed { i, v ->
                    val w = (currentWidths[i] + (targetWidths[i] - currentWidths[i]) * f).toInt()
                    v.layoutParams = (v.layoutParams as LayoutParams).apply { width = w }
                }
                requestLayout()
            }
            start()
        }
    }

    private fun animateColors(previous: Int, selected: Int, animate: Boolean) {
        tabViews[previous].isSelected = false
        tabViews[selected].isSelected = true

        val duration = if (animate) 260L else 0L
        val evaluator = ArgbEvaluator()

        crossfadePill(
            tabViews[previous], iconViews[previous], labelViews[previous],
            fromBg = colorIndicator, toBg = Color.TRANSPARENT,
            fromIcon = colorIconSelected, toIcon = colorIconUnselected,
            showLabel = false, duration = duration, evaluator = evaluator
        )
        crossfadePill(
            tabViews[selected], iconViews[selected], labelViews[selected],
            fromBg = Color.TRANSPARENT, toBg = colorIndicator,
            fromIcon = colorIconUnselected, toIcon = colorIconSelected,
            showLabel = true, duration = duration, evaluator = evaluator
        )
    }

    private fun crossfadePill(
        tab: LinearLayout, icon: ImageView, label: TextView,
        fromBg: Int, toBg: Int, fromIcon: Int, toIcon: Int,
        showLabel: Boolean, duration: Long, evaluator: ArgbEvaluator
    ) {
        val bg = tab.background as GradientDrawable

        if (showLabel) label.visibility = VISIBLE

        if (duration == 0L) {
            bg.setColor(toBg)
            icon.setColorFilter(toIcon)
            label.setTextColor(toIcon)
            label.alpha = if (showLabel) 1f else 0f
            if (!showLabel) label.visibility = GONE
            return
        }

        ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            addUpdateListener { va ->
                if (tab.isSelected != showLabel) return@addUpdateListener
                val f = va.animatedValue as Float
                val currentColor = evaluator.evaluate(f, fromIcon, toIcon) as Int
                bg.setColor(evaluator.evaluate(f, fromBg, toBg) as Int)
                icon.setColorFilter(currentColor)
                label.setTextColor(currentColor)
                label.alpha = if (showLabel) f else 1f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!showLabel && !tab.isSelected) label.visibility = GONE
                }
            })
            start()
        }
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
