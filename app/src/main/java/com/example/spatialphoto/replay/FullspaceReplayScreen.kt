package com.example.spatialphoto.replay

import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.spatialphoto.R
import com.example.spatialphoto.platform.SpatialApplication
import com.example.spatialphoto.ui.capture.*
import com.example.spatialphoto.ui.capture.components.SavedPhoto
import com.pico.spatial.core.container.SpaceState
import com.pico.spatial.core.container.getSelfSpaceState
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.ui.design.*
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.setAccessibilityActions
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.*

/** Temporary passthrough Stage. All photo controls and data remain owned by the gallery. */
@Composable
internal fun FullspaceReplayScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as SpatialApplication
    val vm: CaptureViewModel = viewModel(viewModelStoreOwner=app,factory=app.captureViewModelFactory)
    val state by vm.state.collectAsState()
    val navigator = LocalSpatialNavigator.current
    val token = remember { state.replaySession }
    val item = remember { state.selected }
    val valid = state.replayRequested && state.replaySession == token && item?.hasReplay==true && item.ready
    val leaving = state.replayLeaving || !valid
    val dpPerMeter = LocalPhysicalLengthConverter.current.lengthToDp(1f,LengthUnit.Meters).value
    var ready by remember { mutableStateOf(false) }
    var galleryMinimized by remember { mutableStateOf(false) }
    var surfaces by remember { mutableStateOf(true) }
    var exitAttempt by remember { mutableIntStateOf(0) }
    var exitFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var hud by remember { mutableStateOf(ReplayHud()) }
    var compare by remember { mutableStateOf(false) }
    var corrected by remember(token) { mutableStateOf(true) }
    var exitMessage by remember { mutableStateOf("") }

    DisposableEffect(token) {
        ReplayDiagnostics.distanceCm=-1
        ReplayDiagnostics.angle=-1
        ReplayDiagnostics.phase="OPENING"
        vm.onEvent(CaptureEvent.ReplayAttached(token))
        onDispose {
            // The system may dismiss the Stage without our in-app back button.
            if (galleryMinimized) runCatching { navigator.restoreWindowContainer("PhotoGallery") }
            ReplayDiagnostics.phase="CLOSED"
            vm.onEvent(CaptureEvent.ReplayFinished(token,exitMessage))
            Log.i(REPLAY_TAG,"REPLAY_DISPOSED")
        }
    }
    LaunchedEffect(token,leaving) {
        if (leaving) return@LaunchedEffect
        try {
            check(withTimeoutOrNull(5000L){
                while(context.getSelfSpaceState() != SpaceState.FULL_SPACE) delay(45)
                true
            } == true)
            check(navigator.minimizeWindowContainer("PhotoGallery"))
            galleryMinimized=true
            ready=true
            cleanRetiredAnchors(app.filesDir)
        } catch (c: CancellationException) { throw c }
        catch (failure: Exception) {
            Log.w(REPLAY_TAG,"Stage initialization failed",failure)
            exitMessage="无法进入现场，请重试"
            vm.onEvent(CaptureEvent.CloseReplay)
        }
    }
    LaunchedEffect(leaving,exitAttempt) {
        if (!leaving) return@LaunchedEffect
        exitFailed=false
        try {
            withTimeout(4500) {
                if (navigator.restoreWindowContainer("PhotoGallery")) galleryMinimized=false
                surfaces=false
                awaitCameraSurfaceDetach()
                navigator.closeStage()
            }
        } catch (t: TimeoutCancellationException) { surfaces=true; exitFailed=true }
        catch (c: CancellationException) { throw c }
        catch (e: Exception) { surfaces=true; exitFailed=true; Log.w(REPLAY_TAG,"Stage close failed",e) }
    }

    if (surfaces) key(retry) {
        var scene by remember { mutableStateOf<ReplayScene?>(null) }
        DisposableEffect(Unit) { onDispose { scene?.close() } }
        // Capture the exact key at composition time. Reading a newly assigned scene
        // from an effect launched for the earlier null key can start two trackers.
        val mountedScene = if (ready && !leaving) scene else null
        LaunchedEffect(mountedScene) {
            val current = mountedScene ?: return@LaunchedEffect
            try {
                runReplay(item ?: return@LaunchedEffect, current, { compare }, { corrected }) {
                    if (!it.aligned) compare=false
                    hud=it
                }
            } catch(c:CancellationException) { throw c }
            catch(e:Exception) {
                Log.w(REPLAY_TAG,"Replay unavailable",e)
                current.hide()
                hud=ReplayHud("暂时无法还原现场，请重试或返回照片",busy=false,canRetry=true)
            }
        }
        SpatialView(
            modifier=Modifier.size(1.dp),
            initial={ content,attachments ->
                val panel=checkNotNull(attachments.entity("replay-controls"))
                val frame=checkNotNull(attachments.entity("replay-outline"))
                val marker=checkNotNull(attachments.entity("replay-marker"))
                panel.components[AccessibilityComponent::class.java]=AccessibilityComponent(
                    label="时空回放",value="现场引导和返回照片").apply { isAccessibilityElement=true }
                content.setAccessibilityActions(panel,"replay.controls") {}
                scene?.close()
                scene=ReplayScene(content,frame,marker,panel,dpPerMeter,context.cacheDir)
            },
            attachments={
                AttachmentPanel("replay-outline") {
                    Icon(painterResource(R.drawable.ic_viewfinder_frame),"原拍摄画面边框",
                        Modifier.width(864.dp).aspectRatio(4f/3f),tint=Color.Unspecified)
                }
                AttachmentPanel("replay-marker") { StandingPosition() }
                AttachmentPanel("replay-controls") {
                    val prompt=when {
                        exitFailed -> "暂时无法返回，请再试一次"
                        leaving -> "正在返回照片…"
                        else -> hud.text
                    }
                    val secondary = ButtonDefaults.buttonColors(containerColor=Color(0xFF414449), contentColor=Color.White)
                    val primary = ButtonDefaults.buttonColors(containerColor=Color(0xFFEAF1F7), contentColor=Color(0xFF151A23))
                    Column(Modifier.width(if (hud.aligned && !leaving) 412.dp else 568.dp).clip(RoundedCornerShape(38.dp))
                        .background(Color(0xDA191B20)).padding(horizontal=18.dp,vertical=16.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                            if (!hud.aligned && item!=null && !leaving) {
                                SavedPhoto(item.id,"原拍摄画面",Modifier.size(104.dp,78.dp).clip(RoundedCornerShape(12.dp)),thumbnail=true)
                            }
                            if (!hud.aligned && !leaving && hud.hint.isNotEmpty()) {
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                        if (hud.busy) CircularProgressIndicator(Modifier.size(20.dp))
                                        Text(prompt,style=PicoTheme.typography.titleSmall,color=Color.White)
                                    }
                                    Text(hud.hint,style=PicoTheme.typography.bodySmall,color=Color(0xFFD6DAE1))
                                }
                            } else if (hud.aligned && !leaving) {
                                Text(prompt, modifier=Modifier.weight(1f), style=PicoTheme.typography.bodyMedium, color=Color.White)
                                ProjectionSwitch(corrected) { corrected = it }
                            } else {
                                if (hud.busy && !leaving) CircularProgressIndicator(Modifier.size(24.dp))
                                Text(prompt,style=PicoTheme.typography.bodyMedium,color=Color.White)
                            }
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(16.dp),verticalAlignment=Alignment.CenterVertically) {
                            Button(onClick={
                                if (exitFailed) exitAttempt++ else vm.onEvent(CaptureEvent.CloseReplay)
                            },enabled=!leaving || exitFailed,colors=secondary) { Text("返回照片") }
                            if (!leaving && hud.aligned) Button(onClick={compare=!compare},colors=primary) {
                                Text(if(compare)"看当时" else "看现在")
                            }
                            if (!leaving && hud.canRetry) Button(onClick={
                                compare=false
                                hud=ReplayHud()
                                retry++
                            },colors=primary) { Text("重新定位") }
                        }
                    }
                }
            }
        )
    }
}

