package com.example.spatialphoto.data.repository

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Bundled photos use the same gallery, export and renderer paths as captured photos. */
class BuiltinPhotoLibraryRepository(context: Context, private val delegate: PhotoLibraryRepository) : PhotoLibraryRepository by delegate {
    private val assets = context.applicationContext.assets
    private val installer = BundledPhotoInstaller(File(context.filesDir, "captures"),
        File(context.filesDir, "builtin-photo-installation")) { assets.open(it) }
    private val mutex = Mutex()
    private var initialized = false
    private var packagedIds: Set<String>? = null

    override suspend fun list() = withContext(Dispatchers.IO) {
        val visibleSamples = mutex.withLock {
            if (!initialized) {
                try {
                    val catalog = readCatalog()
                    packagedIds = catalog.map { it.id }.toSet()
                    installer.install(catalog)
                    initialized = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // Storage can fill while installing samples. Keep personal captures accessible.
                    Log.w("SpatialPhoto", "Unable to install bundled photos", failure)
                }
            }
            packagedIds
        }
        delegate.list().filter { item ->
            !item.builtInSample || visibleSamples == null || File(item.photo.path).parentFile?.name in visibleSamples
        }
    }

    private fun readCatalog(): List<BundledPhotoInstaller.Sample> {
        val catalog = assets.open("builtin_photos/index.json").bufferedReader().use { JSONArray(it.readText()) }
        return (0 until catalog.length()).map { index ->
            val item = catalog.getJSONObject(index)
            val files = item.getJSONArray("files")
            val entries = (0 until files.length()).map { i ->
                val file = files.getJSONObject(i)
                BundledPhotoInstaller.Asset(file.getString("name"), file.getLong("bytes"), file.getString("sha256"))
            }
            val names = entries.map { it.name }
            require(names.containsAll(listOf("photo.png", "camera.json", "scene.json", "scene.ply")))
            require(names.count { it.startsWith("window-photo-v11-adaptive-") && it.endsWith(".ply") } == 1)
            BundledPhotoInstaller.Sample(item.getString("id"), entries)
        }
    }
}
