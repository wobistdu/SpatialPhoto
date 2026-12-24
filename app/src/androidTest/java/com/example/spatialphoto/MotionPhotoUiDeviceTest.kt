@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package com.example.spatialphoto

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.platform.LaunchActivity
import com.example.spatialphoto.ui.capture.CaptureDiagnostics
import com.example.spatialphoto.ui.capture.CaptureEvent
import kotlinx.coroutines.*
import org.junit.Test

/** Exercise the real callbacks inside our own windows, even in multi-app space. */
class MotionPhotoUiDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun find(view: View, label: String, clickable: Boolean): SemanticsNode? {
        if (!view.isShown) return null
        if (view is ViewRootForTest) {
            find(view.semanticsOwner.rootSemanticsNode, label, clickable)?.let { return it }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) find(view.getChildAt(i), label, clickable)?.let { return it }
        }
        return null
    }

    private fun find(node: SemanticsNode, label: String, clickable: Boolean): SemanticsNode? {
        val match = node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == label } == true
        if (match && (!clickable || node.config.contains(SemanticsActions.OnClick)) &&
            !node.config.contains(SemanticsProperties.Disabled)) return node
        for (child in node.children) find(child, label, clickable)?.let { return it }
        return null
    }

    private suspend fun control(label: String, click: Boolean = true) {
        val matched = withTimeoutOrNull(55000) {
            while (true) {
                val done = withContext(Dispatchers.Main) {
                    val node = WindowInspector.getGlobalWindowViews().asReversed()
                        .firstNotNullOfOrNull { find(it, label, click) } ?: return@withContext false
                    if (click) check(node.config[SemanticsActions.OnClick].action?.invoke() == true)
                    true
                }
                if (done) break
                delay(120)
            }
            true
        }
        check(matched == true) { "Missing control $label" }
        if (click) delay(580)
    }

    @Test fun motionAndReturn() = runBlocking<Unit> {
        val ctx = inst.targetContext
        ctx.startActivity(Intent(ctx, LaunchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        control("照片库", false)
        val vm = requireNotNull(CaptureDiagnostics.viewModel)
        withTimeout(45000) { while (vm.state.value.loading) delay(50) }
        // An existing album may start with personal photos. Only exercise a bundled sample.
        val photos = vm.state.value.photos
        val first = photos.firstOrNull { it.builtInSample && it.ready }
        org.junit.Assume.assumeNotNull(first)
        val sample = requireNotNull(first)
        if (photos.first() == sample) {
            control("照片选项 内置空间照片")
            control("分享动图")
            control("左右摆动的空间照片预览", false)
            control("关闭")
            check(vm.state.value.selected == null)
        }
        withContext(Dispatchers.Main) { vm.onEvent(CaptureEvent.Open(sample.id)) }
        withTimeout(55000) {
            while (vm.state.value.previewLoading || CaptureDiagnostics.attachedPath != sample.scene!!.path) delay(50)
        }
        check(vm.state.value.viewing3D)
        repeat(2) { step ->
            control("分享动图")
            control("左右摆动的空间照片预览", false)
            control("存到相册", false)
            control("分享")
            control("分享至", false)
            control("空间拍照", false)
            val targets = com.example.spatialphoto.data.repository.MotionPhotoShare(ctx).targets()
            targets.forEach { control(it.label, false) }
            if (targets.isEmpty()) control("暂无可接收动图的应用，可返回预览存到相册", false)
            control("返回预览")
            control("左右摆动的空间照片预览", false)
            control("关闭")
            control(if (step == 0) "返回 2D 照片" else "返回相册")
            check(!vm.state.value.viewing3D)
        }
        control("照片库", false)
        check(vm.state.value.selected == null)
    }
}
