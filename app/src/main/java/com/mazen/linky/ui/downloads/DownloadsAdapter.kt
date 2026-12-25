package com.mazen.linky.ui.downloads

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import applyGroupedShape
import morphGroupedShape
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.android.material.card.MaterialCardView
import com.google.android.material.imageview.ShapeableImageView
import com.mazen.linky.R
import com.mazen.linky.model.DownloadedFile
import com.mazen.linky.util.FileUtils
import com.mazen.linky.util.applyExpressiveType
import com.mazen.linky.util.dp
import com.mazen.linky.util.expressivePress
import com.mazen.linky.util.resetMotion
import java.io.File

class DownloadsAdapter(
    private val list: List<DownloadedFile>,
    private val onClick: (DownloadedFile) -> Unit,
    private val onLongClick: (DownloadedFile, Int, View) -> Unit
) : RecyclerView.Adapter<DownloadsAdapter.DownloadViewHolder>() {

    inner class DownloadViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val thumbnail: ShapeableImageView = itemView.findViewById(R.id.fileThumbnail)
        val name: TextView = itemView.findViewById(R.id.fileNameText)
        val sizeBadge: TextView = itemView.findViewById(R.id.fileSizeBadge)
        val typeBadge: TextView = itemView.findViewById(R.id.fileTypeBadge)
        private var thumbRounded: Boolean? = null

        init { itemView.applyExpressiveType() }

        fun setThumbRounded(rounded: Boolean) {
            if (thumbRounded == rounded) return   // don't rebuild the shape on every bind
            thumbRounded = rounded
            thumbnail.shapeAppearanceModel = thumbnail.shapeAppearanceModel.toBuilder()
                .setAllCornerSizes(if (rounded) itemView.dp(12f) else 0f)
                .build()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DownloadViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_download, parent, false)
        view.expressivePress(0.97f)
        return DownloadViewHolder(view)
    }

    override fun onBindViewHolder(holder: DownloadViewHolder, position: Int) {
        val item = list[position]
        holder.itemView.resetMotion()
        (holder.itemView as MaterialCardView).applyGroupedShape(position, itemCount)
        holder.name.text = item.name

        holder.sizeBadge.text = FileUtils.formatSize(item.sizeBytes)
        holder.typeBadge.text = if (item.isAudio) "MP3" else "MP4"

        if (!item.isAudio) {
            holder.thumbnail.scaleType = ImageView.ScaleType.CENTER_CROP
            holder.thumbnail.background =
                ContextCompat.getDrawable(holder.itemView.context, R.drawable.bg_thumb_placeholder)
            holder.setThumbRounded(true)

            val px = holder.itemView.dp(72f).toInt() // = thumbnail size in item_download.xml
            Glide.with(holder.itemView.context)
                .load(File(item.path))
                .override(px, px)
                .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                .placeholder(R.drawable.ic_video)
                .error(R.drawable.ic_video)
                .into(holder.thumbnail)
        } else {
            Glide.with(holder.itemView.context).clear(holder.thumbnail)
            holder.thumbnail.scaleType = ImageView.ScaleType.FIT_CENTER
            holder.thumbnail.background = null
            holder.setThumbRounded(false)
            holder.thumbnail.setImageResource(R.drawable.ic_music)
        }

        holder.itemView.setOnClickListener { onClick(item) }

        holder.itemView.setOnLongClickListener {
            onLongClick(item, holder.adapterPosition, holder.itemView)
            true
        }
    }

    override fun onBindViewHolder(
        holder: DownloadViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains("shape")) {
            (holder.itemView as MaterialCardView).morphGroupedShape(position, itemCount)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onViewRecycled(holder: DownloadViewHolder) {
        holder.itemView.resetMotion()
        Glide.with(holder.itemView.context).clear(holder.thumbnail)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = list.size
}