/** The label and indicator share one target, without moving the comparison or exit buttons. */
@Composable
private fun ProjectionSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(22.dp)).background(Color(0x20FFFFFF))
            .spatialHoverEffect()
            .toggleable(value=checked, role=Role.Switch, onValueChange=onChange)
            .padding(start=14.dp, end=6.dp).heightIn(min=44.dp),
        verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp)
    ) {
        Text("对齐校正", style=PicoTheme.typography.bodyMedium, color=Color.White)
        Switch(checked=checked, onCheckedChange=null)
    }
}

/** Small, horizontal location ring on the Stage floor. Kept out of the picture when aligned. */
@Composable
private fun StandingPosition() {
    Canvas(Modifier.size(240.dp).semantics { contentDescription="原拍摄站位" }) {
        val r=size.minDimension*.46f
        drawCircle(Color(0x88303948),radius=r)
        drawCircle(Color(0xEEFFFFFF),radius=r,style=Stroke(width=4.dp.toPx()))
        for (side in listOf(-1f,1f)) {
            val mid=center.x+side*r*.29f
            drawOval(Color.White,Offset(mid-r*.135f,center.y-r*.48f),Size(r*.27f,r*.61f))
            drawOval(Color.White,Offset(mid-r*.105f,center.y+r*.20f),Size(r*.21f,r*.25f))
        }
    }
}
