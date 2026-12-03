package com.example.spatialphoto.data.repository

import com.example.spatialphoto.domain.model.CapturePhoto
import com.example.spatialphoto.domain.model.GaussianOutput

interface SharpRepository {
    suspend fun predict(photo: CapturePhoto, progress: (String) -> Unit): GaussianOutput
    suspend fun release() {}
    fun requestRelease() {}
}
