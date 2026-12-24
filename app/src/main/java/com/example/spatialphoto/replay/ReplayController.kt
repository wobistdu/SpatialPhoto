package com.example.spatialphoto.replay

import android.os.SystemClock
import android.util.Log
import com.example.spatialphoto.domain.model.PhotoItem
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.world.WorldTrackingManager
import com.pico.spatial.sense.world.WorldTrackingResult
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** Resolve only this photograph's persisted UUID. Never fall back to a camera-following cloud. */
internal suspend fun runReplay(
    item: PhotoItem,
    scene: ReplayScene,
    compare: () -> Boolean,
    correctionEnabled: () -> Boolean,
    update: (ReplayHud) -> Unit
) = coroutineScope {
    val record = withContext(Dispatchers.IO) { ReplayStore.read(File(item.id)) }
        ?: error("拍摄位置记录无法读取")
    val history = HeadHistory()
    val anchor = AtomicReference<Pose?>(null)
    val gate = ReplayGate()
    val guidance = ReplayGuide()
    val id = record.anchor
    val subscription = WorldTrackingManager.subscribeAnchorUpdate { change ->
        if (change.anchor.anchorUUID == id) {
            when (change.event) {
                AnchorUpdate.Event.LOADED, AnchorUpdate.Event.UPDATED, AnchorUpdate.Event.ADDED ->
                    anchor.set(runCatching { change.anchor.transform.rigid() }.getOrNull())
                AnchorUpdate.Event.REMOVED -> anchor.set(null)
                else -> Unit
            }
        }
    }
    var finder: Job? = null
    try {
        history.start()
        finder = launch { findAnchor(id,anchor) }
        update(ReplayHud("正在载入空间照片…"))
        scene.prepare(item)
        val started = SystemClock.elapsedRealtime()
        var pendingSince = started
        var prev: Pose? = null
        var reportedMove = false
        var reportedTurn = false
        var previousPhase = ""
        fun report(phase: String, hud: ReplayHud) {
            if (phase!=previousPhase) {
                Log.i(REPLAY_TAG,"STATE $phase tMs=${SystemClock.elapsedRealtime()-started} dCm=${ReplayDiagnostics.distanceCm} angle=${ReplayDiagnostics.angle}")
                previousPhase=phase
                ReplayDiagnostics.phase=phase
            }
            update(hud)
        }
        while (isActive) {
            val now = SystemClock.elapsedRealtime()
            val located = anchor.get()
            val head = history.now()
            if (located == null || head == null) {
                if (prev != null) pendingSince=now
                prev=null
                if (gate.locked) {
                    Log.i(REPLAY_TAG, "LOCK_LOST anchor=${located != null} head=${head != null}")
                }
                gate.update(null, now)
                reportedMove = false
                reportedTurn = false
                scene.hide()
                ReplayDiagnostics.anchored=false
                ReplayDiagnostics.angle=-1
                ReplayDiagnostics.distanceCm=-1
                report("SEARCH", guidance.searching(now-pendingSince, head!=null))
            } else {
                scene.bind(record, item, correctionEnabled())
                ReplayDiagnostics.anchored=true
                val target = located * record.anchorFromHead
                val alignment = Alignment.between(head,target)
                ReplayDiagnostics.distanceCm=(alignment.meters*100).roundToInt()
                ReplayDiagnostics.angle=alignment.heading.roundToInt()
                val old = prev
                val targetChanged = !gate.locked && old != null &&
                    ((target.p-old.p).length() > .06f || Alignment.between(old,target).heading > 6f)
                prev=target
                val arrived = gate.update(alignment, now, targetChanged)
                val live = arrived && compare()
                scene.present(target, ReplayLayers.forView(arrived, live, alignment.meters, target.p.y))
                // One-shot diagnostics only. Neither threshold controls visibility.
                if (arrived && !live) {
                    if (!reportedMove && alignment.meters >= .25f) {
                        reportedMove = true
                        Log.i(REPLAY_TAG, "LOCK_HELD moveCm=${ReplayDiagnostics.distanceCm}")
                    }
                    if (!reportedTurn && alignment.heading >= 45f) {
                        reportedTurn = true
                        Log.i(REPLAY_TAG, "LOCK_HELD turnDeg=${ReplayDiagnostics.angle}")
                    }
                }
                when {
                    live -> report("NOW",ReplayHud("现在 · 现实透视",aligned=true,busy=false))
                    arrived -> report("PAST",ReplayHud(item.title,aligned=true,busy=false))
                    else -> report("GUIDE", guidance.guide(alignment))
                }
            }
            delay(50)
        }
    } finally {
        finder?.cancel()
        runCatching { subscription.cancel() }
        history.close()
        scene.hide()
        ReplayDiagnostics.anchored=false
    }
}

private suspend fun findAnchor(id: UUID, anchor: AtomicReference<Pose?>) {
    var attempts = 0
    while (currentCoroutineContext().isActive) {
        if (anchor.get()==null) {
            attempts++
            try {
                val result = withTimeoutOrNull(3800L) { worldRequest { WorldTrackingManager.loadAnchor(arrayOf(id)) } }
                when (result) {
                    is WorldTrackingResult.Success -> {
                        val loaded = result.data?.firstOrNull { it.anchorUUID==id }
                        if (loaded != null) anchor.compareAndSet(null,loaded.transform.rigid())
                        Log.i(REPLAY_TAG,"ANCHOR_RESOLVE found=${anchor.get()!=null} attempt=$attempts")
                    }
                    is WorldTrackingResult.Error -> Log.w(REPLAY_TAG,"ANCHOR_RESOLVE code=${result.errorCode} attempt=$attempts")
                    else -> Log.w(REPLAY_TAG,"ANCHOR_RESOLVE timeout")
                }
            } catch (c: CancellationException) { throw c }
            catch (f: Exception) { Log.w(REPLAY_TAG,"Location unavailable",f) }
        }
        delay(if (attempts<5) 1500L else 3800L)
    }
}
