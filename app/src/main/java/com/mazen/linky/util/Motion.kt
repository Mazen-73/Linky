package com.mazen.linky.util

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.WeakHashMap

/**
 * Material 3 Expressive motion: everything is a SPRING, not a duration + curve.
 *
 *  - Spatial springs (position / scale / size) are allowed to overshoot -> that's the "bounce".
 *  - Effects springs (alpha / color) never overshoot (damping = 1).
 *
 * Values follow the M3 Expressive motion-scheme tokens.
 *
 * Needs:  implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
 */
object Motion {
    class Spec(val stiffness: Float, val damping: Float)

    // Spatial (expressive scheme: bouncy)
    val SpatialFast = Spec(800f, 0.6f)
    val SpatialDefault = Spec(380f, 0.8f)
    val SpatialSlow = Spec(200f, 0.8f)

    // Effects (no overshoot)
    val EffectsFast = Spec(3800f, 1f)
    val EffectsDefault = Spec(1600f, 1f)
    val EffectsSlow = Spec(800f, 1f)
}

private val running = WeakHashMap<View, HashMap<DynamicAnimation.ViewProperty, SpringAnimation>>()
private val generation = WeakHashMap<View, Int>()

fun View.dp(value: Float): Float = value * resources.displayMetrics.density

/** Run (or retarget) one spring on one property. Starting a new one cancels the old one. */
fun View.spring(
    property: DynamicAnimation.ViewProperty,
    to: Float,
    spec: Motion.Spec,
    velocity: Float = 0f,
    onEnd: ((canceled: Boolean) -> Unit)? = null
) {
    val map = running.getOrPut(this) { HashMap() }
    map[property]?.cancel()
    val anim = SpringAnimation(this, property)
    anim.spring = SpringForce(to)
        .setStiffness(spec.stiffness)
        .setDampingRatio(spec.damping)
    anim.setStartVelocity(velocity)
    anim.addEndListener { _, canceled, _, _ ->
        if (map[property] === anim) map.remove(property)
        onEnd?.invoke(canceled)
    }
    map[property] = anim
    anim.start()
}

fun View.cancelSprings() {
    generation[this] = (generation[this] ?: 0) + 1
    running.remove(this)?.values?.toList()?.forEach { it.cancel() }
}

/** Snap back to the neutral visual state (use before reusing a recycled view). */
fun View.resetMotion() {
    cancelSprings()
    alpha = 1f
    scaleX = 1f
    scaleY = 1f
    translationX = 0f
    translationY = 0f
}

/** Entrance: fades in (effects) while scaling + sliding up (spatial, with overshoot). */
fun View.springIn(
    fromScale: Float = 0.9f,
    fromTranslationY: Float = dp(24f),
    delay: Long = 0L,
    spatial: Motion.Spec = Motion.SpatialDefault
) {
    cancelSprings()
    val gen = generation[this] ?: 0
    alpha = 0f
    scaleX = fromScale
    scaleY = fromScale
    translationY = fromTranslationY
    val start = {
        // a newer animation took over while we were waiting -> do nothing
        if ((generation[this] ?: 0) == gen) {
            spring(DynamicAnimation.ALPHA, 1f, Motion.EffectsDefault)
            spring(DynamicAnimation.SCALE_X, 1f, spatial)
            spring(DynamicAnimation.SCALE_Y, 1f, spatial)
            spring(DynamicAnimation.TRANSLATION_Y, 0f, spatial)
        }
    }
    if (delay > 0) postDelayed({ start() }, delay) else start()
}

fun View.showSpring(
    fromScale: Float = 0.9f,
    fromTranslationY: Float = dp(24f),
    delay: Long = 0L,
    spatial: Motion.Spec = Motion.SpatialDefault
) {
    visibility = View.VISIBLE
    springIn(fromScale, fromTranslationY, delay, spatial)
}

/** Exit: quick fade + slight shrink, then GONE. No-op if the view isn't visible. */
fun View.hideSpring(toScale: Float = 0.92f) {
    if (visibility != View.VISIBLE) return
    cancelSprings()
    spring(DynamicAnimation.SCALE_X, toScale, Motion.EffectsFast)
    spring(DynamicAnimation.SCALE_Y, toScale, Motion.EffectsFast)
    spring(DynamicAnimation.ALPHA, 0f, Motion.EffectsFast) { canceled ->
        if (!canceled) {
            visibility = View.GONE
            // leave the view neutral so any later plain `visibility = VISIBLE` still looks right
            alpha = 1f; scaleX = 1f; scaleY = 1f; translationX = 0f; translationY = 0f
        }
    }
}

/** Pop: jump to a smaller scale, then spring back with overshoot. */
fun View.bounce(from: Float = 0.92f) {
    cancelSprings()
    scaleX = from
    scaleY = from
    spring(DynamicAnimation.SCALE_X, 1f, Motion.SpatialFast)
    spring(DynamicAnimation.SCALE_Y, 1f, Motion.SpatialFast)
}

/**
 * Soft "press-in" pulse WITHOUT jumping: the view stays at scale 1 and is just kicked with a
 * velocity, so the spring dips a little and settles with overshoot.
 */
fun View.pulse(velocity: Float = -2.5f) {
    spring(DynamicAnimation.SCALE_X, 1f, Motion.SpatialFast, velocity)
    spring(DynamicAnimation.SCALE_Y, 1f, Motion.SpatialFast, velocity)
}

/**
 * Staggered entrance for a whole screen without knowing its ids:
 * walks down through single-child wrappers (ScrollView -> LinearLayout ...) and springs in
 * every visible direct child, top to bottom.
 */
fun View.staggerChildrenIn(baseDelay: Long = 40L, step: Long = 55L) {
    var container: View = this
    while (container is ViewGroup && container.childCount == 1) container = container.getChildAt(0)
    val kids = (container as? ViewGroup)
        ?.let { g -> (0 until g.childCount).map { g.getChildAt(it) } }
        ?.filter { it.visibility == View.VISIBLE && it.alpha == 1f }
        ?: listOf(container)
    kids.staggerIn(baseDelay, step, fromScale = 0.96f)
}

/** Error shake driven by a very under-damped spring (feels physical, not canned). */
fun View.springShake() {
    cancelSprings()
    translationX = dp(18f)
    spring(DynamicAnimation.TRANSLATION_X, 0f, Motion.Spec(900f, 0.22f))
}

/** Press-and-release feedback: shrinks while held, springs back with overshoot on release. */
@SuppressLint("ClickableViewAccessibility")
fun View.expressivePress(pressedScale: Float = 0.94f) {
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.spring(DynamicAnimation.SCALE_X, pressedScale, Motion.SpatialFast)
                v.spring(DynamicAnimation.SCALE_Y, pressedScale, Motion.SpatialFast)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.spring(DynamicAnimation.SCALE_X, 1f, Motion.SpatialFast)
                v.spring(DynamicAnimation.SCALE_Y, 1f, Motion.SpatialFast)
            }
        }
        false // never consume: clicks / long-clicks still work
    }
}

/** Cascade a list of views in, one after another. */
fun List<View>.staggerIn(baseDelay: Long = 80L, step: Long = 45L, fromScale: Float = 0.94f) {
    forEachIndexed { i, v ->
        v.springIn(fromScale = fromScale, fromTranslationY = v.dp(16f), delay = baseDelay + i * step)
    }
}