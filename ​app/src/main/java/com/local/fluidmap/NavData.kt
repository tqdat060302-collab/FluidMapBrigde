package com.local.fluidmap

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap

enum class TurnType {
    STRAIGHT, LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, U_TURN, ROUNDABOUT, ARRIVED
}

data class NavData(
    val distanceText: String,
    val instruction: String,
    val metaText: String,
    val shortEta: String,
    val turnType: TurnType,
    val iconBitmap: Bitmap? = null,
    val contentIntent: PendingIntent? = null,
    val isMock: Boolean = false
)

object NavStateBus {
    @Volatile
    var lastData: NavData? = null
        private set

    var onUpdate: ((NavData?) -> Unit)? = null

    fun post(data: NavData?) {
        lastData = data
        onUpdate?.invoke(data)
    }
}

object NavPrefs {
    private const val PREF_NAME = "pill_prefs"
    const val KEY_TOP_Y_DP = "top_y_dp"
    const val KEY_CUTOUT_GAP_DP = "cutout_gap_dp"
    const val KEY_WING_WIDTH_DP = "wing_width_dp"
    const val KEY_HEIGHT_DP = "height_dp"

    // Mặc định gọn kiểu Liquid Glass ôm sát cam đục lỗ ColorOS
    const val DEFAULT_TOP_Y_DP = 6
    const val DEFAULT_CUTOUT_GAP_DP = 32
    const val DEFAULT_WING_WIDTH_DP = 66
    const val DEFAULT_HEIGHT_DP = 28

    fun get(ctx: Context) = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
}

object NavParser {
    private val distRegex = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m)\b""", RegexOption.IGNORE_CASE)
    private val hrRegex = Regex("""(\d+)\s*(giờ|hr|h)\b""", RegexOption.IGNORE_CASE)
    private val minRegex = Regex("""(\d+)\s*(phút|min|p)\b""", RegexOption.IGNORE_CASE)
    private val clockRegex = Regex("""\b(\d{1,2}:\d{2})\b""")

    fun hasDistance(text: String): Boolean = distRegex.containsMatchIn(text)

    fun extractCompactDistance(primary: String, fallback: String): String {
        val m = distRegex.find(primary) ?: distRegex.find(fallback)
        return if (m != null) {
            "${m.groupValues[1]}${m.groupValues[2].lowercase()}"
        } else {
            primary.take(6).ifBlank { "..." }
        }
    }

    fun extractShortEta(subText: String): String {
        val hr = hrRegex.find(subText)?.groupValues?.get(1)
        val min = minRegex.find(subText)?.groupValues?.get(1)
        return when {
            hr != null && min != null -> "${hr}g${min}"
            hr != null -> "${hr}g"
            min != null -> "${min}p"
            else -> clockRegex.find(subText)?.groupValues?.get(1) ?: ""
        }
    }

    fun parseTurnType(text: String): TurnType {
        val s = text.lowercase()
        return when {
            "quay đầu" in s || "u-turn" in s || "u turn" in s -> TurnType.U_TURN
            "vòng xuyến" in s || "bùng binh" in s || "roundabout" in s -> TurnType.ROUNDABOUT
            "chếch sang trái" in s || "chếch trái" in s || "giữ bên trái" in s ||
                "slight left" in s || "keep left" in s -> TurnType.SLIGHT_LEFT
            "chếch sang phải" in s || "chếch phải" in s || "giữ bên phải" in s ||
                "slight right" in s || "keep right" in s -> TurnType.SLIGHT_RIGHT
            "rẽ trái" in s || "ngoặt trái" in s || "turn left" in s ||
                "sharp left" in s || "trái" in s -> TurnType.LEFT
            "rẽ phải" in s || "ngoặt phải" in s || "turn right" in s ||
                "sharp right" in s || "phải" in s -> TurnType.RIGHT
            "đã đến" in s || "đích" in s || "arrived" in s || "destination" in s -> TurnType.ARRIVED
            else -> TurnType.STRAIGHT
        }
    }

    fun turnSymbol(type: TurnType): String = when (type) {
        TurnType.STRAIGHT -> "↑"
        TurnType.LEFT -> "↰"
        TurnType.RIGHT -> "↱"
        TurnType.SLIGHT_LEFT -> "↖"
        TurnType.SLIGHT_RIGHT -> "↗"
        TurnType.U_TURN -> "↶"
        TurnType.ROUNDABOUT -> "↻"
        TurnType.ARRIVED -> "✓"
    }
}
