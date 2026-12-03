package com.example.spatialphoto

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.platform.LaunchActivity
import com.example.spatialphoto.ui.capture.*
import kotlinx.coroutines.*
import org.junit.Test

class PreviewReuseDeviceTest {
    @Test fun releaseAfterRepeated3DVisits() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        context.startActivity(Intent(context, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val vm = withTimeout(45000) {
            while (CaptureDiagnostics.viewModel == null) delay(20)
            CaptureDiagnostics.viewModel!!
        }
        withTimeout(90000) {
            while (vm.state.value.photos.take(2).count { it.ready } != 2) delay(50)
        }
        val first = vm.state.value.photos.first()
        val second = vm.state.value.photos[1]
        suspend fun see(id: String) {
            withTimeout(15000) {
                while (vm.state.value.selectedId != id || vm.state.value.previewLoading ||
                    CaptureDiagnostics.attachedPath != vm.state.value.scene?.path) delay(10)
            }
            check(CaptureDiagnostics.previewLiveCount == 1)
        }
        repeat(6) { round ->
            test.runOnMainSync { vm.onEvent(CaptureEvent.Open(first.id)) }
            see(first.id)
            test.runOnMainSync { vm.onEvent(CaptureEvent.Browse(1)) }
            see(second.id)
            check(CaptureDiagnostics.residentPreviewCount == 2)
            test.runOnMainSync { vm.onEvent(CaptureEvent.Browse(-1)); vm.onEvent(CaptureEvent.Browse(1)) }
            see(second.id)
            delay(1200)
            test.runOnMainSync { vm.onEvent(CaptureEvent.Exit3D) }
            withTimeout(15000) {
                while (CaptureDiagnostics.residentPreviewCount != 0 || CaptureDiagnostics.previewLiveCount != 0 ||
                    !CaptureDiagnostics.materialVisible || CaptureDiagnostics.attachedPath != null) delay(20)
            }
            check(vm.state.value.selectedId == second.id)
            delay(if (round == 5) 8000 else 1500)
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            Log.i("PreviewBench", "exitRound=$round resident=0 pssKiB=${info.totalPss}")
        }
    }

    @Test fun revisitAdjacentPhotos() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        context.startActivity(Intent(context, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val vm = withTimeout(45000) {
            while (CaptureDiagnostics.viewModel == null) delay(20)
            CaptureDiagnostics.viewModel!!
        }
        withTimeout(90000) { while (vm.state.value.loading || vm.state.value.photos.count { it.ready } < 3) delay(50) }
        val photos = vm.state.value.photos
        val first = (0 until photos.size - 2).first { index -> (index..index+2).all { photos[it].ready } }
        suspend fun open(event: CaptureEvent, expected: Int) {
            val time = SystemClock.elapsedRealtime()
            test.runOnMainSync { vm.onEvent(event) }
            withTimeout(15000) {
                while (vm.state.value.previewLoading || CaptureDiagnostics.attachedPath != photos[expected].scene?.path) {
                    check(!vm.state.value.previewFailed) { vm.state.value.previewMessage }
                    delay(10)
                }
            }
            check(CaptureDiagnostics.fitVerified && CaptureDiagnostics.previewLiveCount == 1)
            Log.i("PreviewBench", "ready index=$expected count=${photos[expected].scene?.count} ms=${SystemClock.elapsedRealtime()-time}")
            delay(1550)
        }
        fun memory(stage: String) {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            Log.i("PreviewBench", "memory stage=$stage pssKiB=${info.totalPss}")
        }
        try {
            memory("gallery")
            open(CaptureEvent.Open(photos[first].id), first)
            repeat(4) {
                open(CaptureEvent.Browse(1), first + 1)
                open(CaptureEvent.Browse(-1), first)
            }
            memory("pair")
            open(CaptureEvent.Browse(1), first + 1)
            open(CaptureEvent.Browse(1), first + 2)
            open(CaptureEvent.Browse(-1), first + 1)
        } finally {
            test.runOnMainSync { vm.onEvent(CaptureEvent.Exit3D) }
            withTimeout(15000) { while (CaptureDiagnostics.previewLiveCount != 0 || !CaptureDiagnostics.materialVisible) delay(20) }
            delay(1500)
            memory("2D")
        }
    }
}
