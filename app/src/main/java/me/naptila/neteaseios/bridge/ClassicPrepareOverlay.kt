package me.naptila.neteaseios.bridge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import me.naptila.neteaseios.R
import kotlin.math.abs

/**
 * Temporary floating pill shown only during Classic Mode's single-pass prepare window
 * (while MainActivity is in the background serving GMWebviewActivity on 127.0.0.1).
 * Automatically dismissed once preparation completes, fails, times out, or is cancelled.
 */
internal class ClassicPrepareOverlay(
    context: Context,
    private val onCancel: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var rootView: LinearLayout? = null
    private var labelView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var snappedRight: Boolean = true
    private var yRatio: Float = 0.18f

    fun show(label: String = "准备 iOS 中…") {
        runOnMain {
            if (!Settings.canDrawOverlays(appContext)) {
                hideInternal()
                return@runOnMain
            }
            if (rootView == null) {
                attachInternal(label)
            } else {
                labelView?.text = label
            }
        }
    }

    fun hide() {
        runOnMain { hideInternal() }
    }

    fun onScreenMetricsChanged() {
        runOnMain {
            val view = rootView ?: return@runOnMain
            val lp = layoutParams ?: return@runOnMain
            val (_, sh) = screenSize()
            lp.y = (sh * yRatio).toInt().coerceIn(dp(24), (sh - dp(64)).coerceAtLeast(dp(24)))
            clampToScreen(view, lp)
            view.post { clampToScreen(view, lp) }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachInternal(label: String) {
        val wm = windowManager ?: return
        val (sw, sh) = screenSize()

        val pill = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11), dp(7), dp(8), dp(7))
            alpha = 0.90f
            elevation = dp(4).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(COLOR_SURFACE_PILL)
                setStroke(dp(1), COLOR_BORDER)
            }
        }

        val iconView = ImageView(appContext).apply {
            setImageResource(R.drawable.ic_brand_apple)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply {
                marginEnd = dp(6)
            }
        }

        val text = TextView(appContext).apply {
            this.text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(8)
            }
        }
        labelView = text

        val cancelBtn = TextView(appContext).apply {
            this.text = "取消"
            setTextColor(COLOR_MUTED_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(COLOR_CHIP_IDLE)
            }
            setOnClickListener {
                hideInternal()
                onCancel()
            }
        }

        pill.addView(iconView)
        pill.addView(text)
        pill.addView(cancelBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (sw - dp(150)).coerceAtLeast(dp(10))
            y = (sh * yRatio).toInt().coerceIn(dp(28), (sh - dp(72)).coerceAtLeast(dp(28)))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        pill.setOnTouchListener { _, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val (w, h) = screenSize()
                        val vw = pill.width.takeIf { it > 0 } ?: dp(140)
                        val vh = pill.height.takeIf { it > 0 } ?: dp(34)
                        lp.x = (startX + dx).coerceIn(dp(6), (w - vw - dp(6)).coerceAtLeast(dp(6)))
                        lp.y = (startY + dy).coerceIn(dp(20), (h - vh - dp(20)).coerceAtLeast(dp(20)))
                        runCatching { wm.updateViewLayout(pill, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val (w, h) = screenSize()
                        val vw = pill.width.takeIf { it > 0 } ?: dp(140)
                        snappedRight = (lp.x + vw / 2) >= w / 2
                        yRatio = (lp.y.toFloat() / h.coerceAtLeast(1)).coerceIn(0.05f, 0.90f)
                        clampToScreen(pill, lp)
                    }
                    true
                }

                else -> false
            }
        }

        val added = runCatching {
            wm.addView(pill, params)
            true
        }.getOrDefault(false)

        if (added) {
            rootView = pill
            layoutParams = params
            pill.post { clampToScreen(pill, params) }
        }
    }

    private fun clampToScreen(view: View, lp: WindowManager.LayoutParams) {
        val (sw, sh) = screenSize()
        val vw = view.width.takeIf { it > 0 } ?: dp(140)
        val vh = view.height.takeIf { it > 0 } ?: dp(34)
        val marginX = dp(10)
        val marginY = dp(24)
        val maxX = (sw - vw - marginX).coerceAtLeast(marginX)
        val maxY = (sh - vh - marginY).coerceAtLeast(marginY)
        lp.x = if (snappedRight) maxX else marginX
        lp.y = lp.y.coerceIn(marginY, maxY)
        runCatching { windowManager?.updateViewLayout(view, lp) }
    }

    private fun hideInternal() {
        val view = rootView
        rootView = null
        labelView = null
        layoutParams = null
        if (view != null) {
            runCatching { windowManager?.removeView(view) }
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = windowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm: DisplayMetrics = appContext.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), appContext.resources.displayMetrics).toInt()

    companion object {
        private val COLOR_SURFACE_PILL = Color.parseColor("#D6141B2D")
        private val COLOR_BORDER = Color.parseColor("#38FFFFFF")
        private val COLOR_CHIP_IDLE = Color.parseColor("#24FFFFFF")
        private val COLOR_MUTED_TEXT = Color.parseColor("#CBD5E1")
    }
}
