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
import android.text.TextUtils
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
import android.widget.ScrollView
import android.widget.TextView
import me.naptila.neteaseios.channel.BrandVisuals
import me.naptila.neteaseios.channel.ChannelSavedAccount
import me.naptila.neteaseios.channel.ChannelStore
import me.naptila.neteaseios.channel.ChannelType
import me.naptila.neteaseios.channel.SavedQrChannelAccount
import kotlin.math.abs

/**
 * Lightweight native-View floating overlay attached to [MpayProxyService].
 * Keeps the proxy process visibly active in foreground-overlay state to resist OEM background
 * freezing during long game cold-starts, while providing quick Android/iOS switching and stop controls.
 */
internal class ProxyFloatingOverlay(
    private val context: Context,
    private val onSwitchMode: (ProxyTargetMode) -> Unit,
    private val onSwitchAccount: (ChannelType, String) -> Unit,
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
    private var savedQrSectionView: LinearLayout? = null
    private var savedQrListView: LinearLayout? = null
    private var accountSectionView: LinearLayout? = null
    private var accountHeaderLabelView: TextView? = null
    private var accountChevronView: TextView? = null
    private var accountScrollView: MaxHeightScrollView? = null
    private var accountListView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var expanded: Boolean = false
    private var accountsExpanded: Boolean = false
    private var currentMode: ProxyTargetMode = ProxyTargetMode.OfficialAndroid
    private var loggedInChannels: List<ChannelType> = emptyList()
    private var cachedQrAccounts: List<SavedQrChannelAccount> = emptyList()
    private var activeChannelAccounts: List<ChannelSavedAccount> = emptyList()
    private var activeAccountId: String = ""
    private var snappedRight: Boolean = true
    private var yRatio: Float = 0.28f

    fun showOrUpdate(
        mode: ProxyTargetMode,
        channels: List<ChannelType> = loggedInChannels,
        channelAccounts: List<ChannelSavedAccount> = activeChannelAccounts,
        selectedAccountId: String = activeAccountId,
        savedQrAccounts: List<SavedQrChannelAccount> = cachedQrAccounts,
    ) {
        runOnMain {
            if (mode != currentMode) {
                accountsExpanded = false
            }
            currentMode = mode
            loggedInChannels = channels
            cachedQrAccounts = savedQrAccounts
            activeChannelAccounts = channelAccounts
            activeAccountId = selectedAccountId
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
                accountScrollView?.requestLayout()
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
        savedQrSectionView = null
        savedQrListView = null
        accountSectionView = null
        accountHeaderLabelView = null
        accountChevronView = null
        accountScrollView = null
        accountListView = null
        layoutParams = null
        expanded = false
        accountsExpanded = false
        if (view != null) {
            runCatching { windowManager?.removeView(view) }
        }
    }

    private fun setExpandedInternal(expand: Boolean) {
        expanded = expand
        if (!expand) {
            accountsExpanded = false
        }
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
            is ProxyTargetMode.SavedQr -> ChannelStore.qrChannelDisplayName(mode.loginChannel)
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
        rebuildSavedQrChipsInternal()
        rebuildAccountSelectorInternal()
    }

    private fun applyModeIcon(view: ImageView?, mode: ProxyTargetMode) {
        if (view == null) return
        val visual = BrandVisuals.forMode(mode)
        view.setImageResource(visual.drawableRes)
        val tint = visual.overlayTintArgb
        if (tint != null) view.setColorFilter(tint) else view.clearColorFilter()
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

    private fun rebuildSavedQrChipsInternal() {
        val section = savedQrSectionView ?: return
        val list = savedQrListView ?: return
        list.removeAllViews()
        if (cachedQrAccounts.isEmpty()) {
            section.visibility = View.GONE
            return
        }
        section.visibility = View.VISIBLE
        val activeQrId = (currentMode as? ProxyTargetMode.SavedQr)?.recordId
        cachedQrAccounts.take(4).forEachIndexed { idx, acct ->
            val isSelected = acct.id == activeQrId
            val chip = TextView(context).apply {
                text = if (isSelected) "✓ ${acct.displayLabel}" else acct.displayLabel
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(9), dp(6), dp(9), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) topMargin = dp(4)
                }
                setOnClickListener {
                    onSwitchMode(
                        ProxyTargetMode.SavedQr(
                            recordId = acct.id,
                            loginChannel = acct.loginChannel,
                            label = acct.displayLabel,
                        ),
                    )
                    setExpandedInternal(false)
                }
            }
            styleModeChip(chip, selected = isSelected)
            list.addView(chip)
        }
    }

    private fun rebuildAccountSelectorInternal() {
        val section = accountSectionView ?: return
        val headerLabel = accountHeaderLabelView ?: return
        val chevron = accountChevronView ?: return
        val scroll = accountScrollView ?: return
        val list = accountListView ?: return
        val activeChannel = (currentMode as? ProxyTargetMode.Channel)?.channelType

        if (activeChannel == null || activeChannelAccounts.size <= 1) {
            section.visibility = View.GONE
            accountsExpanded = false
            scroll.visibility = View.GONE
            list.removeAllViews()
            return
        }

        section.visibility = View.VISIBLE
        val activeAcct = activeChannelAccounts.firstOrNull { it.id == activeAccountId }
            ?: activeChannelAccounts.first()
        headerLabel.text = "账号：${activeAcct.nick}"
        chevron.text = "${activeChannelAccounts.size} ${if (accountsExpanded) "▴" else "▾"}"
        scroll.visibility = if (accountsExpanded) View.VISIBLE else View.GONE
        list.removeAllViews()

        if (!accountsExpanded) return

        val duplicateNicks = activeChannelAccounts.groupingBy { it.nick }.eachCount().filterValues { it > 1 }.keys
        activeChannelAccounts.forEachIndexed { idx, acct ->
            val isCurrent = acct.id == activeAcct.id
            val tail = if (acct.nick in duplicateNicks) {
                val t = acct.uid.ifBlank { acct.id }.takeLast(4)
                if (t.isNotBlank()) " (…$t)" else ""
            } else {
                ""
            }
            val itemView = TextView(context).apply {
                text = if (isCurrent) "✓ ${acct.nick}$tail" else "${acct.nick}$tail"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(9), dp(6), dp(9), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) topMargin = dp(4)
                }
                setOnClickListener {
                    if (!isCurrent) {
                        onSwitchAccount(activeChannel, acct.id)
                    }
                    setExpandedInternal(false)
                }
            }
            styleModeChip(itemView, selected = isCurrent)
            list.addView(itemView)
        }
        scroll.scrollTo(0, 0)
        scroll.requestLayout()
    }

    private fun computeAccountListMaxHeight(): Int {
        val (sw, sh) = screenSize()
        val isLandscape = sw > sh
        val channelRows = if (loggedInChannels.isEmpty()) {
            0
        } else {
            val cols = if (loggedInChannels.size <= 2) loggedInChannels.size else 3
            (loggedInChannels.size + cols - 1) / cols
        }
        val reservedPx = dp(200) + channelRows * dp(36)
        val availablePx = (sh - reservedPx).coerceAtLeast(dp(72))
        val capPx = if (isLandscape) dp(128) else dp(220)
        return availablePx.coerceAtMost(capPx)
    }

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightProvider: () -> Int,
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxPx = maxHeightProvider().coerceAtLeast(1)
            val clampedSpec = MeasureSpec.makeMeasureSpec(maxPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, clampedSpec)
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
            background = roundedBg(COLOR_SURFACE_PILL, dp(18), COLOR_BORDER)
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
            background = roundedBg(COLOR_SURFACE_PANEL, dp(16), COLOR_BORDER)
        }

        // Header row: mode icon + title + collapse button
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

        // Saved 3rd-party QR scan cache quick-switch section (shown only when >= 1 cached QR exists)
        val savedQrSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
        }
        val savedQrHeader = TextView(context).apply {
            text = "扫码缓存"
            setTextColor(COLOR_MUTED_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(5)
            }
        }
        val savedQrList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        savedQrSection.addView(savedQrHeader)
        savedQrSection.addView(savedQrList)
        savedQrSectionView = savedQrSection
        savedQrListView = savedQrList
        panel.addView(savedQrSection)

        // Expandable channel multi-account selector (shown only when active channel has >= 2 accounts)
        val accountSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(8)
            }
        }
        val accountTrigger = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = roundedBg(COLOR_CHIP_IDLE, dp(10), COLOR_BORDER)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener {
                accountsExpanded = !accountsExpanded
                rebuildAccountSelectorInternal()
                rootView?.post { clampToScreen(snapEdge = false) }
            }
        }
        val accountHeaderLabel = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        val accountChevron = TextView(context).apply {
            setTextColor(COLOR_MUTED_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
        }
        accountTrigger.addView(accountHeaderLabel)
        accountTrigger.addView(accountChevron)
        val accountScroll = MaxHeightScrollView(context) { computeAccountListMaxHeight() }.apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(5)
            }
        }
        val accountList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        accountScroll.addView(accountList)
        accountSection.addView(accountTrigger)
        accountSection.addView(accountScroll)
        accountSectionView = accountSection
        accountHeaderLabelView = accountHeaderLabel
        accountChevronView = accountChevron
        accountScrollView = accountScroll
        accountListView = accountList
        panel.addView(accountSection)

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
        private const val COLOR_SURFACE_PILL = 0xD6141B2D.toInt()
        private const val COLOR_SURFACE_PANEL = 0xEB141B2D.toInt()
        private const val COLOR_BORDER = 0x38FFFFFF
        private const val COLOR_ACCENT = 0xFF2563EB.toInt()
        private const val COLOR_CHIP_IDLE = 0x24FFFFFF
        private const val COLOR_MUTED_TEXT = 0xFFCBD5E1.toInt()
        private const val COLOR_DANGER = 0xFFDC2626.toInt()
    }
}
