package com.example.spatialphoto

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.platform.LaunchActivity
import com.example.spatialphoto.ui.capture.*
import kotlinx.coroutines.*
import org.junit.Test

class QualitySelectionDeviceTest {
    @Test fun libraryHasNoQualitySelector()=runBlocking {
        val inst=InstrumentationRegistry.getInstrumentation()
        val ctx=inst.targetContext
        ctx.startActivity(Intent(ctx,LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val vm=withTimeout(30000){while(CaptureDiagnostics.viewModel==null)delay(100);CaptureDiagnostics.viewModel!!}
        val ui=inst.uiAutomation
        ui.serviceInfo=ui.serviceInfo.apply{flags=flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS}
        fun find(node:AccessibilityNodeInfo?,label:String):AccessibilityNodeInfo? {
            if(node==null)return null
            if(node.text?.toString()==label || node.contentDescription?.toString()==label)return node
            for(i in 0 until node.childCount)find(node.getChild(i),label)?.let{return it}
            return null
        }
        fun locate(label:String):AccessibilityNodeInfo? {
            val windows=ui.windowsOnAllDisplays
            for(i in 0 until windows.size())for(w in windows.valueAt(i))find(w.root,label)?.let{return it}
            return find(ui.rootInActiveWindow,label)
        }
        withTimeout(15000) { while(locate("照片库")==null)delay(100) }
        check(locate("高清重建")==null)
        check(locate("照片与内置示例")==null)
        check(vm.state.value.photos.filter{it.builtInSample}.all{it.title=="内置空间照片"})
    }
}
