package com.srf.smartime.diy

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.srf.engine.gif.Gif89aEncoder
import com.srf.smartime.R
import com.srf.smartime.SmartImeApp

/**
 * 静态图 DIY 表情包制作工坊：
 * 支持选相册图片/纯色模板、原图/1:1/圆形裁剪、加描边梗图文字、加趣味贴纸、自由涂鸦、撤销，
 * 一键附带中文标签与拼音关键词保存到无限制本地表情包库，打字时立刻可联想直发！
 */
class DiyStickerActivity : AppCompatActivity() {

    private lateinit var canvasView: DiyCanvasView
    private lateinit var tvTip: TextView
    private lateinit var btnCrop: Button
    private lateinit var btnDoodle: Button
    private lateinit var btnCaptureFrame: Button
    private lateinit var btnGifSpeed: Button
    private lateinit var sbSize: SeekBar

    private val gifFrames = ArrayList<Gif89aEncoder.Frame>()
    private val gifSpeeds = listOf("快" to 240, "中" to 450, "慢" to 720)
    private var gifSpeedIndex = 1

    private val bgColors = listOf(
        Color.parseColor("#FFF8DC"),
        Color.parseColor("#DBEAFE"),
        Color.parseColor("#DCFCE7"),
        Color.parseColor("#FFE4E6"),
        Color.parseColor("#1E293B"),
        Color.WHITE
    )
    private var bgIndex = 0

