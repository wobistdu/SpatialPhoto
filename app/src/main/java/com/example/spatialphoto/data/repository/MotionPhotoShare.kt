package com.example.spatialphoto.data.repository

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import com.example.spatialphoto.domain.model.CapturePhoto
import com.example.spatialphoto.domain.model.PhotoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.function.IntConsumer

internal object MotionPhotoRenderer {
    init { System.loadLibrary("photo_refine") }

    external fun render(
        source: String, output: String, width: Int, height: Int,
        fx: Float, fy: Float, cx: Float, cy: Float, progress: IntConsumer,
    )
}

class MotionPhotoProvider : FileProvider()

internal data class GifTarget(val component: ComponentName, val label: String, val icon: Bitmap)

/** Only the resulting GIF is shareable. Camera images and PLYs stay private. */
internal class MotionPhotoShare(private val context: Context) {
    private val directory = File(context.cacheDir, "motion")
    private val resolver get() = context.contentResolver

    private fun ByteArray.hex(bytes: Int) = take(bytes).joinToString("") { "%02x".format(it) }

    // Keep a private per-photo prefix so deleting a capture clears every cached
    // render without putting the photo path or capture date into shared names.
    private fun prefix(photo: CapturePhoto): String {
        val id = MessageDigest.getInstance("SHA-256").digest(photo.path.toByteArray()).hex(8)
        return "SpatialPhoto_${id}_"
    }

    fun forget(photo: CapturePhoto) {
        val start = prefix(photo)
        directory.listFiles().orEmpty().filter { it.name.startsWith(start) && it.extension == "gif" }
            .forEach { it.delete() }
    }

    private fun usable(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use {
            if (it.length() < 800L) return@use false
            val header = ByteArray(6)
            it.readFully(header)
            it.seek(it.length() - 1)
            header.decodeToString() == "GIF89a" && it.read() == ';'.code
        }
    }.getOrDefault(false)

    private fun checkOutput(file: File) {
        require(file.parentFile == directory && file.extension == "gif" && file.isFile) { "动图不可用，请重新生成" }
    }

    suspend fun create(item: PhotoItem, progress: (Int) -> Unit): File = renderLock.withLock {
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            check(item.ready) { "空间照片尚未准备好" }
            val camera = item.photo
            val source = PhotoColorRefinement.prepare(File(requireNotNull(item.scene).path), camera) {
                job.ensureActive()
            }
            check(directory.isDirectory || directory.mkdirs()) { "无法创建动图目录" }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("orbit1:${camera.width}:${camera.height}:${camera.fx}:${camera.fy}:${camera.cx}:${camera.cy}".toByteArray())
            source.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    job.ensureActive()
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
            val key = digest.digest().hex(12)
            val output = File(directory, "${prefix(camera)}$key.gif")
            val now = System.currentTimeMillis()
            // Keep recently shared files alive while the chosen app reads its URI.
            directory.listFiles().orEmpty().forEach { file ->
                if (file != output && (file.extension == "partial" || now - file.lastModified() > 86_400_000L)) {
                    file.delete()
                }
            }
            if (output.isFile) {
                if (usable(output)) {
                    output.setLastModified(now)
                    return@withContext output
                }
                output.delete()
            }
            requireStorageSpace(directory, 24L * 1024 * 1024)
            val partial = File.createTempFile("orbit-", ".partial", directory)
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                MotionPhotoRenderer.render(
                    source.path, partial.path, camera.width, camera.height,
                    camera.fx, camera.fy, camera.cx, camera.cy,
                ) { percent ->
                    job.ensureActive()
                    progress(percent)
                }
                job.ensureActive()
                check(usable(partial) && partial.renameTo(output)) { "动图写入失败" }
                if (!source.isFile) {
                    output.delete()
                    error("原照片已移除")
                }
                Log.i("SpatialPhoto", "MOTION_READY bytes=${output.length()} ms=${android.os.SystemClock.elapsedRealtime() - start}")
                output
            } finally {
                partial.delete()
            }
        }
    }

    // Query the MIME type only. No URI or grant leaves the app while browsing targets.
    suspend fun targets(): List<GifTarget> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val request = Intent(Intent.ACTION_SEND).setType("image/gif")
        pm.queryIntentActivities(request, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            .mapNotNull { match ->
                val info = match.activityInfo ?: return@mapNotNull null
                if (!info.exported || !info.enabled || info.packageName == context.packageName ||
                    info.permission?.let { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } == true
                ) return@mapNotNull null
                val label = runCatching { match.loadLabel(pm).toString().trim() }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: info.packageName
                val icon = runCatching { match.loadIcon(pm).toBitmap(128, 128) }
                    .getOrElse { pm.defaultActivityIcon.toBitmap(128, 128) }
                GifTarget(ComponentName(info.packageName, info.name), label, icon)
            }
            .distinctBy { it.component.packageName to it.label }
    }

    fun sendIntent(file: File, target: GifTarget): Intent =
        shareIntent(file).setComponent(target.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun shareIntent(file: File): Intent {
        checkOutput(file)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.motion", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "image/gif"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(resolver, "空间拍照", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun save(file: File): Uri = withContext(Dispatchers.IO) {
        checkOutput(file)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "SpatialPhoto_${System.currentTimeMillis()}.gif")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SpatialPhoto")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        var complete = false
        try {
            checkNotNull(resolver.openOutputStream(uri, "w")).use { stream ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        stream.write(buffer, 0, size)
                    }
                }
            }
            ensureActive()
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, publish, null, null) == 1)
            complete = true
            uri
        } finally {
            if (!complete) runCatching { resolver.delete(uri, null, null) }
        }
    }

    private companion object {
        val renderLock = Mutex()
    }
}
