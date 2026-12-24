package com.example.spatialphoto.replay

import com.example.spatialphoto.domain.model.CapturePhoto

/** Entity-local transforms, always derived from the saved pose, never a previous switch state. */
internal data class ReplayProjection(
    val cloud: Pose,
    val cloudScale: V3,
    val frame: Pose,
    val frameScale: V3
) {
    companion object {
        // Empirical Swan A/B profile, not a factory calibration. The fit is in the source
        // optical basis (+x right, +y down, +z forward), before conversion to the Stage.
        private const val X = 0.90832513f
        private const val Y = 1.1867442f
        private val opticalOffset = Pose(
            V3(0.02281868f, -0.00217597f, -0.00751242f),
            Turn.unit(0.0014513095f, 0.006207393f, -0.000335688f, 0.9999796f)
        )
        private val opticalFromPanel = Pose(V3.ZERO, Turn.OPTICAL.inverse())
        private const val DISTANCE = 1.25f

        fun from(record: ReplayRecord, photo: CapturePhoto, dpPerMeter: Float, corrected: Boolean): ReplayProjection {
            val sx = if (corrected) X else 1f
            val sy = if (corrected) Y else 1f
            val cloud = if (corrected) record.anchorFromOptical * opticalOffset else record.anchorFromOptical
            val camera = if (corrected) cloud * opticalFromPanel else record.anchorFromHead * record.headFromCamera
            // The comparison panel faces the viewer. Preserve the old 864 x 648 dp frame
            // when off, and scale its offset about the principal point along with the rays.
            val center = camera * Pose(V3(
                (photo.width / 2f - photo.cx) * DISTANCE / photo.fx * sx,
                (photo.cy - photo.height / 2f) * DISTANCE / photo.fy * sy, -DISTANCE
            ), Turn.ID)
            val widthScale = (DISTANCE * photo.width / photo.fx) * dpPerMeter / 864f
            val heightScale = if (corrected) (DISTANCE * photo.height / photo.fy) * dpPerMeter / 648f else widthScale
            return ReplayProjection(
                cloud, V3(record.scale * sx, record.scale * sy, record.scale),
                center, V3(widthScale * sx, heightScale * sy, widthScale)
            )
        }
    }
}
