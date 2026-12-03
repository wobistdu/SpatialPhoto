package com.example.spatialphoto

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.platform.LaunchActivity
import com.example.spatialphoto.ui.capture.*
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

class FullBudgetPreviewDeviceTest {
    @Test fun openReconstructedPhotoAndReturn()=runBlocking {
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        val id=InstrumentationRegistry.getArguments().getString("testPhotoId")
        assumeNotNull(id)
        ctx.startActivity(Intent(ctx,LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val vm=withTimeout(45000){while(CaptureDiagnostics.viewModel==null)delay(100);CaptureDiagnostics.viewModel!!}
        val item=withTimeout(480000) {
            while(vm.state.value.photos.none{it.id==id && it.ready}){
                vm.state.value.photos.firstOrNull{it.id==id}?.error?.let{error(it)}
                delay(200)
            }
            vm.state.value.photos.single{it.id==id}
        }
        val scene=checkNotNull(item.scene)
        check(item.photo.highDefinition && scene.resolution==1024 && scene.count in 329999..330000)
        val dir=File(scene.path).parentFile!!
        val preview=dir.listFiles().orEmpty().single{it.name.startsWith("window-photo-v11-adaptive-")}
        for(file in listOf(File(scene.path),preview)){
            val header=file.inputStream().use{it.readNBytes(1024).toString(Charsets.US_ASCII).substringBefore("end_header\n")+"end_header\n"}
            check(header.lineSequence().contains("element vertex "+scene.count))
            check(file.length()==header.length+56L*scene.count)
        }
        inst.runOnMainSync{vm.onEvent(CaptureEvent.Open(item.id))}
        withTimeout(60000){while(CaptureDiagnostics.attachedPath!=scene.path || !CaptureDiagnostics.fitVerified)delay(100)}
        check(CaptureDiagnostics.previewLiveCount==1)
        android.util.Log.i("SpatialPhoto","FULL_BUDGET_PREVIEW points="+scene.count+" timeMs="+scene.generationMs+" path="+scene.path)
        delay(4000)
        inst.runOnMainSync{vm.onEvent(CaptureEvent.Exit3D)}
        withTimeout(15000){while(vm.state.value.viewing3D || CaptureDiagnostics.previewLiveCount!=0)delay(100)}
        check(vm.state.value.selectedId==item.id)
    }
}
