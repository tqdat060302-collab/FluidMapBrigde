package com.local.fluidmap

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

class NavPillService : Service() {

    companion object {
        const val ACTION_REFRESH_LAYOUT = "com.local.fluidmap.REFRESH_LAYOUT"
        const val ACTION_START_MOCK = "com.local.fluidmap.START_MOCK"
        const val ACTION_STOP = "com.local.fluidmap.STOP"

        private const val CHANNEL_ID = "fluid_pill_channel"
        private const val NOTIFICATION_ID = 4201

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var wmParams: WindowManager.LayoutParams
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fluidInterpolator = PathInterpolator(0.18f, 1.06f, 0.32f, 1.0f)
    private val settleInterpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
    private val distNumRegex = Regex("""^(\d+(?:[.,]\d+)?)\s*(km|m)$""", RegexOption.IGNORE_CASE)

    private lateinit var glassDrawable: LiquidGlassDrawable
    private var rootFrame: FrameLayout? = null
    private var pillContainer: FrameLayout? = null

    private var compactRow: LinearLayout? = null
    private var leftWing: LinearLayout? = null
    private var cutoutSpacer: View? = null
    private var rightWingTv: TextView? = null
    private var compactIconIv: ImageView? = null
    private var compactArrowView: TurnArrowView? = null
    private var compactDistTv: TextView? = null

    private var expandedCol: LinearLayout? = null
    private var expIconBox: FrameLayout? = null
    private var expIconIv: ImageView? = null
    private var expArrowView: TurnArrowView? = null
    private var expDistTv: TextView? = null
    private var expEtaChip: TextView? = null
    private var expSubTv: TextView? = null
    private var expMetaTv: TextView? = null
    private var btnOpenTv: TextView? = null

    private var morphAnimator: ValueAnimator? = null
    private var shimmerAnimator: ValueAnimator? = null
    private var currentAccentColor: Int = Color.parseColor("#34E882")
    private var lastStepSignature: String = ""

    private var compactW: Int = 0
    private var compactH: Int = 0
    private var cutoutGapPx: Int = 0
    private var isAdded = false
    private var isExpanded = false
    private var isHiding = false
    private var isMocking = false
    private var mockIdx = 0

    private val mockSteps = listOf(
        NavData("250m", "Rẽ phải vào Đ. Nguyễn Văn Linh", "8 phút · 3,2 km · 20:25", "8p", TurnType.RIGHT, isMock = true),
        NavData("80m", "Vào vòng xuyến, lối ra thứ 2", "6 phút · 2,4 km · 20:23", "6p", TurnType.ROUNDABOUT, isMock = true),
        NavData("1,2km", "Đi thẳng theo Đại lộ Hòa Bình", "4 phút · 1,2 km · 20:21", "4p", TurnType.STRAIGHT, isMock = true),
        NavData("0m", "Đã đến nơi (mô phỏng)", "Hoàn tất lộ trình", "✓", TurnType.ARRIVED, isMock = true)
    )

    private val autoCollapseRunnable = Runnable {
        if (isExpanded) setExpanded(false)
    }

    private val mockRunnable = object : Runnable {
        override fun run() {
            if (!isMocking) return
            val step = mockSteps[mockIdx % mockSteps.size]
            mockIdx++
            NavStateBus.post(step)
            mainHandler.postDelayed(this, 4000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createChannel()
        startForegroundCompat()
        buildOverlay()

        NavStateBus.onUpdate = { data ->
            mainHandler.post {
                if (data != null && !data.isMock && isMocking) {
                    isMocking = false
                    mainHandler.removeCallbacks(mockRunnable)
                }
                render(data)
            }
        }

        NavStateBus.lastData?.let { render(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMock()
                NavStateBus.post(null)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_LAYOUT -> {
                applyMetrics()
            }
            ACTION_START_MOCK -> {
                startMock()
            }
            else -> {
                if (!isAdded && Settings.canDrawOverlays(this)) {
                    ensureAttached()
                }
                NavStateBus.lastData?.let { render(it) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        stopMock()
        morphAnimator?.cancel()
        shimmerAnimator?.cancel()
        pillContainer?.animate()?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        NavStateBus.onUpdate = null
        detachOverlay()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startMock() {
        isMocking = true
        mockIdx = 0
        mainHandler.removeCallbacks(mockRunnable)
        mainHandler.post(mockRunnable)
    }

    private fun stopMock() {
        isMocking = false
        mainHandler.removeCallbacks(mockRunnable)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Hiển thị Floating Pill",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                description = "Giữ dịch vụ hiển thị viên nang dẫn đường"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun startForegroundCompat() {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle("Fluid Map Bridge đang hoạt động")
            .setContentText("Giao diện Liquid Glass quanh cam đục lỗ")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildOverlay() {
        val prefs = NavPrefs.get(this)
        val topY = prefs.getInt(NavPrefs.KEY_TOP_Y_DP, NavPrefs.DEFAULT_TOP_Y_DP).dp()

        wmParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topY - 2.dp()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(8.dp(), 2.dp(), 8.dp(), 12.dp())
        }

        glassDrawable = LiquidGlassDrawable(resources.displayMetrics.density).apply {
            accentColor = currentAccentColor
        }

        val pill = FrameLayout(this).apply {
            background = glassDrawable
            elevation = 10f.dp()
            clipToOutline = true
            visibility = View.GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                setExpanded(!isExpanded)
            }
        }
        attachPressBounce(pill)

        val compact = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(8.dp(), 0, 3.dp(), 0)
        }

        val cIcon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        val cArrow = TurnArrowView(this).apply {
            setArrowColor(currentAccentColor)
        }
        val cDist = TextView(this).apply {
            setTextColor(Color.parseColor("#F5FFFFFF"))
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            letterSpacing = -0.02f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(3.dp(), 0, 0, 0)
        }
        left.addView(cIcon, LinearLayout.LayoutParams(15.dp(), 15.dp()))
        left.addView(cArrow, LinearLayout.LayoutParams(14.dp(), 14.dp()))
        left.addView(cDist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val gap = View(this)

        val right = TextView(this).apply {
            setTextColor(lightenColor(currentAccentColor, 0.35f))
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            letterSpacing = -0.01f
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            maxLines = 1
            setPadding(3.dp(), 0, 9.dp(), 0)
        }

        compact.addView(left)
        compact.addView(gap)
        compact.addView(right)

        val expanded = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            setPadding(14.dp(), 12.dp(), 14.dp(), 11.dp())
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val eBox = FrameLayout(this).apply {
            background = makeIconBoxBg(currentAccentColor)
        }
        val eIcon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        val eArrow = TurnArrowView(this).apply {
            setArrowColor(currentAccentColor)
        }
        eBox.addView(eIcon, FrameLayout.LayoutParams(24.dp(), 24.dp(), Gravity.CENTER))
        eBox.addView(eArrow, FrameLayout.LayoutParams(22.dp(), 22.dp(), Gravity.CENTER))

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(11.dp(), 0, 8.dp(), 0)
        }
        val titleLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val eDist = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            maxLines = 1
        }
        val eEta = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(8.dp(), 3.dp(), 8.dp(), 3.dp())
        }
        titleLine.addView(eDist, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleLine.addView(eEta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val eSub = TextView(this).apply {
            setTextColor(Color.parseColor("#E6FFFFFF"))
            textSize = 12.5f
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 3.dp(), 0, 0)
        }
        val eMeta = TextView(this).apply {
            setTextColor(Color.parseColor("#99E5E9F0"))
            textSize = 11f
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 3.dp(), 0, 0)
        }
        textCol.addView(titleLine)
        textCol.addView(eSub)
        textCol.addView(eMeta)

        topRow.addView(eBox, LinearLayout.LayoutParams(40.dp(), 40.dp()))
        topRow.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 11.dp(), 0, 0)
        }

        val btnOpen = makeGlassChip("Mở Maps", accentTintBg(currentAccentColor), lightenColor(currentAccentColor, 0.45f), withAlpha(currentAccentColor, 115)) {
            openNavigation()
            setExpanded(false)
        }
        val btnCollapse = makeGlassChip("Thu gọn", Color.parseColor("#24FFFFFF"), Color.parseColor("#EEFFFFFF"), Color.parseColor("#38FFFFFF")) {
            setExpanded(false)
        }
        val btnStop = makeGlassChip("Tắt", Color.parseColor("#2EFF5C5C"), Color.parseColor("#FF8D85"), Color.parseColor("#52FF6961")) {
            stopMock()
            NavStateBus.post(null)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        btnRow.addView(btnOpen, LinearLayout.LayoutParams(0, 32.dp(), 1.35f).apply { rightMargin = 7.dp() })
        btnRow.addView(btnCollapse, LinearLayout.LayoutParams(0, 32.dp(), 1f).apply { rightMargin = 7.dp() })
        btnRow.addView(btnStop, LinearLayout.LayoutParams(0, 32.dp(), 0.72f))

        expanded.addView(topRow)
        expanded.addView(btnRow)

        pill.addView(compact, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        pill.addView(expanded, FrameLayout.LayoutParams(targetExpandedWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        root.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        rootFrame = root
        pillContainer = pill
        compactRow = compact
        leftWing = left
        cutoutSpacer = gap
        rightWingTv = right
        compactIconIv = cIcon
        compactArrowView = cArrow
        compactDistTv = cDist
        expandedCol = expanded
        expIconBox = eBox
        expIconIv = eIcon
        expArrowView = eArrow
        expDistTv = eDist
        expEtaChip = eEta
        expSubTv = eSub
        expMetaTv = eMeta
        btnOpenTv = btnOpen

        applyMetrics()
        ensureAttached()
    }

    private fun makeGlassChip(
        label: String,
        bgColor: Int,
        textColor: Int,
        strokeColor: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            includeFontPadding = false
            setTextColor(textColor)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 16f.dp()
                setStroke(1.dp(), strokeColor)
            }
            attachPressBounce(this)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPressBounce(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.955f).scaleY(0.955f).setDuration(90).setInterpolator(settleInterpolator).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(fluidInterpolator).start()
                }
            }
            false
        }
    }

    private fun ensureAttached() {
        if (isAdded || rootFrame == null || !Settings.canDrawOverlays(this)) return
        try {
            windowManager.addView(rootFrame, wmParams)
            isAdded = true
        } catch (_: Exception) {
        }
    }

    private fun detachOverlay() {
        if (!isAdded || rootFrame == null) return
        try {
            windowManager.removeView(rootFrame)
        } catch (_: Exception) {
        } finally {
            isAdded = false
        }
    }

    private fun applyMetrics() {
        val prefs = NavPrefs.get(this)
        val topY = prefs.getInt(NavPrefs.KEY_TOP_Y_DP, NavPrefs.DEFAULT_TOP_Y_DP).dp()
        val gap = prefs.getInt(NavPrefs.KEY_CUTOUT_GAP_DP, NavPrefs.DEFAULT_CUTOUT_GAP_DP).dp()
        val wing = prefs.getInt(NavPrefs.KEY_WING_WIDTH_DP, NavPrefs.DEFAULT_WING_WIDTH_DP).dp()
        val h = prefs.getInt(NavPrefs.KEY_HEIGHT_DP, NavPrefs.DEFAULT_HEIGHT_DP).dp()

        cutoutGapPx = gap
        compactW = wing * 2 + gap
        compactH = h
        glassDrawable.cutoutGapPx = gap.toFloat()

        if (::wmParams.isInitialized) {
            wmParams.y = topY - 2.dp()
            if (isAdded && rootFrame != null) {
                try {
                    windowManager.updateViewLayout(rootFrame, wmParams)
                } catch (_: Exception) {
                }
            }
        }

        leftWing?.layoutParams = LinearLayout.LayoutParams(wing, h)
        cutoutSpacer?.layoutParams = LinearLayout.LayoutParams(gap, h)
        rightWingTv?.layoutParams = LinearLayout.LayoutParams(wing, h)
        compactRow?.layoutParams = FrameLayout.LayoutParams(compactW, compactH, Gravity.CENTER)

        if (!isExpanded && morphAnimator?.isRunning != true) {
            pillContainer?.layoutParams = FrameLayout.LayoutParams(compactW, compactH, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            glassDrawable.cornerRadiusPx = compactH / 2f
            glassDrawable.expandFraction = 0f
        }
    }

    private fun render(data: NavData?) {
        val pill = pillContainer ?: return
        if (data == null) {
            mainHandler.removeCallbacks(autoCollapseRunnable)
            morphAnimator?.cancel()
            shimmerAnimator?.cancel()
            lastStepSignature = ""
            isExpanded = false
            if (pill.visibility == View.VISIBLE && !isHiding) {
                isHiding = true
                pill.animate()
                    .alpha(0f)
                    .scaleX(0.84f)
                    .scaleY(0.84f)
                    .setDuration(170)
                    .setInterpolator(settleInterpolator)
                    .withEndAction {
                        isHiding = false
                        pill.visibility = View.GONE
                        pill.alpha = 1f
                        pill.scaleX = 1f
                        pill.scaleY = 1f
                        compactRow?.visibility = View.VISIBLE
                        compactRow?.alpha = 1f
                        expandedCol?.visibility = View.GONE
                        expandedCol?.alpha = 0f
                        pill.layoutParams = FrameLayout.LayoutParams(compactW, compactH, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                        glassDrawable.cornerRadiusPx = compactH / 2f
                        glassDrawable.expandFraction = 0f
                    }
                    .start()
            }
            return
        }

        ensureAttached()
        val wasHidden = pill.visibility != View.VISIBLE || isHiding
        isHiding = false
        pill.animate().cancel()

        val accent = resolveAccentColor(data.turnType, data.distanceText)
        currentAccentColor = accent
        applyAccentTheme(accent)

        if (data.iconBitmap != null) {
            compactIconIv?.setImageBitmap(data.iconBitmap)
            compactIconIv?.visibility = View.VISIBLE
            compactArrowView?.visibility = View.GONE
            expIconIv?.setImageBitmap(data.iconBitmap)
            expIconIv?.visibility = View.VISIBLE
            expArrowView?.visibility = View.GONE
        } else {
            compactIconIv?.visibility = View.GONE
            compactArrowView?.setTurn(data.turnType, accent)
            compactArrowView?.visibility = View.VISIBLE
            expIconIv?.visibility = View.GONE
            expArrowView?.setTurn(data.turnType, accent)
            expArrowView?.visibility = View.VISIBLE
        }

        compactDistTv?.text = data.distanceText
        rightWingTv?.text = data.shortEta
        expDistTv?.text = data.distanceText
        expSubTv?.text = data.instruction
        expMetaTv?.text = data.metaText.ifBlank { "Google Maps" }

        if (data.shortEta.isNotBlank()) {
            expEtaChip?.text = data.shortEta
            expEtaChip?.visibility = View.VISIBLE
        } else {
            expEtaChip?.visibility = View.GONE
        }

        if (wasHidden) {
            pill.visibility = View.VISIBLE
            pill.alpha = 0f
            pill.scaleX = 0.84f
            pill.scaleY = 0.84f
            if (!isExpanded) {
                compactRow?.visibility = View.VISIBLE
                compactRow?.alpha = 1f
                expandedCol?.visibility = View.GONE
                expandedCol?.alpha = 0f
                pill.layoutParams = FrameLayout.LayoutParams(compactW, compactH, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                glassDrawable.cornerRadiusPx = compactH / 2f
                glassDrawable.expandFraction = 0f
            }
            pill.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(260)
                .setInterpolator(fluidInterpolator)
                .start()
        }

        val sig = "${data.turnType}|${data.distanceText}|${data.instruction}"
        if (sig != lastStepSignature) {
            lastStepSignature = sig
            playGlassShimmer()
        }
    }

    private fun resolveAccentColor(turnType: TurnType, distanceText: String): Int {
        val m = distNumRegex.find(distanceText.trim())
        val isUrgent = if (m != null) {
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 999.0
            m.groupValues[2].equals("m", ignoreCase = true) && v <= 100.0
        } else {
            false
        }
        return when {
            turnType == TurnType.ARRIVED -> Color.parseColor("#34E882")
            turnType == TurnType.U_TURN -> Color.parseColor("#FFB443")
            isUrgent && turnType != TurnType.STRAIGHT -> Color.parseColor("#FFB84D")
            turnType == TurnType.ROUNDABOUT -> Color.parseColor("#47D7FF")
            turnType == TurnType.STRAIGHT -> Color.parseColor("#6CE0FF")
            else -> Color.parseColor("#34E882")
        }
    }

    private fun applyAccentTheme(accent: Int) {
        glassDrawable.accentColor = accent
        rightWingTv?.setTextColor(lightenColor(accent, 0.35f))
        expIconBox?.background = makeIconBoxBg(accent)
        expEtaChip?.setTextColor(lightenColor(accent, 0.4f))
        expEtaChip?.background = GradientDrawable().apply {
            setColor(withAlpha(accent, 38))
            cornerRadius = 10f.dp()
            setStroke(1.dp(), withAlpha(accent, 95))
        }
        btnOpenTv?.setTextColor(lightenColor(accent, 0.45f))
        btnOpenTv?.background = GradientDrawable().apply {
            setColor(accentTintBg(accent))
            cornerRadius = 16f.dp()
            setStroke(1.dp(), withAlpha(accent, 115))
        }
    }

    private fun makeIconBoxBg(accent: Int): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(withAlpha(accent, 58), withAlpha(accent, 22))
    ).apply {
        cornerRadius = 13f.dp()
        setStroke(1.dp(), withAlpha(accent, 92))
    }

    private fun playGlassShimmer() {
        shimmerAnimator?.cancel()
        shimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 680L
            interpolator = settleInterpolator
            addUpdateListener { anim ->
                glassDrawable.setShimmer(anim.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (shimmerAnimator === animation) {
                        glassDrawable.setShimmer(-1f)
                    }
                }
            })
            start()
        }
    }

    private fun setExpanded(expand: Boolean) {
        val pill = pillContainer ?: return
        val compact = compactRow ?: return
        val expanded = expandedCol ?: return
        if (isExpanded == expand && morphAnimator?.isRunning != true) return

        isExpanded = expand
        mainHandler.removeCallbacks(autoCollapseRunnable)
        morphAnimator?.cancel()

        val expW = targetExpandedWidth()
        expanded.layoutParams = FrameLayout.LayoutParams(expW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        expanded.measure(
            View.MeasureSpec.makeMeasureSpec(expW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val expH = expanded.measuredHeight.coerceAtLeast(110.dp())

        val startW = pill.width.takeIf { it > 0 } ?: if (expand) compactW else expW
        val startH = pill.height.takeIf { it > 0 } ?: if (expand) compactH else expH
        val startR = glassDrawable.cornerRadiusPx
        val startFrac = glassDrawable.expandFraction

        val endW = if (expand) expW else compactW
        val endH = if (expand) expH else compactH
        val endR = if (expand) 24f.dp() else compactH / 2f
        val endFrac = if (expand) 1f else 0f

        compact.visibility = View.VISIBLE
        expanded.visibility = View.VISIBLE

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expand) 310L else 240L
            interpolator = if (expand) fluidInterpolator else settleInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val fc = f.coerceIn(0f, 1f)
                val curW = (startW + (endW - startW) * f).roundToInt().coerceAtLeast(1)
                val curH = (startH + (endH - startH) * f).roundToInt().coerceAtLeast(1)

                val lp = pill.layoutParams as FrameLayout.LayoutParams
                lp.width = curW
                lp.height = curH
                pill.layoutParams = lp

                glassDrawable.cornerRadiusPx = (startR + (endR - startR) * f).coerceIn(0f, curH / 2f)
                glassDrawable.expandFraction = (startFrac + (endFrac - startFrac) * f).coerceIn(0f, 1f)

                if (expand) {
                    compact.alpha = (1f - fc / 0.35f).coerceIn(0f, 1f)
                    expanded.alpha = ((fc - 0.25f) / 0.6f).coerceIn(0f, 1f)
                } else {
                    expanded.alpha = (1f - fc / 0.32f).coerceIn(0f, 1f)
                    compact.alpha = ((fc - 0.42f) / 0.58f).coerceIn(0f, 1f)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (morphAnimator !== animation) return
                    val lp = pill.layoutParams as FrameLayout.LayoutParams
                    lp.width = endW
                    lp.height = endH
                    pill.layoutParams = lp
                    glassDrawable.cornerRadiusPx = endR.coerceIn(0f, endH / 2f)
                    glassDrawable.expandFraction = endFrac

                    if (expand) {
                        compact.visibility = View.GONE
                        compact.alpha = 0f
                        expanded.visibility = View.VISIBLE
                        expanded.alpha = 1f
                        playGlassShimmer()
                        mainHandler.postDelayed(autoCollapseRunnable, 6000L)
                    } else {
                        expanded.visibility = View.GONE
                        expanded.alpha = 0f
                        compact.visibility = View.VISIBLE
                        compact.alpha = 1f
                    }
                }
            })
        }
        morphAnimator = animator
        animator.start()
    }

    private fun targetExpandedWidth(): Int {
        return minOf(resources.displayMetrics.widthPixels - 28.dp(), 348.dp())
    }

    private fun openNavigation() {
        val ci = NavStateBus.lastData?.contentIntent
        if (ci != null) {
            try {
                ci.send()
                return
            } catch (_: PendingIntent.CanceledException) {
            }
        }
        try {
            val launch = packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
            }
        } catch (_: Exception) {
        }
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
    private fun Float.dp(): Float = this * resources.displayMetrics.density

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun lightenColor(color: Int, factor: Float): Int {
        val f = factor.coerceIn(0f, 1f)
        val r = (Color.red(color) + (255 - Color.red(color)) * f).roundToInt()
        val g = (Color.green(color) + (255 - Color.green(color)) * f).roundToInt()
        val b = (Color.blue(color) + (255 - Color.blue(color)) * f).roundToInt()
        return Color.rgb(r, g, b)
    }

    private fun accentTintBg(accent: Int): Int = Color.argb(
        68,
        (Color.red(accent) * 0.65f).roundToInt(),
        (Color.green(accent) * 0.65f).roundToInt(),
        (Color.blue(accent) * 0.65f).roundToInt()
    )
}

private class LiquidGlassDrawable(private val density: Float) : Drawable() {

