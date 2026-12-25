package com.mazen.linky.ui.home

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.recyclerview.widget.RecyclerView
import applyGroupedShape
import com.google.android.material.card.MaterialCardView
import com.mazen.linky.R
import com.mazen.linky.model.FormatOption
import com.mazen.linky.util.FileUtils
import com.mazen.linky.util.Motion
import com.mazen.linky.util.applyExpressiveType
import com.mazen.linky.util.cancelSprings
import com.mazen.linky.util.dp
import com.mazen.linky.util.pulse
import com.mazen.linky.util.resetMotion
import com.mazen.linky.util.spring
import com.mazen.linky.util.springIn
import morphGroupedShape

class ResolutionAdapter(
    private val options: List<FormatOption>,
    private var selectedPosition: Int = 0,
    private val onSelected: (FormatOption) -> Unit
) : RecyclerView.Adapter<ResolutionAdapter.ResolutionViewHolder>() {

    companion object {
        private const val PAYLOAD_SELECTION = "selection"
    }

    private var lastAnimatedPosition = -1

    inner class ResolutionViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val card: MaterialCardView = itemView.findViewById(R.id.resolutionCard)
        val label: TextView = itemView.findViewById(R.id.resolutionLabelText)
        val size: TextView = itemView.findViewById(R.id.resolutionSizeText)
        val checkIcon: ImageView = itemView.findViewById(R.id.checkIcon)
        init { itemView.applyExpressiveType() }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ResolutionViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_resolution, parent, false)
        return ResolutionViewHolder(view)
    }

    override fun onBindViewHolder(holder: ResolutionViewHolder, position: Int) {
        val option = options[position]
        holder.label.text = option.label

        // تطبيق شكل الكارت المتصل (20dp للأطراف الخارجية)
        holder.card.applyGroupedShape(position, itemCount, outerDp = 20f, selected = position == selectedPosition)

        if (option.sizeBytes != null && option.sizeBytes > 0) {
            holder.size.visibility = View.VISIBLE
            holder.size.text = FileUtils.formatSize(option.sizeBytes)
        } else {
            holder.size.visibility = View.GONE
        }

        // الحالة بدون أنيميشن (bind عادي)
        bindSelection(holder, position == selectedPosition, animate = false)

        holder.itemView.setOnClickListener {
            val clickedPos = holder.adapterPosition
            if (clickedPos != RecyclerView.NO_POSITION && clickedPos != selectedPosition) {
                val previous = selectedPosition
                selectedPosition = clickedPos
                // payload = تحديث جزئي من غير crossfade الافتراضي بتاع RecyclerView
                notifyItemChanged(previous, PAYLOAD_SELECTION)
                notifyItemChanged(selectedPosition, PAYLOAD_SELECTION)
                onSelected(options[clickedPos])
            }
        }


        // دخول متتابع بـ spring لأول مرة بس
        if (position > lastAnimatedPosition) {
            lastAnimatedPosition = position
            holder.itemView.springIn(
                fromScale = 0.94f,
                fromTranslationY = holder.itemView.dp(16f),
                delay = 140L + position.coerceAtMost(6) * 40L
            )
        } else {
            holder.itemView.resetMotion()
        }
    }

    override fun onBindViewHolder(
        holder: ResolutionViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_SELECTION)) {
            bindSelection(holder, position == selectedPosition, animate = true)
            // المختار "يطلع" من المجموعة: كل زواياه تتحول لـ 20dp بـ spring
            holder.card.morphGroupedShape(
                position, itemCount, outerDp = 20f, selected = position == selectedPosition
            )
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    private fun bindSelection(holder: ResolutionViewHolder, selected: Boolean, animate: Boolean) {
        holder.card.isChecked = selected
        val icon = holder.checkIcon
        icon.cancelSprings()
        icon.visibility = View.VISIBLE

        if (!animate) {
            icon.alpha = if (selected) 1f else 0f
            val scale = if (selected) 1f else 0.4f
            icon.scaleX = scale
            icon.scaleY = scale
            return
        }

        if (selected) {
            holder.card.pulse() // غمزة صغيرة من غير قفزة
            icon.spring(DynamicAnimation.ALPHA, 1f, Motion.EffectsDefault)
            icon.spring(DynamicAnimation.SCALE_X, 1f, Motion.SpatialFast)
            icon.spring(DynamicAnimation.SCALE_Y, 1f, Motion.SpatialFast)
        } else {
            icon.spring(DynamicAnimation.ALPHA, 0f, Motion.EffectsFast)
            icon.spring(DynamicAnimation.SCALE_X, 0.4f, Motion.EffectsFast)
            icon.spring(DynamicAnimation.SCALE_Y, 0.4f, Motion.EffectsFast)
        }
    }

    override fun onViewRecycled(holder: ResolutionViewHolder) {
        holder.itemView.resetMotion()
        holder.checkIcon.cancelSprings()
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = options.size
}
