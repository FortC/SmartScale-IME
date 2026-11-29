package com.srf.smartime.ime

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.srf.smartime.R
import com.srf.smartime.SmartImeApp
import com.srf.smartime.clipboard.ClipboardItem
import com.srf.smartime.clipboard.QuickPhraseItem

/**
 * 内嵌输入法剪贴板历史 & 常用短语面板：
 * - 剪贴板历史：自动归档复制内容，支持一键上屏、置顶（防清理）、单条删除、清空非置顶
 * - 常用短语：内置高频快捷回复，并支持一键把当前剪贴板文本收藏为永久常用语
 */
class ClipboardKeyboardPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface ClipboardPanelListener {
        fun onInsertTextFromPanel(text: String)
        fun onCloseClipboardPanel()
    }

    private enum class Tab { CLIPBOARD, PHRASES }

    var listener: ClipboardPanelListener? = null

    private var activeTab = Tab.CLIPBOARD
    private val density = resources.displayMetrics.density

    private val rootBg: View
    private val headerBg: View
    private val tabHistory: TextView
    private val tabPhrases: TextView
    private val btnAction: TextView
    private val recyclerView: RecyclerView
    private val emptyView: TextView

    private val clipItems = ArrayList<ClipboardItem>()
    private val phraseItems = ArrayList<QuickPhraseItem>()
    private var darkMode: Boolean = false

    private val adapter = object : RecyclerView.Adapter<ItemHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ItemHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_clipboard, parent, false)
            return ItemHolder(v)
        }

        override fun getItemCount(): Int =
            if (activeTab == Tab.CLIPBOARD) clipItems.size else phraseItems.size

        override fun onBindViewHolder(holder: ItemHolder, position: Int) {
            holder.card.setBackgroundColor(if (darkMode) Color.parseColor("#1E293B") else Color.WHITE)
            holder.tvContent.setTextColor(if (darkMode) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A"))

            if (activeTab == Tab.CLIPBOARD) {
                val item = clipItems[position]
                holder.tvContent.text = item.content
                holder.tvBadge.visibility = if (item.pinned) VISIBLE else GONE
                holder.tvBadge.text = "已置顶"
                holder.btnPin.visibility = VISIBLE
                holder.btnPin.text = if (item.pinned) "取消" else "置顶"
                holder.btnPin.setTextColor(
                    if (item.pinned) Color.parseColor("#2563EB") else Color.parseColor("#64748B")
                )
                holder.card.setOnClickListener {
                    listener?.onInsertTextFromPanel(item.content)
                }
                holder.btnPin.setOnClickListener {
                    SmartImeApp.from(context).dbHelper.toggleClipboardPin(item.id)
                    reload()
                }
                holder.btnDel.setOnClickListener {
                    SmartImeApp.from(context).dbHelper.deleteClipboardItem(item.id)
                    reload()
                }
            } else {
                val item = phraseItems[position]
                holder.tvBadge.visibility = VISIBLE
                holder.tvBadge.text = item.title
                holder.tvContent.text = item.content
                holder.btnPin.visibility = GONE
                holder.card.setOnClickListener {
                    SmartImeApp.from(context).dbHelper.bumpQuickPhraseUsage(item.id)
                    listener?.onInsertTextFromPanel(item.content)
                }
                holder.btnDel.setOnClickListener {
                    SmartImeApp.from(context).dbHelper.deleteQuickPhrase(item.id)
                    reload()
                }
            }
        }
    }

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.panel_clipboard, this, true)

        rootBg = findViewById(R.id.clip_panel_root)
        headerBg = findViewById(R.id.clip_panel_header)
        tabHistory = findViewById(R.id.tab_clip_history)
        tabPhrases = findViewById(R.id.tab_quick_phrases)
        btnAction = findViewById(R.id.btn_clip_action)
        recyclerView = findViewById(R.id.rv_clipboard_list)
        emptyView = findViewById(R.id.tv_clip_empty)

        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter

        tabHistory.setOnClickListener {
            activeTab = Tab.CLIPBOARD
            reload()
        }
        tabPhrases.setOnClickListener {
            activeTab = Tab.PHRASES
            reload()
        }
        findViewById<View>(R.id.btn_clip_back_kb).setOnClickListener {
            listener?.onCloseClipboardPanel()
        }
        btnAction.setOnClickListener {
            if (activeTab == Tab.CLIPBOARD) {
                SmartImeApp.from(context).dbHelper.clearUnpinnedClipboard()
                Toast.makeText(context, "已清空非置顶剪贴板记录", Toast.LENGTH_SHORT).show()
                reload()
            } else {
                saveCurrentClipboardAsPhrase()
            }
        }
    }

    fun applyTheme(isDark: Boolean, bgColor: Int, barColor: Int) {
        darkMode = isDark
        rootBg.setBackgroundColor(bgColor)
        headerBg.setBackgroundColor(barColor)
        adapter.notifyDataSetChanged()
    }

    fun reload() {
        val db = SmartImeApp.from(context).dbHelper
        updateTabStyles()
        if (activeTab == Tab.CLIPBOARD) {
            clipItems.clear()
            clipItems.addAll(db.getClipboardHistory(100))
            btnAction.text = "清空"
            emptyView.text = "暂无剪贴板记录，复制任意文字后会自动本地归档"
            emptyView.visibility = if (clipItems.isEmpty()) VISIBLE else GONE
        } else {
            db.ensureDefaultQuickPhrases()
            phraseItems.clear()
            phraseItems.addAll(db.getQuickPhrases())
            btnAction.text = "+ 存剪贴板为短语"
            emptyView.text = "暂无常用短语，复制文本后点右上角即可一键收藏"
            emptyView.visibility = if (phraseItems.isEmpty()) VISIBLE else GONE
        }
        adapter.notifyDataSetChanged()
    }

    private fun saveCurrentClipboardAsPhrase() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = try {
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        } catch (_: Throwable) {
            null
        }?.trim().orEmpty()

        if (text.isEmpty()) {
            Toast.makeText(context, "请先复制一段文字，再点此一键收藏为常用短语", Toast.LENGTH_SHORT).show()
            return
        }
        SmartImeApp.from(context).dbHelper.addQuickPhrase(text.take(8), text)
        Toast.makeText(context, "已加入常用短语：「${text.take(12)}」", Toast.LENGTH_SHORT).show()
        reload()
    }

    private fun updateTabStyles() {
        fun styleTab(tv: TextView, active: Boolean) {
            tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.setTextColor(
                if (active) Color.parseColor("#1D4ED8")
                else if (darkMode) Color.parseColor("#CBD5E1") else Color.parseColor("#475569")
            )
            tv.background = if (active) {
                GradientDrawable().apply {
                    setColor(Color.parseColor("#DBEAFE"))
                    cornerRadius = 12f * density
                }
            } else null
        }
        styleTab(tabHistory, activeTab == Tab.CLIPBOARD)
        styleTab(tabPhrases, activeTab == Tab.PHRASES)
    }

    private class ItemHolder(view: View) : RecyclerView.ViewHolder(view) {
        val card: View = view.findViewById(R.id.item_clip_card)
        val tvBadge: TextView = view.findViewById(R.id.tv_clip_badge)
        val tvContent: TextView = view.findViewById(R.id.tv_clip_content)
        val btnPin: TextView = view.findViewById(R.id.btn_clip_pin)
        val btnDel: TextView = view.findViewById(R.id.btn_clip_del)
    }
}
