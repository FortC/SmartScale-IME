package com.srf.smartime.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator

/**
 * 鸿蒙风丝滑物理动效工具集（零第三方动画库，原生硬件层 GPU 加速，Android 8~15 全版本满帧流畅）：
 * - 贝塞尔摩擦曲线（接近 HarmonyOS Friction/Sharp 曲线：cubic-bezier(0.2, 0.0, 0.0, 1.0)）
 * - 触控按压微缩回弹（按下 0.93x，松手柔和 Overshoot 弹性回正）
 * - 面板丝滑微缩放滑入过渡（替代生硬的 VISIBLE/GONE 瞬切）
 * - 胶囊弹性滑入与主界面卡片错落交错入场（Staggered Entrance）
 */
object MotionEffects {

    /** 鸿蒙经典顺滑阻尼曲线：起步极快、末段超长优雅减速 */
    val HARMONY_SMOOTH = PathInterpolator(0.20f, 0.0f, 0.0f, 1.0f)
    val SPRING_POP = OvershootInterpolator(1.35f)
    val DECEL_SOFT = DecelerateInterpolator(2.0f)

    /**
     * 为任意按钮/芯片/卡片挂载鸿蒙风按压微缩与弹性回弹反馈（不拦截原有 OnClickListener）。
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachSpringTouch(view: View, pressedScale: Float = 0.93f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .alpha(0.88f)
                        .setDuration(90L)
                        .setInterpolator(DECEL_SOFT)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(210L)
                        .setInterpolator(SPRING_POP)
                        .start()
                }
            }
            false // 放行事件，不影响正常点击
        }
    }

    /**
     * 面板丝滑显现（从微缩 0.965 + 底部轻抬 18dp 丝滑滑入并淡入，仿鸿蒙浮层面板切换）。
     */
    fun showPanelSmooth(view: View, animated: Boolean = true) {
        view.animate().cancel()
        if (!animated) {
            view.alpha = 1f
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            view.visibility = View.VISIBLE
            return
        }
        val density = view.resources.displayMetrics.density
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.translationY = 16f * density
        view.scaleX = 0.97f
        view.scaleY = 0.97f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(210L)
            .setInterpolator(HARMONY_SMOOTH)
            .start()
    }

    /**
     * 面板优雅退场并隐藏。
     */
    fun hidePanelSmooth(view: View, animated: Boolean = true) {
        if (view.visibility != View.VISIBLE) return
        view.animate().cancel()
        if (!animated) {
            view.visibility = View.GONE
            return
        }
        val density = view.resources.displayMetrics.density
        view.animate()
            .alpha(0f)
            .translationY(10f * density)
            .setDuration(130L)
            .setInterpolator(DECEL_SOFT)
            .withEndAction {
                view.visibility = View.GONE
                view.alpha = 1f
                view.translationY = 0f
                view.scaleX = 1f
                view.scaleY = 1f
            }
            .start()
    }

    /**
     * 顶部通知胶囊（验证码 / 算式结果）弹性滑入提示。
     */
    fun revealBannerSmooth(view: View, animated: Boolean = true) {
        if (view.visibility == View.VISIBLE) return
        view.animate().cancel()
        view.visibility = View.VISIBLE
        if (!animated) {
            view.alpha = 1f
            view.translationY = 0f
            view.scaleX = 1f
            view.scaleY = 1f
            return
        }
        val density = view.resources.displayMetrics.density
        view.alpha = 0f
        view.translationY = -10f * density
        view.scaleX = 0.95f
        view.scaleY = 0.95f
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(220L)
            .setInterpolator(SPRING_POP)
            .start()
    }

    /**
     * 页面卡片鸿蒙风交错错落入场动画。
     */
    fun playStaggeredEntrance(views: List<View>) {
        views.forEachIndexed { idx, v ->
            val density = v.resources.displayMetrics.density
            v.alpha = 0f
            v.translationY = 22f * density
            v.scaleX = 0.98f
            v.scaleY = 0.98f
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(idx * 48L)
                .setDuration(300L)
                .setInterpolator(HARMONY_SMOOTH)
                .start()
        }
    }
}
