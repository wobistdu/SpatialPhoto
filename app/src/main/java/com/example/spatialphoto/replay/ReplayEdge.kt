package com.example.spatialphoto.replay

import android.os.SystemClock
import android.util.Log
import com.example.spatialphoto.domain.model.CapturePhoto
import com.example.spatialphoto.domain.model.ReconstructionQuality.HD_MAX_GAUSSIANS
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.resource.GaussianSplattingResource
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** A single Stage owns both the loaded resource and its private backing file. */
internal class ReplayCloud(
    val resource: GaussianSplattingResource,
    private val backing: File?
) : AutoCloseable {
    override fun close() {
        try {
            resource.close()
        } finally {
            backing?.delete()
        }
    }
}

internal object ReplayEdge {
    init { System.loadLibrary("photo_refine") }

    private external fun prepareFile(
        source: String, dest: String, width: Int, height: Int,
        fx: Float, fy: Float, cx: Float, cy: Float
    ): Int

    // Called on Dispatchers.IO only. Never write beside a photo, even on failure.
    fun load(source: File, cacheDir: File, photo: CapturePhoto, check: () -> Unit): ReplayCloud {
        val started = SystemClock.elapsedRealtime()
        var temporary: File? = null
        try {
            check()
            val folder = File(cacheDir, "replay-blend")
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No replay cache")
            // Recover only orphaned copies left by abrupt process death.
            val cutoff = System.currentTimeMillis() - 86_400_000L
            folder.listFiles()?.filter {
                it.isFile && it.name.startsWith("edge-") && it.extension == "ply" &&
                    it.lastModified() < cutoff
            }?.forEach { it.delete() }
            val file = File.createTempFile("edge-", ".ply", folder)
            temporary = file
            val count = prepareFile(source.absolutePath, file.absolutePath, photo.width,
                photo.height, photo.fx, photo.fy, photo.cx, photo.cy)
            check()
            if (count !in 1..HD_MAX_GAUSSIANS || file.length() != source.length())
                throw IOException("Invalid replay cache")
            val elapsed = SystemClock.elapsedRealtime() - started
            val cloud = GaussianSplattingResource(file.absolutePath, LoadType.FROM_STORAGE)
            temporary = null
            Log.i(REPLAY_TAG, "EDGE_READY changed=$count prepareMs=$elapsed")
            return ReplayCloud(cloud, file)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            check()
            Log.w(REPLAY_TAG, "EDGE_FALLBACK " + e.javaClass.simpleName)
        } finally {
            temporary?.delete()
        }
        return ReplayCloud(GaussianSplattingResource(source.absolutePath, LoadType.FROM_STORAGE), null)
    }
}
