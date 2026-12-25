import android.graphics.RectF
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.google.android.material.card.MaterialCardView
import java.util.WeakHashMap

/**
 * Material 3 Expressive grouped list: large radius on the outer corners of the group,
 * small radius where neighbouring cards meet.
 *
 * selected = true  -> the card "pops out" of the group: all four corners use the outer radius.
 */
private fun MaterialCardView.groupedCorners(
    position: Int,
    itemCount: Int,
    outerDp: Float,
    innerDp: Float,
    selected: Boolean
): FloatArray {
    val density = resources.displayMetrics.density
    val outer = outerDp * density
    val inner = innerDp * density

    if (selected) {
        val h = height
        val pill = if (h > 0) h / 2f else 28f * density
        return floatArrayOf(pill, pill, pill, pill)
    }

    val top = if (position == 0) outer else inner
    val bottom = if (position == itemCount - 1) outer else inner
    return floatArrayOf(top, top, bottom, bottom) // TL, TR, BL, BR
}


private fun MaterialCardView.currentCorners(): FloatArray {
    val b = RectF(0f, 0f, width.toFloat(), height.toFloat())
    val m = shapeAppearanceModel
    return floatArrayOf(
        m.topLeftCornerSize.getCornerSize(b),
        m.topRightCornerSize.getCornerSize(b),
        m.bottomLeftCornerSize.getCornerSize(b),
        m.bottomRightCornerSize.getCornerSize(b)
    )
}

private fun MaterialCardView.setCorners(c: FloatArray) {
    shapeAppearanceModel = shapeAppearanceModel.toBuilder()
        .setTopLeftCornerSize(c[0].coerceAtLeast(0f))
        .setTopRightCornerSize(c[1].coerceAtLeast(0f))
        .setBottomLeftCornerSize(c[2].coerceAtLeast(0f))
        .setBottomRightCornerSize(c[3].coerceAtLeast(0f))
        .build()
}

private val morphs = WeakHashMap<MaterialCardView, SpringAnimation>()

/** Instant (no animation) — use inside a normal bind. */
fun MaterialCardView.applyGroupedShape(
    position: Int,
    itemCount: Int,
    outerDp: Float = 28f,
    innerDp: Float = 6f,
    selected: Boolean = false
) {
    morphs.remove(this)?.cancel()
    val to = groupedCorners(position, itemCount, outerDp, innerDp, selected)
    if (!to.contentEquals(currentCorners())) setCorners(to)
}

/** Same target shape, but the corners SPRING there from wherever they are now (M3E shape morph). */
fun MaterialCardView.morphGroupedShape(
    position: Int,
    itemCount: Int,
    outerDp: Float = 28f,
    innerDp: Float = 6f,
    selected: Boolean = false
) {
    val to = groupedCorners(position, itemCount, outerDp, innerDp, selected)
    morphs.remove(this)?.cancel()

    val from = currentCorners()
    if (!isLaidOut || from.indices.all { from[it] == to[it] }) {
        setCorners(to)
        return
    }

    val anim = SpringAnimation(FloatValueHolder(0f))
    anim.spring = SpringForce(1f)
        .setStiffness(500f)      // أسرع شوية من الـ default
        .setDampingRatio(0.9f)   // overshoot خفيف جدًا عشان الزوايا ما تتذبذبش
    anim.setMinimumVisibleChange(1f / 500f)
    anim.addUpdateListener { _, t, _ ->
        setCorners(FloatArray(4) { from[it] + (to[it] - from[it]) * t })
    }
    anim.addEndListener { _, canceled, _, _ ->
        if (morphs[this] === anim) morphs.remove(this)
        if (!canceled) setCorners(to)
    }
    morphs[this] = anim
    anim.start()
}

// DownloadsAdapter.onBindViewHolder:
//   (holder.itemView as MaterialCardView).applyGroupedShape(position, itemCount)
//
// ResolutionAdapter.onBindViewHolder (card inside the video card uses a smaller outer radius):
//   holder.card.applyGroupedShape(position, itemCount, outerDp = 20f, selected = ...)
