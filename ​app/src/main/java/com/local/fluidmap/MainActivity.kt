package com.local.fluidmap

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {

    private lateinit var overlayBtn: TextView
    private lateinit var notifAccessBtn: TextView
    private lateinit var postNotifBtn: TextView
    private lateinit var batteryBtn: TextView

    private val sliderResetters = mutableListOf<() -> Unit>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#0B111C"),
                    Color.parseColor("#080B10"),
                    Color.parseColor("#0A1018")
                )
            )
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp(), 24.dp(), 20.dp(), 32.dp())
        }

        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(20.dp(), bars.top + 16.dp(), 20.dp(), bars.bottom + 24.dp())
            insets
        }

        content.addView(TextView(this).apply {
            text = "Fluid Map Bridge"
            setTextColor(Color.WHITE)
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = -0.02f
        })
        content.addView(TextView(this).apply {
            text = "Bắt thông báo Google Maps → viên nang Liquid Glass quanh cam đục lỗ."
            setTextColor(Color.parseColor("#A3B1C6"))
            textSize = 13.5f
            setPadding(0, 4.dp(), 0, 18.dp())
        })

        // --- Khối quyền ---
        val permCard = makeGlassCard()
        permCard.addView(sectionTitle("1. Cấp quyền hệ thống"))
        overlayBtn = makePermRow(permCard) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
        notifAccessBtn = makePermRow(permCard) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        postNotifBtn = makePermRow(permCard) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }
        batteryBtn = makePermRow(permCard) {
            openBatterySettings()
        }
        content.addView(permCard)

        // --- Khối chạy thử nhanh ---
        val actionCard = makeGlassCard()
        actionCard.addView(sectionTitle("2. Chạy thử ngay (chưa cần ra đường)"))
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 8.dp(), 0, 0)
        }
        val mockBtn = makeSolidBtn(
            "▶ Chạy thử mô phỏng",
            Color.parseColor("#2B34E882"),
            Color.parseColor("#7CF7AD"),
            Color.parseColor("#6634E882")
        ) {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Hãy bật quyền Vẽ đè ứng dụng trước", Toast.LENGTH_SHORT).show()
                return@makeSolidBtn
            }
            val i = Intent(this, NavPillService::class.java).apply {
                action = NavPillService.ACTION_START_MOCK
            }
            ContextCompat.startForegroundService(this, i)
            Toast.makeText(this, "Đang mô phỏng 4 bước (chạm pill để bung)", Toast.LENGTH_SHORT).show()
        }
        val stopBtn = makeSolidBtn(
            "Tắt Pill",
            Color.parseColor("#22FFFFFF"),
            Color.parseColor("#F0F4FA"),
            Color.parseColor("#38FFFFFF")
        ) {
            startService(Intent(this, NavPillService::class.java).apply {
                action = NavPillService.ACTION_STOP
            })
        }
        btnRow.addView(mockBtn, LinearLayout.LayoutParams(0, 44.dp(), 1.5f).apply { rightMargin = 10.dp() })
        btnRow.addView(stopBtn, LinearLayout.LayoutParams(0, 44.dp(), 0.8f))
        actionCard.addView(btnRow)
        content.addView(actionCard)

        // --- Khối căn chỉnh cam đục lỗ ---
        val alignCard = makeGlassCard()
        val alignHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        alignHeader.addView(sectionTitle("3. Căn chỉnh khít cam đục lỗ"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val resetBtn = TextView(this).apply {
            text = "Đặt lại gọn"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.parseColor("#6CE0FF"))
            setPadding(10.dp(), 5.dp(), 10.dp(), 5.dp())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1D47D7FF"))
                cornerRadius = 12f.dp()
                setStroke(1.dp(), Color.parseColor("#4A6CE0FF"))
            }
            setOnClickListener {
                NavPrefs.get(this@MainActivity).edit()
                    .putInt(NavPrefs.KEY_TOP_Y_DP, NavPrefs.DEFAULT_TOP_Y_DP)
                    .putInt(NavPrefs.KEY_CUTOUT_GAP_DP, NavPrefs.DEFAULT_CUTOUT_GAP_DP)
                    .putInt(NavPrefs.KEY_WING_WIDTH_DP, NavPrefs.DEFAULT_WING_WIDTH_DP)
                    .putInt(NavPrefs.KEY_HEIGHT_DP, NavPrefs.DEFAULT_HEIGHT_DP)
                    .apply()
                sliderResetters.forEach { it() }
                notifyPillRefresh()
                Toast.makeText(this@MainActivity, "Đã về mặc định gọn (6 / 32 / 66 / 28dp)", Toast.LENGTH_SHORT).show()
            }
        }
        alignHeader.addView(resetBtn)
        alignCard.addView(alignHeader)

        addSlider(alignCard, "Vị trí Y (đẩy xuống từ mép trên)", NavPrefs.KEY_TOP_Y_DP, NavPrefs.DEFAULT_TOP_Y_DP, 0, 48)
        addSlider(alignCard, "Khoảng hở giữa (tránh cam)", NavPrefs.KEY_CUTOUT_GAP_DP, NavPrefs.DEFAULT_CUTOUT_GAP_DP, 16, 72)
        addSlider(alignCard, "Độ rộng mỗi cánh pill", NavPrefs.KEY_WING_WIDTH_DP, NavPrefs.DEFAULT_WING_WIDTH_DP, 48, 110)
        addSlider(alignCard, "Chiều cao pill", NavPrefs.KEY_HEIGHT_DP, NavPrefs.DEFAULT_HEIGHT_DP, 22, 46)
        content.addView(alignCard)

        // --- Ghi chú ColorOS ---
        val noteCard = makeGlassCard()
        noteCard.addView(sectionTitle("Lưu ý cho ColorOS nội địa"))
        noteCard.addView(TextView(this).apply {
            text = "• Nếu mục Đọc thông báo bị mờ ('Cài đặt bị hạn chế'): vào Thông tin ứng dụng → dấu 3 chấm góc phải → Cho phép cài đặt bị hạn chế.\n" +
                "• Khóa app trong màn hình đa nhiệm + bật Tự khởi chạy + cho phép Hoạt động nền không giới hạn để khỏi bị tắt ngầm."
            setTextColor(Color.parseColor("#B4C0D2"))
            textSize = 12.5f
            setLineSpacing(3f.dp(), 1f)
            setPadding(0, 4.dp(), 0, 0)
        })
        content.addView(noteCard)

        scroll.addView(content)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionLabels()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionLabels()
    }

    private fun refreshPermissionLabels() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasNotifListener = isNotificationServiceEnabled()
        val hasPostNotif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val noBatteryOpt = pm.isIgnoringBatteryOptimizations(packageName)

        stylePermRow(overlayBtn, "Vẽ đè ứng dụng (Overlay)", hasOverlay)
        stylePermRow(notifAccessBtn, "Đọc thông báo Google Maps", hasNotifListener)
        stylePermRow(postNotifBtn, "Gửi thông báo dịch vụ nền", hasPostNotif)
        stylePermRow(batteryBtn, "Bỏ qua tối ưu pin", noBatteryOpt)
    }

    private fun isNotificationServiceEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(packageName)
    }

    @SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun notifyPillRefresh() {
        if (NavPillService.isRunning) {
            startService(Intent(this, NavPillService::class.java).apply {
                action = NavPillService.ACTION_REFRESH_LAYOUT
            })
        }
    }

    private fun addSlider(
        parent: LinearLayout,
        label: String,
        prefKey: String,
        defaultVal: Int,
        minVal: Int,
        maxVal: Int
    ) {
        val prefs = NavPrefs.get(this)
        val current = prefs.getInt(prefKey, defaultVal).coerceIn(minVal, maxVal)
        val labelTv = TextView(this).apply {
            text = "$label: ${current}dp"
            setTextColor(Color.parseColor("#E6ECF5"))
            textSize = 13f
            fontFeatureSettings = "tnum"
            setPadding(0, 10.dp(), 0, 2.dp())
        }
        val seek = SeekBar(this).apply {
            min = minVal
            max = maxVal
            progress = current
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, value: Int, fromUser: Boolean) {
                    val safe = value.coerceIn(minVal, maxVal)
                    labelTv.text = "$label: ${safe}dp"
                    if (!fromUser) return
                    prefs.edit().putInt(prefKey, safe).apply()
                    notifyPillRefresh()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        sliderResetters.add {
            seek.progress = defaultVal
            labelTv.text = "$label: ${defaultVal}dp"
        }
        parent.addView(labelTv)
        parent.addView(seek)
    }

    private fun makeGlassCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(16.dp(), 14.dp(), 16.dp(), 16.dp())
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.parseColor("#CC1B2433"),
                Color.parseColor("#C2121822")
            )
        ).apply {
            cornerRadius = 22f.dp()
            setStroke(1.dp(), Color.parseColor("#33FFFFFF"))
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 14.dp() }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(0, 0, 0, 6.dp())
    }

    private fun makePermRow(parent: LinearLayout, onClick: () -> Unit): TextView {
        val tv = TextView(this).apply {
            textSize = 13.5f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp(), 11.dp(), 12.dp(), 11.dp())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 6.dp() }
            setOnClickListener { onClick() }
        }
        parent.addView(tv)
        return tv
    }

    private fun stylePermRow(tv: TextView, label: String, granted: Boolean) {
        tv.text = if (granted) "✓  $label (Đã cấp)" else "○  $label — Nhấn để bật"
        tv.setTextColor(Color.parseColor(if (granted) "#6BF0A2" else "#FFE074"))
        tv.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (granted) "#2234E882" else "#26FFD60A"))
            cornerRadius = 14f.dp()
            setStroke(1.dp(), Color.parseColor(if (granted) "#5534E882" else "#4DFFD60A"))
        }
    }

    private fun makeSolidBtn(
        label: String,
        bgColor: Int,
        textColor: Int,
        strokeColor: Int,
        onClick: () -> Unit
    ) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 13.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(textColor)
        background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = 16f.dp()
            setStroke(1.dp(), strokeColor)
        }
        setOnClickListener { onClick() }
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
    private fun Float.dp(): Float = this * resources.displayMetrics.density
}
