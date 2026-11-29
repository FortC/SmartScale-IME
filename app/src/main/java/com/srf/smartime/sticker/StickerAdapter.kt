package com.srf.smartime.sticker

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.srf.smartime.R
import com.srf.smartime.sticker.data.StickerItem

/**
 * 通用无限制表情包网格适配器（键盘面板与独立表情包管理页共用）。
 */
class StickerAdapter(
    private val showTagCaption: Boolean,
    private val onClick: (StickerItem) -> Unit,
    private val onLongClick: ((StickerItem) -> Unit)? = null
) : RecyclerView.Adapter<StickerAdapter.Holder>() {

    private val items = ArrayList<StickerItem>()

    fun submitList(newItems: List<StickerItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_sticker, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        StickerImageLoader.loadInto(holder.ivThumb, item, targetPx = if (showTagCaption) 260 else 190)
        holder.tvGifBadge.visibility = if (item.isAnimated) View.VISIBLE else View.GONE
        if (showTagCaption) {
            holder.tvTag.visibility = View.VISIBLE
            holder.tvTag.text = item.tags.ifBlank { item.category }
        } else {
            holder.tvTag.visibility = View.GONE
        }
        holder.itemView.setOnClickListener { onClick(item) }
        holder.itemView.setOnLongClickListener {
            onLongClick?.invoke(item)
            onLongClick != null
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val ivThumb: ImageView = view.findViewById(R.id.iv_sticker_thumb)
        val tvGifBadge: TextView = view.findViewById(R.id.tv_gif_badge)
        val tvTag: TextView = view.findViewById(R.id.tv_sticker_tag)
    }
}
