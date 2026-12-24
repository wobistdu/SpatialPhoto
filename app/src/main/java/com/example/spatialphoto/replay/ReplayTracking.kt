package com.example.spatialphoto.replay

import android.os.SystemClock
import android.util.Log
import com.example.spatialphoto.data.repository.CameraFrame
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.world.WorldTrackingManager
import com.pico.spatial.sense.world.WorldTrackingResult
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hmd.HMDTrackingData
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

internal const val REPLAY_TAG = "SpatialReplay"

// The sense service can reject overlapping operations (e.g. loading while removing).
// Serialize only the short SDK calls. Never block the UI thread or serialize model work.
private val worldLock = Mutex()
internal suspend fun <T> worldRequest(action: suspend () -> T): T = worldLock.withLock { action() }

internal fun V3.vector() = Vector3(x,y,z)
internal fun Turn.quaternion() = Quat(x,y,z,w)
internal fun asPose(p: Vector3, q: Quat) = Pose(V3(p.x,p.y,p.z), Turn.unit(q.x,q.y,q.z,q.w))
internal fun Transform.rigid() = asPose(position,quaternion)

/** One provider per active Stage, using only the public tracking callback. */
internal class HeadHistory : AutoCloseable {
    private val samples = PoseBuffer()
    private var provider: HMDTrackingProvider? = null
    @Volatile private var active = false
    private val listener = object : DataProvider.DataListener<HMDTrackingData> {
        override fun onProvideData(data: HMDTrackingData) {
            if (!active) return
            val t = System.nanoTime()
            try {
                val pose = data.hmdPose
                samples.add(t, asPose(pose.position, pose.rotation))
            } catch (_: IllegalArgumentException) { samples.clear() }
        }
    }
    fun start() {
        if (active) return
        val hmd = HMDTrackingProvider()
        provider = hmd
        active = true
        try {
            hmd.addListener(listener)
            val started = hmd.start()
            Log.i(REPLAY_TAG,"HMD start=$started support=${hmd.supportState}")
        } catch (e: Exception) { close(); throw e }
    }
    fun now(): Pose? = if (active) samples.latest(System.nanoTime()) else null
    fun at(exposure: Long): Pose? = if (active) samples.at(exposure) else null
    override fun close() {
        active = false
        provider?.let {
            runCatching { it.removeListener(listener) }
            runCatching { it.stop() }
        }
        provider = null
        samples.clear()
    }
}

/** Never let tracking, mapping, or storage failures interrupt a normal spatial photo. */
internal class CaptureAnchor(private val files: File) : AutoCloseable {
    private val history = HeadHistory()
    private var closed = false
    fun start() = history.start()
    private fun exposure(frame: CameraFrame) = Exposure.nanoseconds(
        frame.timestamp, System.nanoTime(), SystemClock.elapsedRealtimeNanos()
    )
    fun ready(frame: CameraFrame?): Boolean {
        val t = frame?.let { exposure(it) } ?: return false
        return !closed && history.now() != null && history.at(t) != null
    }
    suspend fun create(frame: CameraFrame): ReplayRecord? {
        val t = exposure(frame)
        val original = t?.let { history.at(it) }
        if (closed || original == null || history.now() == null) {
            Log.w(REPLAY_TAG,"NO_EXPOSURE_POSE clock=${t!=null} fresh=${history.now()!=null} ageMs=${t?.let { (System.nanoTime()-it)/1_000_000 }}")
            return null
        }
        val start = SystemClock.elapsedRealtime()
        return try {
            withTimeoutOrNull(2500L) {
                when (val r = worldRequest {
                    if (closed) return@worldRequest null
                    WorldTrackingManager.createAnchor(original.p.vector(), EulerAngles(0f,0f,0f))
                }) {
                    null -> null
                    is WorldTrackingResult.Success -> {
                        val created = r.data ?: return@withTimeoutOrNull null
                        val id = created.anchorUUID
                        try {
                            val relative = created.transform.rigid().inverse() * original
                            check(!closed && relative.p.length() < .5f)
                            // 6.2.8 exposes rectified right-eye K, not a calibrated right-eye extrinsic.
                            // Keep the offset explicit and versioned. Do not substitute a left-eye or IPD constant.
                            ReplayRecord(id,relative,t)
                        } catch (failure: Exception) {
                            retire(id)
                            throw failure
                        }
                    }
                    is WorldTrackingResult.Error -> {
                        Log.w(REPLAY_TAG,"ANCHOR_CREATE_FAILED code=${r.errorCode} ${r.errorMessage}")
                        null
                    }
                }
            }.also { Log.i(REPLAY_TAG,"ANCHOR_CREATE success=${it!=null} ms=${SystemClock.elapsedRealtime()-start}") }
        } catch (c: CancellationException) { throw c }
        catch (e: Exception) { Log.w(REPLAY_TAG,"Anchor not available",e); null }
    }
    suspend fun retire(id: java.util.UUID) = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { ReplayStore.retire(files,id) }.onFailure { Log.w(REPLAY_TAG,"Cleanup deferred",it) }
        Unit
    }
    override fun close() { closed=true; history.close() }
}

internal suspend fun cleanRetiredAnchors(files: File) {
    try {
        val retired = withContext(Dispatchers.IO) { ReplayStore.retired(files) }
        for (id in retired.take(8)) {
            currentCoroutineContext().ensureActive()
            if (withTimeoutOrNull(900L) { worldRequest { WorldTrackingManager.removeAnchor(id) } } is WorldTrackingResult.Success) {
                withContext(Dispatchers.IO) { ReplayStore.forget(files,id) }
                Log.i(REPLAY_TAG, "Retired unused anchor")
            }
            delay(40)
        }
    } catch (c: CancellationException) { throw c }
    catch (e: Exception) { Log.w(REPLAY_TAG,"Deferred anchor cleanup",e) }
}
