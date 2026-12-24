package com.example.spatialphoto

import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.data.repository.FilePhotoLibraryRepository
import com.example.spatialphoto.data.repository.PhotoColorRefinement
import com.example.spatialphoto.domain.usecase.WindowPhotoGeometry
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

class LegacyAlbumDeviceTest {
    @Test fun oldCaptureWithoutQualityFlagKeepsItsDateAndPreview() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val album = File(ctx.cacheDir,"legacy-768-fixture")
        assumeTrue("Requires an archived 768 reconstruction", album.isDirectory)
        val item = kotlinx.coroutines.runBlocking { FilePhotoLibraryRepository(album).list().single() }
        val scene = requireNotNull(item.scene)
        check(!item.builtInSample && !item.photo.highDefinition && item.ready)
        check(item.title.startsWith("2026年") && scene.resolution == 768 && scene.count == 250000)
        val color = PhotoColorRefinement.prepare(File(scene.path),item.photo)
        val preview = WindowPhotoGeometry.prepare(color,item.photo)
        check(preview.isFile && preview.name.startsWith("window-photo-v8-"))
    }
}
