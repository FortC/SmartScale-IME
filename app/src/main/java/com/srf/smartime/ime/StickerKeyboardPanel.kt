package com.srf.smartime.ime

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.srf.smartime.R
import com.srf.smartime.SmartImeApp
import com.srf.smartime.sticker.StickerAdapter
import com.srf.smartime.sticker.data.StickerItem

/**
 * 输入法内嵌无限制本地表情包面板：
 * 支持无限滚动本地收藏、按分类切换、一键直发 GIF/静态图、快速跳入 DIY 制图与批量导入管理。
 */
class StickerKeyboardPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface StickerPanelListener {
        fun onStickerSelected(sticker: StickerItem)
        fun onCloseStickerPanel()
        fun onOpenStickerManager()
        fun onOpenDiyFromPanel()
    }

    var listener: StickerPanelListener? = null

    private val density = resources.displayMetrics.density
    private val categoryContainer: LinearLayout
    private val recyclerView: RecyclerView
    private val emptyView: TextView
    private val adapter: StickerAdapter

    private var selectedCategory: String = CAT_RECENT

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.panel_sticker, this, true)

        categoryContainer = findViewById(R.id.ll_sticker_categories)
        recyclerView = findViewById(R.id.rv_ime_stickers)
        emptyView = findViewById(R.id.tv_panel_empty)

        adapter = StickerAdapter(
            showTagCaption = false,
            onClick = { item -> listener?.onStickerSelected(item) }
        )
        recyclerView.layoutManager = GridLayoutManager(context, 4)
        recyclerView.adapter = adapter

        findViewById<View>(R.id.btn_panel_diy).setOnClickListener {
            listener?.onOpenDiyFromPanel()
        }
        findViewById<View>(R.id.btn_panel_manage).setOnClickListener {
            listener?.onOpenStickerManager()
        }
        findViewById<View>(R.id.btn_panel_back_kb).setOnClickListener {
            listener?.onCloseStickerPanel()
        }
    }

    fun reloadStickers() {
        val repo = SmartImeApp.from(context).stickerRepository
        val categories = ArrayList<String>().apply {
            add(CAT_RECENT)
            add(CAT_ALL)
            addAll(repo.getAllCategories())
        }
        if (selectedCategory !in categories) {
            selectedCategory = CAT_RECENT
        }

        categoryContainer.removeAllViews()
        for (cat in categories) {
            val isSelected = (cat == selectedCategory)
            val tv = TextView(context).apply {
                text = cat
                textSize = 12f
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (isSelected) Color.parseColor("#1D4ED8") else Color.parseColor("#475569"))
                setPadding(dp(9), dp(4), dp(9), dp(4))
                background = GradientDrawable().apply {
                    setColor(if (isSelected) Color.parseColor("#DBEAFE") else Color.TRANSPARENT)
                    cornerRadius = dp(12).toFloat()
                }
                setOnClickListener {
                    selectedCategory = cat
                    reloadStickers()
                }
            }
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(4)
            }
            categoryContainer.addView(tv, lp)
        }

        val items = when (selectedCategory) {
            CAT_RECENT -> repo.getRecentStickers(limit = 120)
            CAT_ALL -> repo.getAllStickers()
            else -> repo.getStickersByCategory(selectedCategory)
        }
        adapter.submitList(items)
        emptyView.visibility = if (items.isEmpty()) VISIBLE else GONE
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        private const val CAT_RECENT = "常用"
        private const val CAT_ALL = "全部"
    }
}
