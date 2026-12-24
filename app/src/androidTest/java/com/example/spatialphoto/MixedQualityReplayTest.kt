package com.example.spatialphoto

import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.data.repository.*
import com.example.spatialphoto.domain.model.CapturePhoto
import com.example.spatialphoto.domain.usecase.GenerateSceneUseCase
import com.example.spatialphoto.platform.SpatialApplication
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test

class MixedQualityReplayTest {
    @Test fun legacyAndNewEntriesUse1024()=runBlocking {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SpatialApplication
        val inputs=File(app.cacheDir,"mixed-quality-fixture")
        org.junit.Assume.assumeTrue("Requires two calibrated captures staged in the test cache",inputs.isDirectory)
        val root=java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"mixed-quality-").toFile()
        try {
            for (id in 1..2) {
                val source=File(inputs,"photo-$id")
                val copy=File(root,source.name).apply { mkdir() }
                for(name in listOf("camera.json","photo.png"))File(source,name).copyTo(File(copy,name))
                File(copy,"queued").writeText(id.toString())
            }
            verifyModes(app,root)
        } finally { root.deleteRecursively() }
    }

    private suspend fun verifyModes(app:SpatialApplication,root:File) {
        val library=FilePhotoLibraryRepository(root)
        val generator=GenerateSceneUseCase(object:PhotoRepository {
            override suspend fun capture():CapturePhoto=error("Replay uses the saved photo")
        },app.sharpRepository,library)
        val queued=library.list().filter{it.queued}.sortedBy{it.queuedAt}
        check(queued.map{it.photo.highDefinition}==listOf(false,true))
        for(item in queued){
            val scene=generator.reconstruct(item.photo){}
            val dir=File(scene.path).parentFile!!
            check(scene.resolution==1024)
            check(scene.count in 101..330000)
            val header=File(scene.path).inputStream().use{it.readNBytes(800).toString(Charsets.US_ASCII).substringBefore("end_header")}
            check(header.contains(VisibilityMerge.FRAMED_MARKER))
            val prefix="window-photo-v11-adaptive-"
            check(dir.listFiles().orEmpty().any{it.name.startsWith(prefix)})
            val loaded=library.list().single{it.id==item.id}
            check(loaded.ready && loaded.title==item.title)
            val json=JSONObject(File(dir,"scene.json").readText())
            check(json.getString("backend")=="ORT_QNN8_CPU8_SHARP1024_FP16")
            android.util.Log.i("SpatialPhoto","QUALITY_REPLAY ${scene.resolution} count=${scene.count} ms=${scene.generationMs}")
        }
    }
}
