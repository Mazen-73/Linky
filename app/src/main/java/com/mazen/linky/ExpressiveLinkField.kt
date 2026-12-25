package com.mazen.linky

import android.content.res.ColorStateList
import android.provider.Settings
import android.view.View
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

/**
 * Material 3 Expressive style treatment for an outlined TextInputLayout:
 * the pill morphs into a rounded rectangle on focus, the outline thickens,
 * the container picks up a primary tint, and the trailing icon pops on change.
 */
class ExpressiveLinkField(private val layout: TextInputLayout) {

    private val context = layout.context
    private val input = requireNotNull(layout.editText)
    private val density = context.resources.displayMetrics.density

    private val primary = color(R.color.primary)
    private val outline = color(R.color.onSurfaceVariant)
    private val container = color(R.color.surfaceContainerLow)

    // 0 = resting, 1 = focused.
    private val shape = FloatValueHolder(0f)
    private val effects = FloatValueHolder(0f)

    // Expressive fast spatial (bounces) and default effects (no bounce).
    private val shapeSpring = spring(shape, 800f, 0.6f, ::renderShape)
    private val effectsSpring = spring(effects, 1600f, 1f, ::renderEffects)

    private var showingClear: Boolean? = null

    fun attach() {
        layout.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        layout.setBoxStrokeColorStateList(
            ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(primary, outline)
            )
        )
        // Keep the clear button visible while an error is shown.
        layout.errorIconDrawable = null

        input.setOnFocusChangeListener { _, focused -> animateFocus(focused) }
        val start = if (input.hasFocus()) 1f else 0f
        shape.value = start
        effects.value = start
        renderShape(start)
        renderEffects(start)
    }

    /** Shows an error message with a springy horizontal shake. */
    fun showError(message: CharSequence) {
        layout.error = message
        if (!motionEnabled()) return
        SpringAnimation(layout, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring.stiffness = 900f
            spring.dampingRatio = 0.25f
            setStartVelocity(1200f * density)
            start()
        }
    }

    fun popIfChanged(showsClear: Boolean) {
        val changed = showingClear != null && showingClear != showsClear
        showingClear = showsClear
        if (!changed || !motionEnabled()) return
        val icon = layout.findViewById<View>(
            com.google.android.material.R.id.text_input_end_icon
        )
        pop(icon, DynamicAnimation.SCALE_X)
        pop(icon, DynamicAnimation.SCALE_Y)
    }

    private fun animateFocus(focused: Boolean) {
        val target = if (focused) 1f else 0f
        if (motionEnabled()) {
            shapeSpring.animateToFinalPosition(target)
            effectsSpring.animateToFinalPosition(target)
        } else {
            shapeSpring.cancel()
            effectsSpring.cancel()
            shape.value = target
            effects.value = target
            renderShape(target)
            renderEffects(target)
        }
    }

    // 28dp (pill) to 16dp. Unclamped so the spring can overshoot.
    private fun renderShape(value: Float) {
        val radius = (28f - 12f * value) * density
        layout.setBoxCornerRadii(radius, radius, radius, radius)
    }

    private fun renderEffects(value: Float) {
        val t = value.coerceIn(0f, 1f)
        val width = dp(1f + 2f * t)
        layout.boxStrokeWidth = width
        layout.boxStrokeWidthFocused = width
        layout.boxBackgroundColor = MaterialColors.layer(container, primary, 0.08f * t)
    }

    private fun spring(
        holder: FloatValueHolder,
        stiffness: Float,
        damping: Float,
        render: (Float) -> Unit
    ): SpringAnimation = SpringAnimation(holder).apply {
        spring = SpringForce().setStiffness(stiffness).setDampingRatio(damping)
        minimumVisibleChange = DynamicAnimation.MIN_VISIBLE_CHANGE_ALPHA
        addUpdateListener { _, value, _ -> render(value) }
    }

    private fun pop(view: View, property: DynamicAnimation.ViewProperty) {
        SpringAnimation(view, property, 1f).apply {
            spring.stiffness = 800f
            spring.dampingRatio = 0.6f
            setStartValue(0.5f)
            start()
        }
    }

    private fun motionEnabled() = Settings.Global.getFloat(
        context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
    ) != 0f

    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private fun dp(value: Float) = (value * density).roundToInt()
}