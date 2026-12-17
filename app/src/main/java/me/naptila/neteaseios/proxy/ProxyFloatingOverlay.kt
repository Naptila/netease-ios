package me.naptila.neteaseios.proxy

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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import me.naptila.neteaseios.R
import me.naptila.neteaseios.channel.ChannelType
import kotlin.math.abs

/**
 * Lightweight native-View floating overlay attached to [MpayProxyService].
 * Keeps the proxy process visibly active in foreground-overlay state to resist OEM background
 * freezing during long game cold-starts, while providing quick Android/iOS switching and stop controls.
 */
internal class ProxyFloatingOverlay(
    private val context: Context,
    private val onSwitchMode: (ProxyTargetMode) -> Unit,
    private val onOpenMainApp: () -> Unit,
    private val onStopProxy: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var rootView: FrameLayout? = null
    private var pillContainer: LinearLayout? = null
    private var panelContainer: LinearLayout? = null
    private var pillIconView: ImageView? = null
    private var pillLabelView: TextView? = null
    private var panelIconView: ImageView? = null
    private var panelTitleView: TextView? = null
    private var androidChipView: TextView? = null
    private var iosChipView: TextView? = null
    private var channelSectionView: LinearLayout? = null
    private var channelGridView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var expanded: Boolean = false
    private var currentMode: ProxyTargetMode = ProxyTargetMode.OfficialAndroid
    private var loggedInChannels: List<ChannelType> = emptyList()
    private var snappedRight: Boolean = true
    private var yRatio: Float = 0.28f

    fun showOrUpdate(mode: ProxyTargetMode, channels: List<ChannelType> = loggedInChannels) {
        runOnMain {
            currentMode = mode
            loggedInChannels = channels
            if (!Settings.canDrawOverlays(context)) {
                hideInternal()
                return@runOnMain
            }
            if (rootView == null) {
                attachInternal()
            }
            refreshContentInternal()
        }
    }

    fun hide() {
        runOnMain { hideInternal() }
    }

    fun onScreenMetricsChanged() {
        runOnMain {
            val view = rootView ?: return@runOnMain
            val params = layoutParams ?: return@runOnMain
            val (sw, sh) = screenSize()
            val edgeMargin = dp(10)
            params.y = (sh * yRatio).toInt().coerceIn(dp(24), (sh - dp(64)).coerceAtLeast(dp(24)))
            if (expanded) {
                params.x = params.x.coerceIn(edgeMargin, (sw - view.width - edgeMargin).coerceAtLeast(edgeMargin))
            } else {
                params.x = if (snappedRight) (sw - view.width - edgeMargin).coerceAtLeast(edgeMargin) else edgeMargin
            }
            updateLayoutSafely(view, params)
            view.post { clampToScreen(snapEdge = !expanded) }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachInternal() {
        val wm = windowManager ?: return
        val (sw, sh) = screenSize()

        val root = FrameLayout(context)
        val pill = buildCollapsedPill()
        val panel = buildExpandedPanel()
        panel.visibility = View.GONE

        root.addView(pill)
        root.addView(panel)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (sw - dp(92)).coerceAtLeast(dp(10))
            y = (sh * yRatio).toInt().coerceIn(dp(36), (sh - dp(80)).coerceAtLeast(dp(36)))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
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
                        val vw = root.width.takeIf { it > 0 } ?: dp(78)
                        val vh = root.height.takeIf { it > 0 } ?: dp(34)
                        lp.x = (startX + dx).coerceIn(dp(6), (w - vw - dp(6)).coerceAtLeast(dp(6)))
                        lp.y = (startY + dy).coerceIn(dp(20), (h - vh - dp(20)).coerceAtLeast(dp(20)))
                        updateLayoutSafely(root, lp)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        val (w, h) = screenSize()
                        val vw = root.width.takeIf { it > 0 } ?: dp(78)
                        snappedRight = (lp.x + vw / 2) >= w / 2
                        yRatio = (lp.y.toFloat() / h.coerceAtLeast(1)).coerceIn(0.05f, 0.90f)
                        clampToScreen(snapEdge = true)
                    } else {
                        setExpandedInternal(true)
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        clampToScreen(snapEdge = true)
                    }
                    true
                }

                else -> false
            }
        }

        val added = runCatching {
            wm.addView(root, params)
            true
        }.getOrElse { err ->
            ProxyLog.add("悬浮窗显示失败: ${err.message}")
            false
        }

        if (added) {
            rootView = root
            pillContainer = pill
            panelContainer = panel
            layoutParams = params
            expanded = false
            root.post { clampToScreen(snapEdge = true) }
        }
    }

    private fun hideInternal() {
        val view = rootView
        rootView = null
        pillContainer = null
        panelContainer = null
        pillIconView = null
        pillLabelView = null
        panelIconView = null
        panelTitleView = null
        androidChipView = null
        iosChipView = null
        channelSectionView = null
        channelGridView = null
        layoutParams = null
        expanded = false
        if (view != null) {
            runCatching { windowManager?.removeView(view) }
        }
    }

    private fun setExpandedInternal(expand: Boolean) {
        expanded = expand
        pillContainer?.visibility = if (expand) View.GONE else View.VISIBLE
        panelContainer?.visibility = if (expand) View.VISIBLE else View.GONE
        refreshContentInternal()
        rootView?.post { clampToScreen(snapEdge = !expand) }
    }

    private fun refreshContentInternal() {
        val shortLabel = when (val mode = currentMode) {
            ProxyTargetMode.OfficialAndroid -> "安卓"
            ProxyTargetMode.OfficialIos -> "iOS"
            is ProxyTargetMode.Channel -> mode.channelType.shortName
        }
        applyModeIcon(pillIconView, currentMode)
        applyModeIcon(panelIconView, currentMode)
        pillLabelView?.text = shortLabel
        panelTitleView?.text = currentMode.displayName

        val isAndroid = currentMode == ProxyTargetMode.OfficialAndroid
        val isIos = currentMode == ProxyTargetMode.OfficialIos
        styleModeChip(androidChipView, selected = isAndroid)
        styleModeChip(iosChipView, selected = isIos)
        rebuildChannelChipsInternal()
    }

    private fun applyModeIcon(view: ImageView?, mode: ProxyTargetMode) {
        if (view == null) return
        when (mode) {
            ProxyTargetMode.OfficialAndroid -> {
                view.setImageResource(R.drawable.ic_brand_android)
                view.setColorFilter(Color.parseColor("#4ADE80"))
            }
            ProxyTargetMode.OfficialIos -> {
                view.setImageResource(R.drawable.ic_brand_apple)
                view.setColorFilter(Color.WHITE)
            }
            is ProxyTargetMode.Channel -> {
                when (mode.channelType) {
                    ChannelType.M4399 -> {
                        view.setImageResource(R.drawable.ic_brand_4399)
                        view.clearColorFilter()
                    }
                    ChannelType.BILIBILI -> {
                        view.setImageResource(R.drawable.ic_brand_bilibili)
                        view.setColorFilter(Color.parseColor("#FF85AD"))
                    }
                    ChannelType.HUAWEI -> {
                        view.setImageResource(R.drawable.ic_brand_huawei)
                        view.setColorFilter(Color.parseColor("#F87171"))
                    }
                    ChannelType.HONOR -> {
                        view.setImageResource(R.drawable.ic_brand_honor)
                        view.setColorFilter(Color.parseColor("#60A5FA"))
                    }
                    ChannelType.VIVO -> {
                        view.setImageResource(R.drawable.ic_brand_vivo)
                        view.setColorFilter(Color.parseColor("#818CF8"))
                    }
                    ChannelType.OPPO -> {
                        view.setImageResource(R.drawable.ic_brand_oppo)
                        view.setColorFilter(Color.parseColor("#34D399"))
                    }
                    ChannelType.MYAPP -> {
                        view.setImageResource(R.drawable.ic_brand_wechat)
                        view.setColorFilter(Color.parseColor("#4ADE80"))
                    }
                    ChannelType.MYAPP_QQ -> {
                        view.setImageResource(R.drawable.ic_brand_qq)
                        view.setColorFilter(Color.parseColor("#38BDF8"))
                    }
                    ChannelType.UC -> {
                        view.setImageResource(R.drawable.ic_brand_uc)
                        view.clearColorFilter()
                    }
                }
            }
        }
    }

    private fun rebuildChannelChipsInternal() {
        val section = channelSectionView ?: return
        val grid = channelGridView ?: return
        grid.removeAllViews()
        if (loggedInChannels.isEmpty()) {
            section.visibility = View.GONE
            return
        }
        section.visibility = View.VISIBLE
        val activeChannel = (currentMode as? ProxyTargetMode.Channel)?.channelType
        val cols = if (loggedInChannels.size <= 2) loggedInChannels.size else 3
        val rows = loggedInChannels.chunked(cols)
        rows.forEachIndexed { rowIdx, rowItems ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (rowIdx > 0) topMargin = dp(6)
                }
            }
            for (c in 0 until cols) {
                val ch = rowItems.getOrNull(c)
                if (ch != null) {
                    val chip = TextView(context).apply {
                        text = ch.shortName
                        gravity = Gravity.CENTER
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(dp(8), dp(6), dp(8), dp(6))
                        maxLines = 1
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (c < cols - 1) marginEnd = dp(6)
                        }
                        setOnClickListener {
                            onSwitchMode(ProxyTargetMode.Channel(ch))
                            setExpandedInternal(false)
                        }
                    }
                    styleModeChip(chip, selected = ch == activeChannel)
                    row.addView(chip)
                } else {
                    val spacer = View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                            if (c < cols - 1) marginEnd = dp(6)
                        }
                    }
                    row.addView(spacer)
                }
            }
            grid.addView(row)
        }
    }

    private fun clampToScreen(snapEdge: Boolean) {
        val view = rootView ?: return
        val lp = layoutParams ?: return
        val (sw, sh) = screenSize()
        val vw = view.width.takeIf { it > 0 } ?: dp(78)
        val vh = view.height.takeIf { it > 0 } ?: dp(34)
        val marginX = dp(10)
        val marginY = dp(24)
        val maxX = (sw - vw - marginX).coerceAtLeast(marginX)
        val maxY = (sh - vh - marginY).coerceAtLeast(marginY)

        lp.x = if (snapEdge) {
            if (snappedRight) maxX else marginX
        } else {
            lp.x.coerceIn(marginX, maxX)
        }
        lp.y = lp.y.coerceIn(marginY, maxY)
        updateLayoutSafely(view, lp)
    }

    private fun updateLayoutSafely(view: View, params: WindowManager.LayoutParams) {
        runCatching {
            windowManager?.updateViewLayout(view, params)
        }
    }

    private fun buildCollapsedPill(): LinearLayout {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(12), dp(7))
            alpha = 0.88f
            elevation = dp(4).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(COLOR_SURFACE_PILL)
                setStroke(dp(1), COLOR_BORDER)
            }
        }

        val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                marginEnd = dp(6)
            }
        }
        pillIconView = iconView

        val label = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1
        }
        pillLabelView = label

        pill.addView(iconView)
        pill.addView(label)
        return pill
    }

    private fun buildExpandedPanel(): LinearLayout {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(6).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(COLOR_SURFACE_PANEL)
                setStroke(dp(1), COLOR_BORDER)
            }
        }

        // Header row: status dot + title + collapse button
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val headerIcon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply {
                marginEnd = dp(6)
            }
        }
        panelIconView = headerIcon

        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        panelTitleView = title

        val collapseBtn = TextView(context).apply {
            text = "收起"
            setTextColor(COLOR_MUTED_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = roundedBg(COLOR_CHIP_IDLE, dp(8))
            setOnClickListener { setExpandedInternal(false) }
        }

        header.addView(headerIcon)
        header.addView(title)
        header.addView(collapseBtn)
        panel.addView(header)

        // Official Android / iOS quick-switch row
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(10)
            }
        }

        val androidChip = buildActionTextView("安卓官服").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                onSwitchMode(ProxyTargetMode.OfficialAndroid)
                setExpandedInternal(false)
            }
        }
        androidChipView = androidChip

        val iosChip = buildActionTextView("iOS 官服").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                onSwitchMode(ProxyTargetMode.OfficialIos)
                setExpandedInternal(false)
            }
        }
        iosChipView = iosChip

        modeRow.addView(androidChip)
        modeRow.addView(iosChip)
        panel.addView(modeRow)

        // Logged-in 3rd-party channels quick-switch section (shown only when >= 1 channel is logged in)
        val channelSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
        }
        val channelHeader = TextView(context).apply {
            text = "已登录渠道"
            setTextColor(COLOR_MUTED_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(5)
            }
        }
        val channelGrid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        channelSection.addView(channelHeader)
        channelSection.addView(channelGrid)
        channelSectionView = channelSection
        channelGridView = channelGrid
        panel.addView(channelSection)

        // Bottom actions: Open main app / Stop proxy
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
        }

        val openMainBtn = buildActionTextView("主界面").apply {
            setTextColor(Color.WHITE)
            background = roundedBg(COLOR_CHIP_IDLE, dp(10), COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                setExpandedInternal(false)
                onOpenMainApp()
            }
        }

        val stopBtn = buildActionTextView("停止代理").apply {
            setTextColor(Color.WHITE)
            background = roundedBg(COLOR_DANGER, dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                onStopProxy()
            }
        }

        actionRow.addView(openMainBtn)
        actionRow.addView(stopBtn)
        panel.addView(actionRow)

        return panel
    }

    private fun buildActionTextView(label: String): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(12), dp(7), dp(12), dp(7))
        minWidth = dp(82)
        maxLines = 1
    }

    private fun styleModeChip(view: TextView?, selected: Boolean) {
        if (view == null) return
        if (selected) {
            view.setTextColor(Color.WHITE)
            view.background = roundedBg(COLOR_ACCENT, dp(10))
        } else {
            view.setTextColor(COLOR_MUTED_TEXT)
            view.background = roundedBg(COLOR_CHIP_IDLE, dp(10), COLOR_BORDER)
        }
    }

    private fun roundedBg(fillColor: Int, radiusPx: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(dp(1), strokeColor)
            }
        }

    private fun screenSize(): Pair<Int, Int> {
        val wm = windowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm: DisplayMetrics = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()

    companion object {
        internal val COLOR_SURFACE_PILL = Color.parseColor("#D6141B2D")
        private val COLOR_SURFACE_PANEL = Color.parseColor("#EB141B2D")
        internal val COLOR_BORDER = Color.parseColor("#38FFFFFF")
        internal val COLOR_GREEN_DOT = Color.parseColor("#4ADE80")
        private val COLOR_ACCENT = Color.parseColor("#2563EB")
        internal val COLOR_CHIP_IDLE = Color.parseColor("#24FFFFFF")
        internal val COLOR_MUTED_TEXT = Color.parseColor("#CBD5E1")
        private val COLOR_DANGER = Color.parseColor("#DC2626")
    }
}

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
                setColor(ProxyFloatingOverlay.COLOR_SURFACE_PILL)
                setStroke(dp(1), ProxyFloatingOverlay.COLOR_BORDER)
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
            setTextColor(ProxyFloatingOverlay.COLOR_MUTED_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(ProxyFloatingOverlay.COLOR_CHIP_IDLE)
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
}
