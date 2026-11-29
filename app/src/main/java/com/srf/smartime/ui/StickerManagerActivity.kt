package com.srf.smartime.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.srf.smartime.R
import com.srf.smartime.SmartImeApp
import com.srf.smartime.diy.DiyStickerActivity
import com.srf.smartime.sticker.StickerAdapter
import com.srf.smartime.sticker.StickerCommitHelper
import com.srf.smartime.sticker.data.StickerItem

/**
 * 无限制本地表情包管理中心：
 * - 批量多选导入相册图片与 GIF（通过系统 SAF，无需申请存储权限，Android 8~15 全兼容）
 * - 按分类筛选、按标签/拼音搜索、修改分类/联想关键词、二次 DIY 编辑、删除
 * - 支持一键 ZIP 打包备份与导入还原，换机永不丢失收藏
 */
class StickerManagerActivity : AppCompatActivity() {

    private lateinit var tvStats: TextView
    private lateinit var etSearch: EditText
    private lateinit var llCategories: LinearLayout
    private lateinit var rvStickers: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var adapter: StickerAdapter

    private var selectedCategory: String = CAT_ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sticker_manager)

        tvStats = findViewById(R.id.tv_mgr_stats)
        etSearch = findViewById(R.id.et_mgr_search)
        llCategories = findViewById(R.id.ll_mgr_categories)
        rvStickers = findViewById(R.id.rv_mgr_stickers)
        tvEmpty = findViewById(R.id.tv_mgr_empty)

        adapter = StickerAdapter(
            showTagCaption = true,
            onClick = { item -> showItemActionDialog(item) },
            onLongClick = { item -> showItemActionDialog(item) }
        )
        rvStickers.layoutManager = GridLayoutManager(this, 3)
        rvStickers.adapter = adapter

        findViewById<View>(R.id.btn_mgr_back).setOnClickListener { finish() }
        findViewById<View>(R.id.btn_mgr_diy).setOnClickListener {
            startActivity(Intent(this, DiyStickerActivity::class.java))
        }
        findViewById<View>(R.id.btn_mgr_import).setOnClickListener {
            launchBatchImport()
        }
        findViewById<View>(R.id.btn_mgr_export_zip).setOnClickListener {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, "SmartScale_Stickers_Backup.zip")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT_ZIP)
        }
        findViewById<View>(R.id.btn_mgr_import_zip).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_IMPORT_ZIP)
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshList()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun launchBatchImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("image/gif", "image/png", "image/jpeg", "image/webp")
            )
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_BATCH_IMPORT)
    }

    private fun refreshList() {
        val repo = SmartImeApp.from(this).stickerRepository
        val total = repo.getStickerCount()
        tvStats.text = "本地无限制存储（共 $total 张）· 点击可改标签/拼音联想/二次DIY"

        val categories = ArrayList<String>().apply {
            add(CAT_ALL)
            addAll(repo.getAllCategories())
        }
        if (selectedCategory !in categories) selectedCategory = CAT_ALL

        val density = resources.displayMetrics.density
        llCategories.removeAllViews()
        for (cat in categories) {
            val active = (cat == selectedCategory)
            val tv = TextView(this).apply {
                text = cat
                textSize = 12.5f
                typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (active) Color.parseColor("#1D4ED8") else Color.parseColor("#475569"))
                setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(if (active) Color.parseColor("#DBEAFE") else Color.TRANSPARENT)
                    cornerRadius = 12f * density
                }
                setOnClickListener {
                    selectedCategory = cat
                    refreshList()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
            llCategories.addView(tv, lp)
        }

        val query = etSearch.text.toString().trim()
        val items = when {
            query.isNotEmpty() -> repo.searchMatchingStickers(query, query, limit = 500)
            selectedCategory == CAT_ALL -> repo.getAllStickers()
            else -> repo.getStickersByCategory(selectedCategory)
        }
        adapter.submitList(items)
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showItemActionDialog(item: StickerItem) {
        val actions = arrayOf(
            "编辑分类 / 标签 / 拼音联想词",
            "基于此图进行 DIY 二次创作",
            "分享给微信/QQ好友",
            "删除此表情包"
        )
        AlertDialog.Builder(this)
            .setTitle(item.tags.ifBlank { item.category })
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> showEditMetaDialog(item)
                    1 -> {
                        val intent = Intent(this, DiyStickerActivity::class.java).apply {
                            putExtra(DiyStickerActivity.EXTRA_SOURCE_PATH, item.filePath)
                        }
                        startActivity(intent)
                    }
                    2 -> {
                        StickerCommitHelper.commitSticker(this, null, null, item)
                    }
                    3 -> {
                        SmartImeApp.from(this).stickerRepository.deleteSticker(item)
                        Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
                        refreshList()
                    }
                }
            }
            .show()
    }

    private fun showEditMetaDialog(item: StickerItem) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 20, 48, 8)
        }
        val etCat = EditText(this).apply {
            hint = "分类"
            setText(item.category)
        }
        val etTags = EditText(this).apply {
            hint = "中文标签（空格分隔）"
            setText(item.tags)
        }
        val etPy = EditText(this).apply {
            hint = "拼音关键词（用于打字时自动联想此表情）"
            setText(item.pinyinTags)
        }
        container.addView(etCat)
        container.addView(etTags)
        container.addView(etPy)

        AlertDialog.Builder(this)
            .setTitle("编辑表情包元数据")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                SmartImeApp.from(this).stickerRepository.updateMeta(
                    id = item.id,
                    category = etCat.text.toString(),
                    tags = etTags.text.toString(),
                    pinyinTags = etPy.text.toString()
                )
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @Deprecated("Uses standard Android 8-15 compatible SAF result handling")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || data == null) return
        val repo = SmartImeApp.from(this).stickerRepository

        when (requestCode) {
            REQ_BATCH_IMPORT -> {
                val uris = ArrayList<Uri>()
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { uris.add(it) }
                    }
                } else {
                    data.data?.let { uris.add(it) }
                }
                if (uris.isEmpty()) return
                val targetCat = if (selectedCategory == CAT_ALL) "本地收藏" else selectedCategory
                var count = 0
                for (u in uris) {
                    if (repo.importFromUri(u, category = targetCat) != null) {
                        count++
                    }
                }
                Toast.makeText(this, "成功导入 $count 张表情包（自动去重，保留 GIF 动效）", Toast.LENGTH_LONG).show()
                refreshList()
            }
            REQ_EXPORT_ZIP -> {
                val uri = data.data ?: return
                try {
                    val count = contentResolver.openOutputStream(uri)?.use { os ->
                        repo.exportBackupZip(os)
                    } ?: 0
                    Toast.makeText(this, "已备份 $count 张表情包到 ZIP", Toast.LENGTH_LONG).show()
                } catch (e: Throwable) {
                    Toast.makeText(this, "备份失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            REQ_IMPORT_ZIP -> {
                val uri = data.data ?: return
                try {
                    val count = contentResolver.openInputStream(uri)?.use { ins ->
                        repo.importBackupZip(ins)
                    } ?: 0
                    Toast.makeText(this, "已从 ZIP 还原 $count 张表情包", Toast.LENGTH_LONG).show()
                    refreshList()
                } catch (e: Throwable) {
                    Toast.makeText(this, "还原失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        private const val CAT_ALL = "全部"
        private const val REQ_BATCH_IMPORT = 2001
        private const val REQ_EXPORT_ZIP = 2002
        private const val REQ_IMPORT_ZIP = 2003
    }
}
