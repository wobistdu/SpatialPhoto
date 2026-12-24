package com.example.spatialphoto.replay

import kotlin.math.*

/** Rigid transforms in Stage metres, never in window widths. A * B applies B first. */
internal data class V3(val x: Float, val y: Float, val z: Float) {
    init { require(x.isFinite() && y.isFinite() && z.isFinite()) }
    operator fun plus(b: V3) = V3(x+b.x, y+b.y, z+b.z)
    operator fun minus(b: V3) = V3(x-b.x, y-b.y, z-b.z)
    operator fun times(s: Float) = V3(x*s, y*s, z*s)
    fun cross(b: V3) = V3(y*b.z-z*b.y, z*b.x-x*b.z, x*b.y-y*b.x)
    fun length() = sqrt(x*x + y*y + z*z)
    companion object {
        val ZERO = V3(0f,0f,0f)
        val FORWARD = V3(0f,0f,-1f)
    }
}

internal data class Turn(val x: Float, val y: Float, val z: Float, val w: Float) {
    init { require(x*x+y*y+z*z+w*w in .98f..1.02f) }
    fun inverse() = Turn(-x,-y,-z,w)
    operator fun times(q: Turn) = unit(
        w*q.x+x*q.w+y*q.z-z*q.y, w*q.y-x*q.z+y*q.w+z*q.x,
        w*q.z+x*q.y-y*q.x+z*q.w, w*q.w-x*q.x-y*q.y-z*q.z
    )
    fun rotate(p: V3): V3 {
        val u = V3(x,y,z)
        val t = u.cross(p)*2f
        return p + t*w + u.cross(t)
    }
    fun discontinuous(b: Turn) = abs(x*b.x+y*b.y+z*b.z+w*b.w) < .965926f
    fun slerp(b: Turn, alpha: Float): Turn {
        val dot = x*b.x+y*b.y+z*b.z+w*b.w
        val d = abs(dot).coerceIn(0f,1f)
        val sign = if (dot < 0f) -1f else 1f
        val theta = acos(d)
        val left = if (d > .9995f) 1f-alpha else sin((1f-alpha)*theta)/sin(theta)
        val right = sign * if (d > .9995f) alpha else sin(alpha*theta)/sin(theta)
        return unit(x*left+b.x*right, y*left+b.y*right, z*left+b.z*right, w*left+b.w*right)
    }
    companion object {
        val ID = Turn(0f,0f,0f,1f)
        // Camera-space PLY (+x right, +y down, +z ahead) to Stage-local camera.
        val OPTICAL = Turn(1f,0f,0f,0f)
        fun unit(x: Float, y: Float, z: Float, w: Float): Turn {
            val n = sqrt(x*x+y*y+z*z+w*w)
            require(n.isFinite() && n > .0001f)
            return Turn(x/n,y/n,z/n,w/n)
        }
    }
}

internal data class Pose(val p: V3, val q: Turn) {
    operator fun times(b: Pose) = Pose(p + q.rotate(b.p), q*b.q)
    fun inverse(): Pose {
        val r = q.inverse()
        return Pose(r.rotate(p * -1f), r)
    }
    fun interpolate(b: Pose, f: Float) = Pose(p+(b.p-p)*f, q.slerp(b.q,f))
    companion object { val ID = Pose(V3.ZERO, Turn.ID) }
}

/** VST readback on Swan uses two high/low word pairs for seconds and nanoseconds.
 * Verify the clock against the capture interval. Never use the shutter tap as a pose. */
