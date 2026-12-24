package com.example.spatialphoto.replay

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Each new photo owns exactly one on-device anchor. It never goes into exports. */
internal data class ReplayRecord(
    val anchor: UUID,
    val anchorFromHead: Pose,
    val exposureNs: Long,
    val headFromCamera: Pose = Pose.ID,
    val scale: Float = 1f
) {
    init {
        require(exposureNs > 0 && scale in 0.1f..10f)
        require(anchorFromHead.p.length() < 3f && headFromCamera.p.length() < .5f)
    }
    val anchorFromOptical: Pose get() = anchorFromHead * headFromCamera * Pose(V3.ZERO, Turn.OPTICAL)
}

internal object ReplayStore {
    private const val NAME = "replay.json"
    private const val PROFILE = "right-rectified-head-origin-v1"
    private fun numbers(pose: Pose) = with(pose) {
        JSONArray(listOf(p.x,p.y,p.z,q.x,q.y,q.z,q.w))
    }
    private fun parse(a: JSONArray): Pose {
        require(a.length() == 7)
        val v = FloatArray(7) { a.getDouble(it).toFloat() }
        return Pose(V3(v[0],v[1],v[2]), Turn(v[3],v[4],v[5],v[6]))
    }
    fun save(photo: File, record: ReplayRecord) {
        require(photo.name == "photo.png" && photo.isFile)
        val dir = requireNotNull(photo.parentFile)
        val partial = File(dir,"$NAME.partial")
        val document = JSONObject()
            .put("version",1).put("anchorUUID",record.anchor.toString())
            .put("eye","right").put("cameraProfile",PROFILE)
            .put("timestampNs",record.exposureNs.toString())
            .put("anchorFromHead", numbers(record.anchorFromHead))
            .put("headFromCamera", numbers(record.headFromCamera))
            .put("scale",record.scale.toDouble())
        try {
            partial.writeText(document.toString())
            check(partial.renameTo(File(dir,NAME)))
        } finally { partial.delete() }
    }

    fun read(photo: File): ReplayRecord? = runCatching {
        val meta = File(requireNotNull(photo.parentFile), NAME)
        if (meta.length() !in 1..4096L) return null
        val j = JSONObject(meta.readText())
        require(j.getInt("version")==1 && j.getString("eye")=="right" && j.getString("cameraProfile")==PROFILE)
        ReplayRecord(UUID.fromString(j.getString("anchorUUID")), parse(j.getJSONArray("anchorFromHead")),
            j.getString("timestampNs").toLong(), parse(j.getJSONArray("headFromCamera")),
            j.getDouble("scale").toFloat())
    }.getOrNull()

    // Deletion usually happens in Shared Space. Never call WorldTrackingManager from the gallery.
    private fun queue(files: File) = File(files,"retired-replay-anchors")
    fun retire(files: File, id: UUID) {
        val folder = queue(files)
        check(folder.mkdirs() || folder.isDirectory)
        File(folder,id.toString()).createNewFile()
    }
    fun retired(files: File): List<UUID> = queue(files).listFiles().orEmpty()
        .sortedBy { it.lastModified() }.mapNotNull { runCatching { UUID.fromString(it.name) }.getOrNull() }
    fun forget(files: File, id: UUID) { File(queue(files),id.toString()).delete() }
}
