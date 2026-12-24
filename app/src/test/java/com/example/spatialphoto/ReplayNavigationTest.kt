package com.example.spatialphoto

import com.example.spatialphoto.domain.model.CapturePhoto
import com.example.spatialphoto.domain.model.GeneratedScene
import com.example.spatialphoto.domain.model.PhotoItem
import com.example.spatialphoto.domain.usecase.SceneGenerator
import com.example.spatialphoto.ui.capture.CaptureEvent
import com.example.spatialphoto.ui.capture.CaptureViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayNavigationTest {
    private fun item(n:Int, saved:Boolean=true, builtin:Boolean=false) = PhotoItem(
        CapturePhoto("/captures/photo-$n/photo.png",1408,1056,1221f,1221f,703.5f,527.5f),
        GeneratedScene("/captures/photo-$n/scene.ply",330000,75000,1024),
        builtInSample=builtin,hasReplay=saved)
    private val samples=listOf(item(1),item(2,saved=false),item(3,builtin=true),item(4).copy(scene=null))
    private val generate = object: SceneGenerator {
        override suspend fun capturePhoto()=error("Replay never starts a new capture")
        override suspend fun listPhotos()=samples
        override suspend fun deletePhoto(photo:CapturePhoto)=error("Do not delete while replaying")
        override suspend fun generate(progress:(String)->Unit,onPhoto:(CapturePhoto)->Unit)=error("Unneeded")
        override suspend fun reconstruct(photo:CapturePhoto,progress:(String)->Unit)=error("Replay never reconstructs")
    }
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun restore() { Dispatchers.resetMain() }

    @Test fun oldAndBuiltInAndIncompleteItemsUseOnlyWindow()= runTest {
        val vm=CaptureViewModel(generate)
        advanceUntilIdle()
        for (photo in samples.drop(1)) {
            vm.onEvent(CaptureEvent.Open(photo.id))
            vm.onEvent(CaptureEvent.OpenReplay)
            assertFalse(vm.state.value.replayRequested)
            assertEquals(photo.ready,vm.state.value.viewing3D)
        }
    }

    @Test fun restorePreviousModeAndIgnoreStaleNavigation()=runTest {
        val vm=CaptureViewModel(generate)
        advanceUntilIdle()
        vm.onEvent(CaptureEvent.Open(samples.first().id))
        for (isSpatial in listOf(true,false)) {
            if (!isSpatial) vm.onEvent(CaptureEvent.Exit3D)
            vm.onEvent(CaptureEvent.OpenReplay)
            val session=vm.state.value.replaySession
            vm.onEvent(CaptureEvent.OpenReplay)
            vm.onEvent(CaptureEvent.ReplayAttached(session))
            vm.onEvent(CaptureEvent.Browse(1))
            vm.onEvent(CaptureEvent.Delete(samples.first().id))
            vm.onEvent(CaptureEvent.OpenCamera)
            vm.onEvent(CaptureEvent.ReplayFinished(session-1))
            val inStage = vm.state.value
            assertTrue(inStage.replayRequested && inStage.replayAttached)
            assertEquals(session,inStage.replaySession)
            assertEquals(samples.first().id,inStage.selectedId)
            assertFalse(inStage.cameraRequested)
            vm.onEvent(CaptureEvent.Back)
            assertTrue(vm.state.value.replayLeaving)
            vm.onEvent(CaptureEvent.ReplayFinished(session))
            val after=vm.state.value
            assertFalse(after.replayRequested || after.replayAttached || after.replayLeaving)
            assertEquals(isSpatial,after.viewing3D)
            assertEquals(isSpatial,after.previewLoading)
            assertEquals(samples.first().id,after.selectedId)
        }
        vm.onEvent(CaptureEvent.Back)
        assertNull(vm.state.value.selectedId)
    }
    @Test fun failedOpenRestoresWindowAndAllowsRetry()=runTest {
        val vm=CaptureViewModel(generate)
        advanceUntilIdle()
        vm.onEvent(CaptureEvent.Open(samples.first().id))
        vm.onEvent(CaptureEvent.OpenReplay)
        val n=vm.state.value.replaySession
        vm.onEvent(CaptureEvent.ReplayFinished(n,"定位不可用"))
        assertFalse(vm.state.value.replayRequested)
        assertTrue(vm.state.value.viewing3D)
        assertEquals("定位不可用",vm.state.value.replayError)
        vm.onEvent(CaptureEvent.OpenReplay)
        assertEquals(n+1,vm.state.value.replaySession)
        assertEquals("",vm.state.value.replayError)
    }
}
