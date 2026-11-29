package com.srf.smartime.ime

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.srf.engine.pinyin.Candidate
import com.srf.smartime.R
import com.srf.smartime.prefs.KeyboardTheme

/**
 * 讯飞风「展开更多候选」全屏多行选词网格面板：
 * 一键铺开全部候选词/同音字/词组联想，生僻字与长词组一秒直达，无需反复横滑。
 */
class CandidateExpandPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface ExpandListener {
        fun onExpandedCandidateSelected(candidate: Candidate)
        fun onCloseExpandPanel()
    }

    var listener: ExpandListener? = null

    private val density = resources.displayMetrics.density
    private val rootContainer: View
    private val headerBar: View
    private val tvTitle: TextView
    private val btnClose: TextView
    private val recyclerView: RecyclerView

    private val items = ArrayList<Candidate>()
    private var activeTheme: KeyboardTheme = KeyboardTheme.LIGHT_BLUE

    private val adapter = object : RecyclerView.Adapter<CellHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CellHolder {
            val tv = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(6), dp(11), dp(6), dp(11))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
            }
            return CellHolder(tv)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: CellHolder, position: Int) {
            val cand = items[position]
            val tv = holder.tv
            tv.text = cand.text
            tv.textSize = when {
                cand.text.length >= 6 -> 13f
                cand.text.length >= 4 -> 14.5f
                else -> 16.5f
            }
            tv.typeface = if (position == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.setTextColor(if (position == 0) activeTheme.textBoost else activeTheme.textPrimary)
            tv.background = GradientDrawable().apply {
                setColor(if (position == 0) activeTheme.keyBoostBg else activeTheme.keyBg)
                cornerRadius = dp(7).toFloat()
            }
            tv.setOnClickListener {
                listener?.onExpandedCandidateSelected(cand)
            }
        }
    }

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.panel_candidates_expand, this, true)

        rootContainer = findViewById(R.id.expand_cand_root)
        headerBar = findViewById(R.id.expand_cand_header)
        tvTitle = findViewById(R.id.tv_expand_title)
        btnClose = findViewById(R.id.btn_expand_close)
        recyclerView = findViewById(R.id.rv_expand_candidates)

        val gm = GridLayoutManager(context, 4)
        gm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                val txt = items.getOrNull(position)?.text ?: return 1
                return if (txt.length >= 5) 2 else 1
            }
        }
        recyclerView.layoutManager = gm
        recyclerView.adapter = adapter

        btnClose.setOnClickListener { listener?.onCloseExpandPanel() }
    }

    fun applyTheme(theme: KeyboardTheme) {
        activeTheme = theme
        rootContainer.setBackgroundColor(theme.kbBg)
        headerBar.setBackgroundColor(theme.barBg)
        tvTitle.setTextColor(theme.textBoost)
        btnClose.setTextColor(theme.textBoost)
        btnClose.background = GradientDrawable().apply {
            setColor(theme.keyBoostBg)
            cornerRadius = dp(12).toFloat()
        }
        adapter.notifyDataSetChanged()
    }

    fun submitCandidates(title: String, candidates: List<Candidate>) {
        tvTitle.text = title
        items.clear()
        items.addAll(candidates)
        adapter.notifyDataSetChanged()
        recyclerView.scrollToPosition(0)
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private class CellHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)
}
