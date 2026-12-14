package com.music.bitchord.playback

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.music.bitchord.data.settings.AppSettings

/**
 * [REBITCHORD-PATCH] 桌面悬浮歌词气泡。
 *
 * 车联歌词卡片的「歌词模式」按包名白名单放行，未知包名一律提示未适配；
 * 唯一不依赖车厂适配的路线是文档 4.2 里的投屏：App 自己把歌词画在屏幕上，
 * 手车互联的镜像模式会把整块手机画面（含悬浮窗）投到车机。
 *
 * 设计要点：
 * - 服务侧 [PlaybackService.updateLyricSubtitle] 的 500ms tick 喂当前歌词行，
 *   无同步歌词时回落为「歌名 — 歌手」，保证气泡总有内容可显示。
 * - 一个进程只挂一个气泡，开关与位置都进 [AppSettings]。
 * - 触摸即拖动（气泡区域小，挡住的只是那块区域自身的点击）。
 */
object FloatingLyrics {

    private var windowManager: WindowManager? = null
    private var bubble: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    /** 歌词 tick 调用（主线程）。[line] 为当前行，无同步歌词时为 null。 */
    fun onTick(line: String?, title: String, artist: String) {
        val v = bubble ?: return
        val text = when {
            !line.isNullOrBlank() -> line
            title.isNotBlank() -> "♪ $title — $artist"
            else -> return
        }
        if (v.text.toString() != text) v.text = text
    }

    /** 开关变化（主线程）。无悬浮窗权限时静默不挂——UI 层负责引导授权。 */
    fun setEnabled(enabled: Boolean, context: Context) {
        if (enabled) {
            if (bubble != null) return
            val app = context.applicationContext
            if (!Settings.canDrawOverlays(app)) return
            show(app)
        } else {
            hide()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show(context: Context) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val tv = TextView(context).apply {
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setShadowLayer(4f, 0f, 2f, 0x99000000.toInt())
            maxLines = 2
            ellipsize = null
            setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 18).toFloat()
                setColor(0xB31C1C1E.toInt())
            }
        }

        val initialX = AppSettings.floatingLyricsOffsetX.value
        val initialY = AppSettings.floatingLyricsOffsetY.value
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }

        // 触摸即拖动：DOWN 记住手指相对气泡的偏移，MOVE 跟随，UP 落盘位置。
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        tv.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (moved || dx * dx + dy * dy > 25 * 25) {
                        moved = true
                        lp.x = startX + dx
                        lp.y = startY + dy
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    moved
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        AppSettings.setFloatingLyricsOffset(lp.x, lp.y)
                    }
                    moved
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(tv, lp)
            windowManager = wm
            bubble = tv
            layoutParams = lp
        }.onFailure {
            bubble = null
        }
    }

    private fun hide() {
        val v = bubble ?: return
        runCatching { windowManager?.removeView(v) }
        bubble = null
        layoutParams = null
        windowManager = null
    }

    private fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density).toInt()
}