    var cornerRadiusPx: Float = 14f * density
        set(value) {
            if (abs(field - value) > 0.25f) {
                field = value
                invalidateSelf()
            }
        }

    var accentColor: Int = Color.parseColor("#34E882")
        set(value) {
            if (field != value) {
                field = value
                dirtyShaders = true
                invalidateSelf()
            }
        }

    var expandFraction: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (abs(field - clamped) > 0.005f) {
                field = clamped
                dirtyShaders = true
                invalidateSelf()
            }
        }

    var cutoutGapPx: Float = 32f * density
        set(value) {
            if (abs(field - value) > 0.5f) {
                field = value
                dirtyShaders = true
                invalidateSelf()
            }
        }

    private var shimmerProgress: Float = -1f
    private var dirtyShaders: Boolean = true
    private var shimmerBandW: Float = 1f

    private val rect = RectF()
    private val insetRect = RectF()
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cutoutPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bouncePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
    }
    private val innerBevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.65f * density
    }
    private val shimmerMatrix = Matrix()
    private var shimmerShader: LinearGradient? = null

    fun setShimmer(progress: Float) {
        shimmerProgress = progress
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        dirtyShaders = true
    }

    private fun rebuildShaders(w: Float, h: Float) {
        val topBody = blend(Color.parseColor("#E3131720"), Color.parseColor("#CE18202D"), expandFraction)
        val midBody = blend(Color.parseColor("#EB090C12"), Color.parseColor("#DB0B0F17"), expandFraction)
        val botBody = blend(Color.parseColor("#E80E131B"), Color.parseColor("#D6101824"), expandFraction)
        bodyPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(topBody, midBody, botBody),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        val cx = w / 2f
        val halfGap = (cutoutGapPx * 0.55f).coerceAtLeast(10f * density)
        val feather = 18f * density
        val leftX = (cx - halfGap - feather).coerceAtLeast(0f)
        val rightX = (cx + halfGap + feather).coerceAtMost(w)
        val span = (rightX - leftX).coerceAtLeast(1f)
        val s1 = ((cx - halfGap - leftX) / span).coerceIn(0f, 0.49f)
        val s2 = ((cx + halfGap - leftX) / span).coerceIn(0.51f, 1f)
        cutoutPaint.shader = LinearGradient(
            leftX, 0f, rightX, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(225, 0, 0, 0),
                Color.argb(225, 0, 0, 0),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, s1, s2, 1f),
            Shader.TileMode.CLAMP
        )

        val glowR = (maxOf(w * 0.36f, h * 1.15f)).coerceAtLeast(1f)
        val glowAlpha = blendAlpha(48, 38, expandFraction)
        glowPaint.shader = RadialGradient(
            minOf(24f * density, w * 0.22f),
            h * 0.5f,
            glowR,
            intArrayOf(
                Color.argb(glowAlpha, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        glintPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.54f,
            intArrayOf(
                Color.argb(blendAlpha(46, 56, expandFraction), 255, 255, 255),
                Color.argb(14, 235, 248, 255),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )

        bouncePaint.shader = LinearGradient(
            0f, h * 0.62f, 0f, h,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(24, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )

        shimmerBandW = (w * 0.55f).coerceAtLeast(64f * density)
        shimmerShader = LinearGradient(
            0f, 0f, shimmerBandW, h * 0.4f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(36, 255, 255, 255),
                Color.argb(18, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
        shimmerPaint.shader = shimmerShader

        rimPaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                Color.argb(155, 255, 255, 255),
                Color.argb(62, 180, 235, 255),
                Color.argb(32, 255, 255, 255),
                Color.argb(105, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            ),
            floatArrayOf(0f, 0.34f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )

        innerBevelPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.argb(46, 255, 255, 255),
                Color.argb(8, 255, 255, 255),
                Color.argb(26, 255, 255, 255)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        dirtyShaders = false
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        if (dirtyShaders) rebuildShaders(w, h)

        val r = cornerRadiusPx.coerceIn(0f, h / 2f)
        rect.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat())

        canvas.drawRoundRect(rect, r, r, bodyPaint)

        if (expandFraction < 0.85f && cutoutGapPx > 0f) {
            cutoutPaint.alpha = ((1f - expandFraction / 0.85f) * 255f).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, r, r, cutoutPaint)
        }

        canvas.drawRoundRect(rect, r, r, glowPaint)
        canvas.drawRoundRect(rect, r, r, bouncePaint)

        val glintInset = 1.2f * density
        insetRect.set(rect.left + glintInset, rect.top + glintInset, rect.right - glintInset, rect.bottom - glintInset)
        val innerR = (r - glintInset).coerceAtLeast(0f)
        canvas.drawRoundRect(insetRect, innerR, innerR, glintPaint)

        if (shimmerProgress in 0f..1f && shimmerShader != null) {
            val dx = -shimmerBandW + (w + shimmerBandW * 2f) * shimmerProgress
            shimmerMatrix.setTranslate(dx, 0f)
            shimmerShader?.setLocalMatrix(shimmerMatrix)
            canvas.drawRoundRect(rect, r, r, shimmerPaint)
        }

        val halfStroke = rimPaint.strokeWidth / 2f
        insetRect.set(rect.left + halfStroke, rect.top + halfStroke, rect.right - halfStroke, rect.bottom - halfStroke)
        canvas.drawRoundRect(insetRect, (r - halfStroke).coerceAtLeast(0f), (r - halfStroke).coerceAtLeast(0f), rimPaint)

        val bevelInset = rimPaint.strokeWidth + innerBevelPaint.strokeWidth / 2f
        insetRect.set(rect.left + bevelInset, rect.top + bevelInset, rect.right - bevelInset, rect.bottom - bevelInset)
        canvas.drawRoundRect(insetRect, (r - bevelInset).coerceAtLeast(0f), (r - bevelInset).coerceAtLeast(0f), innerBevelPaint)
    }

    override fun getOutline(outline: Outline) {
        if (!bounds.isEmpty) {
            outline.setRoundRect(bounds, cornerRadiusPx.coerceIn(0f, bounds.height() / 2f))
            outline.alpha = 0.72f
        }
    }

    override fun setAlpha(alpha: Int) {
        bodyPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bodyPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun blend(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * f).roundToInt(),
            (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).roundToInt(),
            (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).roundToInt(),
            (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).roundToInt()
        )
    }

    private fun blendAlpha(a1: Int, a2: Int, t: Float): Int =
        (a1 + (a2 - a1) * t.coerceIn(0f, 1f)).roundToInt()
}

private class TurnArrowView(context: android.content.Context) : View(context) {

    private var turnType: TurnType = TurnType.STRAIGHT
    private val path = Path()
    private val arcRect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#34E882")
    }

    fun setArrowColor(color: Int) {
        paint.color = color
        invalidate()
    }

    fun setTurn(type: TurnType, color: Int) {
        turnType = type
        paint.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val s = minOf(w, h) / 24f
        val ox = (w - 24f * s) / 2f
        val oy = (h - 24f * s) / 2f
        fun px(x: Float) = ox + x * s
        fun py(y: Float) = oy + y * s

        paint.strokeWidth = (2.7f * s).coerceAtLeast(1.8f)
        path.reset()

        when (turnType) {
            TurnType.STRAIGHT -> {
                path.moveTo(px(12f), py(19.5f))
                path.lineTo(px(12f), py(5f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(7f), py(10f))
                path.lineTo(px(12f), py(5f))
                path.lineTo(px(17f), py(10f))
                canvas.drawPath(path, paint)
            }
            TurnType.LEFT -> {
                path.moveTo(px(16.5f), py(19.5f))
                path.lineTo(px(16.5f), py(12.5f))
                path.quadTo(px(16.5f), py(9.5f), px(13.5f), py(9.5f))
                path.lineTo(px(5.5f), py(9.5f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(9.5f), py(5.5f))
                path.lineTo(px(5.5f), py(9.5f))
                path.lineTo(px(9.5f), py(13.5f))
                canvas.drawPath(path, paint)
            }
            TurnType.RIGHT -> {
                path.moveTo(px(7.5f), py(19.5f))
                path.lineTo(px(7.5f), py(12.5f))
                path.quadTo(px(7.5f), py(9.5f), px(10.5f), py(9.5f))
                path.lineTo(px(18.5f), py(9.5f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(14.5f), py(5.5f))
                path.lineTo(px(18.5f), py(9.5f))
                path.lineTo(px(14.5f), py(13.5f))
                canvas.drawPath(path, paint)
            }
            TurnType.SLIGHT_LEFT -> {
                path.moveTo(px(15.5f), py(19.5f))
                path.lineTo(px(15.5f), py(14f))
                path.lineTo(px(8f), py(6.5f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(7.8f), py(12f))
                path.lineTo(px(8f), py(6.5f))
                path.lineTo(px(13.5f), py(6.7f))
                canvas.drawPath(path, paint)
            }
            TurnType.SLIGHT_RIGHT -> {
                path.moveTo(px(8.5f), py(19.5f))
                path.lineTo(px(8.5f), py(14f))
                path.lineTo(px(16f), py(6.5f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(10.5f), py(6.7f))
                path.lineTo(px(16f), py(6.5f))
                path.lineTo(px(16.2f), py(12f))
                canvas.drawPath(path, paint)
            }
            TurnType.U_TURN -> {
                path.moveTo(px(16.5f), py(19f))
                path.lineTo(px(16.5f), py(10f))
                arcRect.set(px(7.5f), py(5.5f), px(16.5f), py(14.5f))
                path.arcTo(arcRect, 0f, -180f)
                path.lineTo(px(7.5f), py(17.8f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(4.3f), py(14.5f))
                path.lineTo(px(7.5f), py(17.8f))
                path.lineTo(px(10.7f), py(14.5f))
                canvas.drawPath(path, paint)
            }
            TurnType.ROUNDABOUT -> {
                canvas.drawCircle(px(11.5f), py(12f), 4.2f * s, paint)
                path.moveTo(px(11.5f), py(19.8f))
                path.lineTo(px(11.5f), py(16.2f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(14.5f), py(9f))
                path.lineTo(px(18.5f), py(5f))
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(px(14.3f), py(5f))
                path.lineTo(px(18.5f), py(5f))
                path.lineTo(px(18.5f), py(9.2f))
                canvas.drawPath(path, paint)
            }
            TurnType.ARRIVED -> {
                path.moveTo(px(5.5f), py(12.5f))
                path.lineTo(px(10f), py(17f))
                path.lineTo(px(18.5f), py(7.5f))
                canvas.drawPath(path, paint)
            }
        }
    }
}
