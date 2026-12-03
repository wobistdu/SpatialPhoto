package com.example.spatialphoto

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.platform.LaunchActivity
import com.example.spatialphoto.ui.capture.CaptureDiagnostics
import com.example.spatialphoto.ui.capture.CaptureEvent
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class BundledHdPreviewDeviceTest {
    @Test fun packagedSamplesOpenAndReturn() = runBlocking {
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        context.startActivity(Intent(context, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val vm = withTimeout(45000) {
            while (CaptureDiagnostics.viewModel == null) delay(30)
            CaptureDiagnostics.viewModel!!
        }
        withTimeout(30000) { while (vm.state.value.loading) delay(50) }
        val samples = vm.state.value.photos.filter { it.builtInSample }
        check(samples.map { it.title }.toSet() == setOf("珊瑚潜航", "荒漠观星台"))
        check(samples.size == 2)
        for (sample in samples) {
            val scene = requireNotNull(sample.scene)
            check(sample.photo.highDefinition && sample.ready && scene.resolution == 1024 && scene.count in 101..330000)
            val dir = File(scene.path).parentFile!!
            val cached = dir.listFiles()!!.single { it.name.startsWith("window-photo-v11-adaptive-") }
            val stamp = cached.lastModified()
            val start = SystemClock.elapsedRealtime()
            test.runOnMainSync { vm.onEvent(CaptureEvent.Open(sample.id)) }
            withTimeout(20000) {
                while (vm.state.value.previewLoading || CaptureDiagnostics.attachedPath != scene.path) {
                    check(!vm.state.value.previewFailed) { vm.state.value.previewMessage }
                    delay(20)
                }
            }
            check(CaptureDiagnostics.fitVerified && CaptureDiagnostics.previewLiveCount == 1)
            check(cached.lastModified() == stamp && dir.listFiles()!!.count { it.name.startsWith("window-photo-v11-adaptive-") } == 1)
            android.util.Log.i("SpatialPhoto", "BUILTIN_HD_READY name=${sample.title} points=${scene.count} openMs=${SystemClock.elapsedRealtime()-start}")
            delay(1500)
            test.runOnMainSync { vm.onEvent(CaptureEvent.Exit3D) }
            withTimeout(10000) { while (vm.state.value.viewing3D || CaptureDiagnostics.residentPreviewCount != 0) delay(20) }
            check(vm.state.value.selectedId == sample.id)
            test.runOnMainSync { vm.onEvent(CaptureEvent.Back) }
        }
    }
}
