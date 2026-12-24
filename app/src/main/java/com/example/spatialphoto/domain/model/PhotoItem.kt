package com.example.spatialphoto.domain.model

/** Actual saved photo and reconstruction, never an inline UI fixture. */
data class PhotoItem(
    val photo: CapturePhoto,
    val scene: GeneratedScene? = null,
    val progress: String? = null,
    val error: String? = null,
    val queued: Boolean = false,
    val queuedAt: Long = 0L,
    val percent: Int? = null,
    /** Runtime-only queue for preparing an existing reconstruction for browsing. */
    val previewQueued: Boolean = false,
    val capturedAtMillis: Long? = null,
    val builtInSample: Boolean = false,
    val hasReplay: Boolean = false,
) {
    val title: String get() {
        if (builtInSample) return "内置空间照片"
        val timestamp = capturedAtMillis ?: photo.path.substringBeforeLast('/').substringAfterLast("photo-").toLongOrNull()
        return timestamp?.let { DATE.format(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())) }
            ?: "拍摄日期未知"
    }
    private companion object {
        val DATE = java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 · HH:mm", java.util.Locale.CHINA)
    }
    val id: String get() = photo.path
    val waiting: Boolean get() = queued || previewQueued
    val processing: Boolean get() = progress != null && !waiting
    val ready: Boolean get() = scene != null && progress == null && error == null && !waiting
}
