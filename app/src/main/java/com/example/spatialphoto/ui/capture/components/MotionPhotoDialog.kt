package com.example.spatialphoto.ui.capture.components

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.spatialphoto.R
import com.example.spatialphoto.data.repository.GifTarget
import com.example.spatialphoto.data.repository.MotionPhotoShare
import com.example.spatialphoto.domain.model.PhotoItem
import com.pico.spatial.ui.design.*
import com.pico.spatial.ui.design.icons.PicoIcons
import com.pico.spatial.ui.design.icons.outlined.Share
import com.pico.spatial.ui.design.windows.AlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun MotionPhotoDialog(item: PhotoItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val service = remember(context) { MotionPhotoShare(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var progress by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var output by remember { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf<AnimatedImageDrawable?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(item.id, attempt) {
        progress = 0
        failure = null
        try {
            val file = service.create(item) { progress = it }
            preview = withContext(Dispatchers.IO) {
                try {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) as AnimatedImageDrawable
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            }
            output = file
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("SpatialPhoto", "Cannot generate motion preview", error)
            failure = error.message?.takeIf { it.startsWith("存储空间不足") }
                ?: "动图生成失败，请重试或换一张空间照片。"
        }
    }

    AlertDialog(
        onDismissRequest = { if (choosing) choosing = false else if (!saving) onDismiss() },
        title = {
            if (choosing) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(painterResource(R.mipmap.ic_spatial_launcher), "空间拍照", Modifier.size(36.dp))
                    Text("分享至")
                }
            } else Text("分享动图")
        },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val animation = preview
                when {
                    choosing -> GifTargets(service) { target ->
                        try {
                            context.startActivity(service.sendIntent(requireNotNull(output), target))
                            onDismiss()
                        } catch (error: Exception) {
                            android.util.Log.w("SpatialPhoto", "Cannot open selected GIF target", error)
                            choosing = false
                            message = "无法打开该应用，请重新选择或存到相册"
                        }
                    }
                    animation != null -> {
                        AnimatedPreview(animation)
                        val status = when {
                            message.isNotEmpty() -> message
                            saved -> "已保存到系统相册 · SpatialPhoto"
                            else -> {
                                val megabytes = (output?.length() ?: 0L) / 1_000_000.0
                                "循环 GIF · 约 3 秒 · ${"%.1f".format(java.util.Locale.ROOT, megabytes)} MB"
                            }
                        }
                        Text(status, style = PicoTheme.typography.bodySmall)
                    }
                    failure != null -> Text(failure.orEmpty())
                    else -> {
                        Text("正在生成左右摆动的动图 · $progress%")
                        LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        buttons = {
            if (choosing) {
                Button(onClick = { choosing = false }) { Text("返回预览") }
            } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val file = output
                Button(onClick = onDismiss, enabled = !saving) {
                    Text(if (file == null) "取消" else "关闭")
                }
                if (file != null) {
                    Button(enabled = !saving && !saved, onClick = {
                        saving = true
                        message = ""
                        scope.launch {
                            try {
                                service.save(file)
                                saved = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                android.util.Log.w("SpatialPhoto", "Cannot save motion GIF", error)
                                message = "保存失败，可重试或直接分享"
                            } finally {
                                saving = false
                            }
                        }
                    }) {
                        Text(when {
                            saving -> "保存中…"
                            saved -> "已保存"
                            else -> "存到相册"
                        })
                    }
                    Button(enabled = !saving, onClick = {
                        message = ""
                        choosing = true
                    }) {
                        Icon(PicoIcons.Outlined.Share, null, Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("分享")
                    }
                } else if (failure != null) {
                    Button(onClick = { attempt++ }) { Text("重试") }
                }
            }
        },
    )
}

// Stay in the gallery's spatial dialog. Android's standalone chooser creates
// a separate opaque task with no SpatialPhoto caption on Swan.
@Composable
private fun GifTargets(service: MotionPhotoShare, onChoose: (GifTarget) -> Unit) {
    var targets by remember { mutableStateOf<List<GifTarget>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(service) {
        try {
            targets = service.targets()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("SpatialPhoto", "Cannot list GIF targets", error)
            failed = true
        }
    }
    val apps = targets
    when {
        failed -> Text("无法读取分享应用，请返回预览重试或存到相册")
        apps == null -> CircularProgressIndicator()
        apps.isEmpty() -> Text("暂无可接收动图的应用，可返回预览存到相册")
        else -> Column(
            Modifier.fillMaxWidth().heightIn(max = 352.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (app in apps) {
                Button(onClick = { onChoose(app) }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Image(app.icon.asImageBitmap(), null, Modifier.size(40.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedPreview(animation: AnimatedImageDrawable) {
    var frame by remember(animation) { mutableIntStateOf(0) }
    DisposableEffect(animation) {
        val handler = Handler(Looper.getMainLooper())
        val callback = object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) { frame++ }
            override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) {
                handler.postAtTime(what, who, at)
            }
            override fun unscheduleDrawable(who: Drawable, what: Runnable) {
                handler.removeCallbacks(what, who)
            }
        }
        animation.callback = callback
        animation.start()
        onDispose {
            animation.stop()
            if (animation.callback === callback) animation.callback = null
            handler.removeCallbacksAndMessages(animation)
        }
    }
    Canvas(
        Modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(max = 280.dp)
            .aspectRatio(animation.intrinsicWidth.toFloat() / animation.intrinsicHeight)
            .clip(RoundedCornerShape(16.dp))
            .semantics { contentDescription = "左右摆动的空间照片预览" },
    ) {
        // Drawable invalidations only redraw this canvas, not the spatial window.
        @Suppress("UNUSED_EXPRESSION")
        frame
        animation.setBounds(0, 0, size.width.toInt(), size.height.toInt())
        drawIntoCanvas { animation.draw(it.nativeCanvas) }
    }
}
