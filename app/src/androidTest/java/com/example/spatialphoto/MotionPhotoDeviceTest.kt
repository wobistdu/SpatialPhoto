package com.example.spatialphoto

import android.content.Intent
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.data.repository.FilePhotoLibraryRepository
import com.example.spatialphoto.data.repository.MotionPhotoShare
import com.example.spatialphoto.domain.model.PhotoItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

class MotionPhotoDeviceTest {
    @Test fun orbitIsAnimatedAndOnlySharesTheGif() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "motion-test").toFile()
        try {
            val dir = File(root, "photo-1800000000000").apply { mkdir() }
            for (name in listOf("camera.json", "scene.ply", "scene.json", "photo.png")) {
                context.assets.open("builtin_photos/sample-hd45-studio/$name").use { input ->
                    File(dir, name).outputStream().use { input.copyTo(it) }
                }
            }
            val service = MotionPhotoShare(context)
            val library = FilePhotoLibraryRepository(root, service::forget)
            val item = library.list().single()
            val progress = mutableListOf<Int>()
            val file = service.create(item) { progress += it }
            check(progress.first() == 5 && progress.last() == 99)
            check(progress.zipWithNext().all { (a, b) -> a <= b })
            check(ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) is AnimatedImageDrawable)
            val intent = service.shareIntent(file)
            check(intent.action == Intent.ACTION_SEND && intent.type == "image/gif")
            check(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            check(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
            val uri = requireNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            val targets = service.targets()
            check(targets.distinctBy { it.component.packageName to it.label }.size == targets.size)
            for (target in targets) {
                check(target.label.isNotBlank() && target.icon.width > 0)
                val direct = service.sendIntent(file, target)
                check(direct.component == target.component && direct.action == Intent.ACTION_SEND)
                check(direct.clipData!!.getItemAt(0).uri == uri && direct.type == "image/gif")
                check(direct.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                check(direct.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0)
            }
            check(uri.scheme == "content" && uri == intent.clipData!!.getItemAt(0).uri)
            check(context.contentResolver.getType(uri) == "image/gif")
            check(context.contentResolver.openInputStream(uri)!!.use { it.readNBytes(6).decodeToString() } == "GIF89a")
            check(runCatching { service.shareIntent(File(item.photo.path)) }.isFailure)
            check(service.create(item) { error("Expected the cached GIF") } == file)
            check(runCatching { service.create(PhotoItem(item.photo)) {} }.isFailure)
            val changed = item.copy(photo = item.photo.copy(cx = item.photo.cx + .5f))
            val cancelled = runCatching {
                service.create(changed) { if (it >= 10) throw CancellationException() }
            }
            check(cancelled.exceptionOrNull() is CancellationException)
            check(file.parentFile!!.listFiles().orEmpty().none { it.extension == "partial" })
            check(file.isFile && item.scene?.path?.let { File(it).isFile } == true)
            file.writeText("truncated")
            val repaired = service.create(item) {}
            check(repaired == file && file.length() > 800)
            library.delete(item.photo)
            check(library.list().isEmpty() && !file.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
