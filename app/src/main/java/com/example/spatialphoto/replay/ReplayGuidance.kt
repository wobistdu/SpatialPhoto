package com.example.spatialphoto.replay

import kotlin.math.*

internal data class ReplayHud(
    val text: String = "正在准备时空回放…",
    val hint: String = "",
    val aligned: Boolean = false,
    val busy: Boolean = true,
    val canRetry: Boolean = false
)

/** Only the cloud, capture frame and floor marker belong to these modes.
 * The controls always remain on their own head-relative entity. */
internal enum class ReplayLayers(val cloud: Boolean, val outline: Boolean, val floor: Boolean) {
    HIDDEN(false, false, false),
    LOCATE(false, true, true),
    FRAME(false, true, false),
    PHOTO(true, false, false);

    companion object {
        fun forView(locked: Boolean, compare: Boolean, distance: Float, height: Float) = when {
            locked -> if (compare) FRAME else PHOTO
            distance >= 3.5f -> HIDDEN
            distance > .17f && height > .3f -> LOCATE
            else -> FRAME
        }
    }
}

/** Body motion is relative to the floor. Tilting the head must not turn a step
 * forward into a request to change the height of the headset. */
internal class ReplayGuide {
    private enum class Axis { SIDE, DEPTH, HEIGHT }
    private var previous: Axis? = null

    fun searching(waitMs: Long, hasHead: Boolean): ReplayHud {
        previous = null
        val retry = waitMs >= 12_000L
        return when {
            !hasHead && waitMs >= 1_500L -> ReplayHud("头显暂时无法定位",
                "看向光线充足的墙角或家具，慢慢转头", canRetry=retry)
            retry -> ReplayHud("还没有找到拍摄位置",
                "可能不在拍摄现场，请回原房间环顾四周", busy=false, canRetry=true)
            waitMs >= 4_000L -> ReplayHud("正在识别拍摄环境",
                "对照原图，看看周围的门框、墙角和家具")
            else -> ReplayHud("正在寻找拍摄现场", "对照原图，在拍照的房间慢慢环顾")
        }
    }

    fun guide(a: Alignment): ReplayHud {
        if (a.meters > ReplayGate.ENTER) return translate(a.local)
        previous = null
        if (a.heading <= ReplayGate.ANGLE)
            return ReplayHud("已对齐，保持片刻", "即将显示拍摄时的画面", busy=false)
        val aim = a.aim
        val yaw = Math.toDegrees(atan2(aim.x, -aim.z).toDouble()).toFloat()
        val pitch = Math.toDegrees(asin(aim.y.coerceIn(-1f,1f)).toDouble()).toFloat()
        fun degrees(angle: Float) = "${(abs(angle) / 5).roundToInt() * 5}°"
        val turn = when {
            abs(pitch) > abs(yaw) -> if (pitch>0) "抬头约 ${degrees(pitch)}" else "低头约 ${degrees(pitch)}"
            abs(yaw) > 155f -> "请原地转身"
            yaw > 0f -> "向右转头约 ${degrees(yaw)}"
            else -> "向左转头约 ${degrees(yaw)}"
        }
        return ReplayHud(turn, "站位已对齐，面向取景框", busy=false)
    }

    private fun translate(delta: V3): ReplayHud {
        val x = abs(delta.x)
        val y = abs(delta.y)
        val z = abs(delta.z)
        val largest = maxOf(x,y,z)
        // Retain the current instruction near diagonals to avoid switching every frame.
        val axis = when {
            previous == Axis.SIDE && x >= largest - .035f -> Axis.SIDE
            previous == Axis.DEPTH && z >= largest - .035f -> Axis.DEPTH
            previous == Axis.HEIGHT && y >= largest - .035f -> Axis.HEIGHT
            x == largest -> Axis.SIDE
            z == largest -> Axis.DEPTH
            else -> Axis.HEIGHT
        }
        previous = axis
        val instruction = when (axis) {
            Axis.SIDE -> if (delta.x > 0f) "向右挪" else "向左挪"
            Axis.DEPTH -> if (delta.z < 0f) "向前挪" else "拍摄位置在身后"
            Axis.HEIGHT -> if (delta.y > 0f) "抬高头显" else "降低头显"
        }
        val distance = when (axis) {
            Axis.SIDE -> x
            Axis.DEPTH -> z
            Axis.HEIGHT -> y
        }
        // Report the distance along the requested axis, never the diagonal.
        val amount = when {
            distance >= 1f -> "${(distance * 10).roundToInt()/10f} 米"
            distance >= .2f -> "${(distance * 20).roundToInt()*5} 厘米"
            else -> "${(distance * 100).roundToInt()} 厘米"
        }
        val hint = when {
            axis == Axis.HEIGHT -> "尽量保持拍照时的高度"
            axis == Axis.DEPTH && delta.z > 0f -> "请先转身，看清周围再移动"
            else -> "先看清周围，再慢慢移到拍摄位置"
        }
        return ReplayHud("${instruction}约 $amount", hint, busy=false)
    }
}