    private val swatchColors = listOf(
        Color.WHITE,
        Color.BLACK,
        Color.parseColor("#EF4444"),
        Color.parseColor("#F59E0B"),
        Color.parseColor("#10B981"),
        Color.parseColor("#2563EB"),
        Color.parseColor("#9333EA")
    )
    private var selectedColor: Int = Color.WHITE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diy_sticker)

        canvasView = findViewById(R.id.diy_canvas_view)
        tvTip = findViewById(R.id.tv_diy_tip)
        btnCrop = findViewById(R.id.btn_cycle_crop)
        btnDoodle = findViewById(R.id.btn_toggle_doodle)
        btnCaptureFrame = findViewById(R.id.btn_capture_gif_frame)
        btnGifSpeed = findViewById(R.id.btn_gif_speed)
        sbSize = findViewById(R.id.sb_diy_size)

        // 如果从表情包管理页传入已有图片路径，直接加载作为底图进行二次创作
        val editPath = intent.getStringExtra(EXTRA_SOURCE_PATH)
        if (!editPath.isNullOrBlank()) {
            val bmp = decodeScaledFromPath(editPath, 1024)
            if (bmp != null) canvasView.setBaseBitmap(bmp)
        }

        setupColorPalette()
        setupActions()
    }

    private fun setupColorPalette() {
        val container = findViewById<LinearLayout>(R.id.ll_color_palette)
        val density = resources.displayMetrics.density
        for (color in swatchColors) {
            val v = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke((2 * density).toInt(), Color.parseColor("#94A3B8"))
                }
                setOnClickListener {
                    selectedColor = color
                    if (canvasView.doodleMode) {
                        canvasView.activeBrushColor = color
                    } else {
                        canvasView.updateSelectedLayerColor(color)
                    }
                }
            }
            val size = (28 * density).toInt()
            val lp = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = (8 * density).toInt()
            }
            container.addView(v, lp)
        }
    }

    private fun setupActions() {
        findViewById<View>(R.id.btn_diy_back).setOnClickListener { finish() }

        findViewById<View>(R.id.btn_diy_undo).setOnClickListener {
            if (!canvasView.undo()) {
                Toast.makeText(this, "没有可撤销的操作", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btn_diy_save).setOnClickListener {
            showSaveDialog()
        }

        btnCaptureFrame.setOnClickListener {
            val frameBmp = canvasView.exportToBitmap(targetMaxPx = 280)
            // 统一规范为 280x280 正方形帧保证所有帧尺寸一致
            val norm = if (frameBmp.width == 280 && frameBmp.height == 280) {
                frameBmp
            } else {
                Bitmap.createScaledBitmap(frameBmp, 280, 280, true).also { frameBmp.recycle() }
            }
            val pixels = IntArray(280 * 280)
            norm.getPixels(pixels, 0, 280, 0, 0, 280, 280)
            norm.recycle()

            gifFrames.add(Gif89aEncoder.Frame(280, 280, pixels, delayMs = gifSpeeds[gifSpeedIndex].second))
            updateGifButtonLabel()
            Toast.makeText(
                this,
                "已录制第 ${gifFrames.size} 帧！修改文字/颜色/底图后再拍一帧，点右上角即可合成动态 GIF",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnGifSpeed.setOnClickListener {
            gifSpeedIndex = (gifSpeedIndex + 1) % gifSpeeds.size
            val (label, delay) = gifSpeeds[gifSpeedIndex]
            btnGifSpeed.text = "速度:$label"
            // 同步更新已录制帧间隔
            for (i in gifFrames.indices) {
                gifFrames[i] = gifFrames[i].copy(delayMs = delay)
            }
        }

        findViewById<View>(R.id.btn_clear_gif_frames).setOnClickListener {
            gifFrames.clear()
            updateGifButtonLabel()
            Toast.makeText(this, "已清空动图帧，将保存为静态图", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btn_pick_photo).setOnClickListener {
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(pick, REQ_PICK_IMAGE)
        }

        findViewById<View>(R.id.btn_cycle_bg).setOnClickListener {
            bgIndex = (bgIndex + 1) % bgColors.size
            canvasView.setBaseBitmap(null)
            canvasView.setCanvasBackgroundColor(bgColors[bgIndex])
        }

        btnCrop.setOnClickListener {
            val next = canvasView.cycleCropShape()
            btnCrop.text = "裁剪:${next.label}"
        }

        findViewById<View>(R.id.btn_add_text).setOnClickListener {
            showAddTextDialog()
        }

        findViewById<View>(R.id.btn_add_stamp).setOnClickListener {
            showStampPickerDialog()
        }

        btnDoodle.setOnClickListener {
            canvasView.doodleMode = !canvasView.doodleMode
            if (canvasView.doodleMode) {
                btnDoodle.text = "涂鸦:开"
                btnDoodle.setBackgroundColor(Color.parseColor("#2563EB"))
                btnDoodle.setTextColor(Color.WHITE)
                tvTip.text = "涂鸦画笔已开启：直接在画布手指涂绘，右侧滑块调笔粗"
                canvasView.activeBrushColor = if (selectedColor == Color.WHITE) Color.RED else selectedColor
            } else {
                btnDoodle.text = "涂鸦:关"
                btnDoodle.setBackgroundColor(Color.parseColor("#E2E8F0"))
                btnDoodle.setTextColor(Color.parseColor("#0F172A"))
                tvTip.text = "图层模式：单指拖动文字/贴纸，双指缩放旋转"
            }
        }

        findViewById<View>(R.id.btn_delete_layer).setOnClickListener {
            if (canvasView.doodleMode) {
                canvasView.clearDoodles()
                Toast.makeText(this, "已清空涂鸦", Toast.LENGTH_SHORT).show()
            } else if (!canvasView.deleteSelectedLayer()) {
                Toast.makeText(this, "请先点击选中要删除的文字或贴纸", Toast.LENGTH_SHORT).show()
            }
        }

        sbSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (canvasView.doodleMode) {
                    canvasView.activeBrushWidthNorm = 0.006f + (progress / 100f) * 0.04f
                } else {
                    val scale = 0.5f + (progress / 100f) * 2.2f
                    canvasView.updateSelectedLayerScale(scale)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun showAddTextDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val et = EditText(this).apply {
            hint = "输入梗图配字（支持换行），如：收到请放心！"
        }
        container.addView(et)

        AlertDialog.Builder(this)
            .setTitle("添加描边表情文字")
            .setView(container)
            .setPositiveButton("放到底部") { _, _ ->
                canvasView.addTextLayer(et.text.toString(), yNorm = 0.84f, textColor = selectedColor)
            }
            .setNeutralButton("放到顶部") { _, _ ->
                canvasView.addTextLayer(et.text.toString(), yNorm = 0.16f, textColor = selectedColor)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showStampPickerDialog() {
        val stamps = arrayOf(
            "😂", "🔥", "👍", "❤️", "🎉", "🙏", "💯", "🤡", "😎", "🥳",
            "冲鸭！", "绝了", "收到", "摸鱼", "真香", "笑死"
        )
        AlertDialog.Builder(this)
            .setTitle("选择贴纸 / 印章")
            .setItems(stamps) { _, which ->
                val picked = stamps[which]
                if (picked.length <= 2) {
                    canvasView.addStampLayer(picked)
                } else {
                    canvasView.addTextLayer(
                        text = picked,
                        yNorm = 0.5f,
                        textColor = Color.parseColor("#F59E0B"),
                        strokeColor = Color.WHITE
                    )
                }
            }
            .show()
    }

    private fun updateGifButtonLabel() {
        btnCaptureFrame.text = if (gifFrames.isEmpty()) {
            "+ 拍当前画面为 GIF 帧 (0 帧)"
        } else {
            "+ 再拍一帧 GIF (已录 ${gifFrames.size} 帧)"
        }
    }

    private fun showSaveDialog() {
        val isGifMode = gifFrames.size >= 2
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 20, 48, 8)
        }
        val etCategory = EditText(this).apply {
            hint = "分类名"
            setText(if (isGifMode) "DIY动图" else "DIY作品")
        }
        val etTags = EditText(this).apply {
            hint = "中文关键词（如：好的 摸鱼 开心）"
        }
        val etPinyin = EditText(this).apply {
            hint = "拼音联想词（可选，如：haode moyu）"
        }
        container.addView(etCategory)
        container.addView(etTags)
        container.addView(etPinyin)

        AlertDialog.Builder(this)
            .setTitle(if (isGifMode) "合成 ${gifFrames.size} 帧动态 GIF 并入库" else "保存静态表情包到本地无限库")
            .setView(container)
            .setPositiveButton("确认保存") { _, _ ->
                val cat = etCategory.text.toString().ifBlank { if (isGifMode) "DIY动图" else "DIY作品" }
                val tags = etTags.text.toString().ifBlank { if (isGifMode) "DIY动图" else "DIY表情" }
                val py = etPinyin.text.toString().trim()
                val repo = SmartImeApp.from(this).stickerRepository
                if (isGifMode) {
                    val gifBytes = Gif89aEncoder.encode(gifFrames, loopForever = true)
                    repo.saveDiyGif(gifBytes, cat, tags, py)
                    Toast.makeText(
                        this,
                        "已合成 ${gifFrames.size} 帧动态 GIF（${gifBytes.size / 1024} KB）并存入「$cat」！",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    val bmp = canvasView.exportToBitmap(512)
                    repo.saveDiyBitmap(bmp, cat, tags, py)
                    bmp.recycle()
                    Toast.makeText(this, "已保存到「$cat」，可在键盘里直接发送！", Toast.LENGTH_LONG).show()
                }
                setResult(Activity.RESULT_OK)
                finish()
            }
            .setNegativeButton("继续编辑", null)
            .show()
    }

    @Deprecated("Uses standard Android 8-15 compatible SAF result handling")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_IMAGE && resultCode == Activity.RESULT_OK) {
            val uri = data?.data ?: return
            val bmp = decodeScaledFromUri(uri, 1024)
            if (bmp != null) {
                canvasView.setBaseBitmap(bmp)
            } else {
                Toast.makeText(this, "无法读取所选图片", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun decodeScaledFromUri(uri: Uri, maxSide: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeScaledFromPath(path: String, maxSide: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        const val EXTRA_SOURCE_PATH = "extra_source_path"
        private const val REQ_PICK_IMAGE = 1001
    }
}
