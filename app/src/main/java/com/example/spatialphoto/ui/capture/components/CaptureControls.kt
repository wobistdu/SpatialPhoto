package com.example.spatialphoto.ui.capture.components

import com.example.spatialphoto.domain.usecase.ReconstructionProgressProfile
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.example.spatialphoto.R
import com.pico.spatial.ui.design.*
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.outlined.Camera3d
import com.pico.spatial.ui.design.icons.outlined.Delete
import com.pico.spatial.ui.design.icons.outlined.Download
import com.pico.spatial.ui.design.icons.outlined.Share
import com.pico.spatial.ui.design.menu.Menu
import com.pico.spatial.ui.design.menu.MenuItem
import com.pico.spatial.ui.design.windows.AlertDialog
import com.example.spatialphoto.domain.model.PhotoItem
import com.example.spatialphoto.ui.capture.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun CaptureControls(state:CaptureUiState,onEvent:(CaptureEvent)->Unit,onHelp:()->Unit={}) {
    val exportEnabled=!state.exporting && !state.exportNeedsPermission && !state.loading && state.photos.isNotEmpty() && state.deletingIds.isEmpty()
    val captureEnabled=!state.cameraRequested && !state.cameraClosing && !state.cameraNeedsPermission && !state.savingPhoto && !state.loading && state.deletingIds.isEmpty()
    val actionColors = galleryButtonColors()
    TitleBar(modifier=Modifier.fillMaxWidth(),titleAlignment=TitleAlignment.Center,
        title={Text(stringResource(R.string.app_name))},
        leadingActions={
            Button(onClick=onHelp,colors=actionColors){Text("帮助")}
        },
        trailingActions={
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick={onEvent(CaptureEvent.ExportAll)},enabled=exportEnabled,colors=actionColors) {
                    Icon(PicoIcons.Outlined.Download,null,Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if(state.exporting)"导出中…" else "全部导出")
                }
                Button(onClick={onEvent(CaptureEvent.OpenCamera)},enabled=captureEnabled,colors=actionColors) {
                    Icon(PicoIcons.Outlined.Camera3d,null,Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("拍照")
                }
            }
        })
    if(state.exportMessage.isNotBlank())Text(state.exportMessage,modifier=Modifier.padding(horizontal=32.dp,vertical=8.dp),style=PicoTheme.typography.bodySmall,color=PicoTheme.colorScheme.labelSecondary)
    Row(Modifier.fillMaxWidth().padding(start=32.dp,end=32.dp,bottom=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Text("照片库",style=PicoTheme.typography.titleMedium,color=PicoTheme.colorScheme.labelPrimary,modifier=Modifier.weight(1f))
        val tasks=listOfNotNull(
            state.processingCount.takeIf{it>0}?.let{"$it 张处理中"},
            state.waitingCount.takeIf{it>0}?.let{"$it 张排队"},
        )
        Text(if(tasks.isNotEmpty())tasks.joinToString(" · ")+" · 可继续拍照" else "${state.photos.size} 张照片",style=PicoTheme.typography.bodySmall,color=PicoTheme.colorScheme.labelSecondary)
    }
}
@Composable internal fun SavedPhoto(path:String,description:String,modifier:Modifier=Modifier,thumbnail:Boolean=false) {
    var retry by remember(path){mutableIntStateOf(0)}
    val result by produceState<Pair<Boolean,ImageBitmap?>>(false to null,path,thumbnail,retry) {
        value=false to null
        val decoded=withContext(Dispatchers.IO) {
            runCatching{BitmapFactory.decodeFile(path,BitmapFactory.Options().apply{inSampleSize=if(thumbnail)2 else 1})?.asImageBitmap()}.getOrNull()
        }
        value=true to decoded
    }
    Box(modifier,contentAlignment=Alignment.Center) {
        val bitmap=result.second
        if(bitmap!=null)Image(bitmap,description,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else if(!result.first)CircularProgressIndicator()
        else Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("原图无法读取",style=PicoTheme.typography.bodyMedium,color=PicoTheme.colorScheme.labelSecondary)
            if(!thumbnail)Button(onClick={retry++}){Text("重新读取")}
        }
    }
}
@Composable internal fun PhotoStatus(item:PhotoItem,queuePosition:Int=0) {
    val percent = item.percent ?: 1
    val stageLabel = when (item.progress) {
        ReconstructionProgressProfile.GUIDE,
        ReconstructionProgressProfile.FIT -> "正在还原照片颜色"
        ReconstructionProgressProfile.VISIBILITY,
        ReconstructionProgressProfile.MERGE,
        ReconstructionProgressProfile.SHAPE,
        ReconstructionProgressProfile.DETAIL -> "正在还原照片细节"
        ReconstructionProgressProfile.ENCODE -> "正在整理空间细节"
        ReconstructionProgressProfile.PREVIEW -> "正在准备 3D 浏览"
        ReconstructionProgressProfile.WRITE,
        ReconstructionProgressProfile.SAVE -> "正在保存空间照片"
        else -> "正在重建"
    }
    val status=when {
        item.queued->"等待重建 · 第 ${queuePosition.coerceAtLeast(1)} 张"
        item.previewQueued->"等待准备 3D 浏览"
        item.progress?.contains("首次准备")==true->"首次准备本机模型 · 请稍候"
        item.progress?.contains("加载重建模型")==true->"正在加载模型 · 请稍候"
        item.progress!=null->"$stageLabel · 预计 $percent%"
        item.error!=null->"重建未完成 · 可重试"
        item.ready->return
        else->"原始照片"
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        if(item.processing)CircularProgressIndicator(modifier=Modifier.size(16.dp))
        Text(status,style=PicoTheme.typography.bodySmall,color=PicoTheme.colorScheme.labelSecondary)
    }
    if(item.processing && item.progress?.contains("模型")!=true)LinearProgressIndicator(progress={ percent/100f },modifier=Modifier.fillMaxWidth())
    }
}
@Composable internal fun PhotoTile(item:PhotoItem,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,queuePosition:Int=0,onDelete:()->Unit={},deleteEnabled:Boolean=true,onShare:()->Unit={}) {
    var menuOpen by remember(item.id){mutableStateOf(false)}
    var confirmDelete by remember(item.id){mutableStateOf(false)}
    if(confirmDelete)AlertDialog(
        onDismissRequest={confirmDelete=false},
        title={Text("删除这张照片？")},
        content={Text("${item.title} 的原图和应用内 3D 照片会一并删除，无法恢复。已导出的文件会保留。")},
        buttons={
            Row(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                Button(onClick={confirmDelete=false}){Text("保留照片")}
                Button(onClick={
                    android.util.Log.i("SpatialPhoto", "PHOTO_DELETE_CONFIRMED directory=${java.io.File(item.id).parentFile?.name}")
                    confirmDelete=false
                    onDelete()
                },enabled=enabled && deleteEnabled,
                    colors=ButtonDefaults.buttonColors(containerColor=PicoTheme.colorScheme.error,contentColor=PicoTheme.colorScheme.labelPrimaryLight)){Text("确认删除")}
            }
        })
    // Thumbnail and menu are siblings, never nested click targets. In particular,
    // hovering the photograph must not scale/move the ellipsis under the pointer.
    Column(modifier) {
        Box(Modifier.fillMaxWidth().aspectRatio(item.photo.width.toFloat()/item.photo.height)) {
            SavedPhoto(item.photo.path,item.title,
                Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp))
                    .clickable(enabled=enabled && !menuOpen,onClick=onClick)
                    .semantics{contentDescription="查看照片 ${item.title}"},thumbnail=true)
            Box(Modifier.align(Alignment.TopEnd).zIndex(1f).padding(8.dp)) {
                PhotoOptionsButton("照片选项 ${item.title}", enabled) { menuOpen = true }
                if(menuOpen)Menu(onDismissRequest={menuOpen=false}) {
                    if (item.ready) MenuItem(
                        title = { Text("分享动图") },
                        leadingIcon = { Icon(PicoIcons.Outlined.Share, null, Modifier.size(24.dp)) },
                        onClick = { menuOpen = false; onShare() },
                    )
                    MenuItem(title={Text(if(deleteEnabled)"删除照片" else "导出中，暂不可删除")},
                        leadingIcon={Icon(PicoIcons.Outlined.Delete,null,Modifier.size(24.dp))},
                        onClick={menuOpen=false;if(deleteEnabled)confirmDelete=true})
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(item.title,style=PicoTheme.typography.bodyMedium,color=PicoTheme.colorScheme.labelPrimary)
        if (!item.ready) {
            Spacer(Modifier.height(4.dp))
            PhotoStatus(item,queuePosition)
        }
        Spacer(Modifier.height(8.dp))
    }
}