internal object Exposure {
    fun nanoseconds(raw: IntArray, now: Long, bootNow: Long = now): Long? {
        if (raw.size != 4) return null
        fun unpack(hi: Int, low: Int): Long? {
            if (raw[hi] != 0 || raw[hi+2] != 0) return null
            val seconds = raw[low].toLong()
            val nanos = raw[low+2].toLong()
            if (seconds < 0 || nanos !in 0..999_999_999L) return null
            return seconds*1_000_000_000L+nanos
        }
        val stamp = unpack(0,1) ?: unpack(1,0) ?: return null
        if (stamp <= 0L) return null
        if (now-stamp in -5_000_000L..1_800_000_000L) return stamp
        // Some runtimes publish elapsed-realtime rather than monotonic time across sleep.
        if (bootNow-stamp in -5_000_000L..1_800_000_000L) return now-(bootNow-stamp)
        return null
    }
}

/** Callback times and VST must be on the same monotonic timeline. */
internal class PoseBuffer {
    private data class Sample(val time: Long, val pose: Pose)
    private val queue = ArrayDeque<Sample>()
    @Synchronized fun add(t: Long, pose: Pose) {
        val last = queue.lastOrNull()
        if (last != null && t <= last.time) return
        if (last != null && (t-last.time > 200_000_000L ||
                (pose.p-last.pose.p).length() > .25f || (t-last.time < 35_000_000L && pose.q.discontinuous(last.pose.q)))) queue.clear()
        queue.addLast(Sample(t, pose))
        while (queue.size > 1024 || t - queue.first().time > 3_000_000_000L) queue.removeFirst()
    }
    @Synchronized fun clear() = queue.clear()
    @Synchronized fun latest(now: Long) = queue.lastOrNull()?.takeIf { now-it.time in 0..180_000_000L }?.pose
    @Synchronized fun at(t: Long): Pose? {
        val end = queue.lastOrNull() ?: return null
        if (t < queue.first().time) return null
        if (t >= end.time) return end.pose.takeIf { t-end.time <= 50_000_000L }
        var lo = 0
        var hi = queue.lastIndex
        while (lo+1 < hi) {
            val mid = (lo+hi) / 2
            if (queue[mid].time <= t) lo = mid else hi = mid
        }
        val a = queue[lo]
        val b = queue[hi]
        if (t == a.time) return a.pose
        val span = b.time-a.time
        if (span !in 1..100_000_000L) return null
        return a.pose.interpolate(b.pose, (t-a.time).toFloat()/span)
    }
}

internal data class Alignment(val local: V3, val aim: V3) {
    val meters = local.length()
    val heading = Math.toDegrees(acos((-aim.z).coerceIn(-1f,1f)).toDouble()).toFloat()
    companion object {
        fun between(head: Pose, target: Pose): Alignment {
            val delta = target.p - head.p
            val forward = head.q.rotate(V3.FORWARD)
            // Use a horizontal basis for steps, even when looking at the floor marker.
            val side = if (hypot(forward.x, forward.z) > .05f)
                V3(-forward.z, 0f, forward.x) else head.q.rotate(V3(1f,0f,0f))
            val norm = hypot(side.x,side.z).coerceAtLeast(.001f)
            val local = V3((delta.x*side.x + delta.z*side.z) / norm, delta.y,
                (delta.z*side.x - delta.x*side.z) / norm)
            return Alignment(local, (head.q.inverse()*target.q).rotate(V3.FORWARD))
        }
    }
}

/** Acquire once per uninterrupted tracking session. The world anchor owns placement
 * after acquisition, even if the viewer moves away or the SDK refines its pose. */
internal class ReplayGate {
    private var enteredAt: Long? = null
    var locked = false
        private set
    fun update(alignment: Alignment?, clockMs: Long, targetChanged: Boolean = false): Boolean {
        if (alignment == null) {
            enteredAt = null
            locked = false
            return false
        }
        if (locked) return true
        if (alignment.meters > ENTER || alignment.heading > ANGLE) {
            enteredAt = null
            return false
        }
        if (targetChanged || enteredAt == null) enteredAt = clockMs
        locked = clockMs - checkNotNull(enteredAt) >= SETTLE_MS
        return locked
    }
    companion object {
        const val ENTER = .12f
        const val ANGLE = 12f
        const val SETTLE_MS = 400L
    }
}
