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
    @Test fun confirmCancelAndUncheck()=runBlocking {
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
        suspend fun tap(label:String) {
            withTimeout(12000) {
                while(true){
                    var node=locate(label)
                    while(node!=null) {
                        if(node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK))return@withTimeout
                        node=node.parent
                    }
                    delay(150)
                }
            }
            delay(300)
        }
        if(locate("进入相册")!=null)tap("进入相册")
        val initial=vm.state.value.highDefinition
        try {
            if(initial)tap("高清重建")
            tap("高清重建")
            check(!vm.state.value.highDefinition)
            withTimeout(5000) {
                while (locate("高清重建耗时更长，每张照片重建约 2～3 分钟，期间可以继续拍照。") == null) delay(100)
            }
            tap("取消")
            check(!vm.state.value.highDefinition)
            tap("高清重建")
            tap("启用高清")
            check(vm.state.value.highDefinition)
            tap("高清重建")
            check(!vm.state.value.highDefinition && locate("启用高清重建？")==null)
        } finally {
            inst.runOnMainSync{vm.onEvent(CaptureEvent.SetHighDefinition(initial))}
        }
    }
}
