package com.example.spatialphoto.data.repository

import android.graphics.BitmapFactory
import com.example.spatialphoto.domain.model.ReconstructionQuality.HD_MAX_GAUSSIANS
import com.example.spatialphoto.domain.model.CapturePhoto
import java.io.File
import java.util.function.IntConsumer
import com.example.spatialphoto.domain.usecase.ReconstructionProgressProfile

/** Canonical metric PLY shared by export and Shared Space window preparation. */
internal object VisibilityMerge {
    internal const val MARKER="comment SpatialPhoto_SHARP1024_visibility_merge_fit_v1"
    internal const val FRAMED_MARKER="comment SpatialPhoto_SHARP1024_visibility_merge_framed_v2"
    private const val LEGACY_COUNT=300000
    init { System.loadLibrary("photo_refine") }
    private external fun merge(raw:String, output:String, pixels:IntArray, w:Int, h:Int, calibration:FloatArray, stage:IntConsumer):Int

    fun write(raw:File,photo:CapturePhoto,file:File, progress:(String)->Unit = {}):Int {
        val bitmap=requireNotNull(BitmapFactory.decodeFile(photo.path)){"原始照片读取失败"}
        val pixels=try {
            require(bitmap.width==photo.width && bitmap.height==photo.height)
            IntArray(photo.width*photo.height).also { bitmap.getPixels(it,0,photo.width,0,0,photo.width,photo.height) }
        } finally { bitmap.recycle() }
        val partial=File(file.parentFile,file.name+".merge.partial")
        try {
            val count=merge(raw.absolutePath, partial.absolutePath,pixels,photo.width,photo.height,
                floatArrayOf(photo.fx,photo.fy,photo.cx,photo.cy)) { stage ->
                progress(ReconstructionProgressProfile.nativePhases[stage])
            }
            check(count in 101..HD_MAX_GAUSSIANS && isFinished(partial,count)){"合并点数或文件校验失败"}
            check(partial.renameTo(file)){"空间照片保存失败"}
            return count
        } finally {partial.delete()}
    }

    fun isFinished(file:File,expectedCount:Int?=null):Boolean {
        val head=file.inputStream().use { it.readNBytes(1024) }.toString(Charsets.US_ASCII)
        val end="end_header\n"
        val at=head.indexOf(end)
        if(at<0)return false
        val lines=head.substring(0,at).lineSequence().toList()
        val count=lines.singleOrNull { it.startsWith("element vertex ") }
            ?.removePrefix("element vertex ")?.toIntOrNull() ?: return false
        val validMarker=FRAMED_MARKER in lines || (MARKER in lines && count==LEGACY_COUNT)
        return validMarker && count in 101..HD_MAX_GAUSSIANS && (expectedCount==null || expectedCount==count) &&
            file.length()==at+end.length+count*56L
    }
}
