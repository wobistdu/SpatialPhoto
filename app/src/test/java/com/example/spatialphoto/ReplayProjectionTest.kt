package com.example.spatialphoto.replay

import com.example.spatialphoto.domain.model.CapturePhoto
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ReplayProjectionTest {
    private val source = CapturePhoto("fixture", 1408, 1056, 1221.0383f, 1221.0988f, 703.5f, 527.5f)
    private val head = Pose(V3(-.05f, .04f, .02f), Turn.unit(.2f, -.13f, .04f, .8f))
    private val camera = Pose(V3(.02f, .008f, -.015f), Turn.unit(.03f, .09f, .05f, .9f))
    private val record = ReplayRecord(UUID.randomUUID(), head, 1, camera)
    private val dp = 1100f

    private fun V3.scaled(s: V3) = V3(x*s.x, y*s.y, z*s.z)
    private fun Pose.point(p: V3) = this.p + q.rotate(p)
    private fun close(a: V3, b: V3) = assertTrue("$a vs $b", (a-b).length() < .00001f)

    @Test fun offRestoresTheOriginalCloudAndFrameExactly() {
        val original = record.copy(scale = 1.3f)
        val placement = ReplayProjection.from(original, source, dp, false)
        assertEquals(original.anchorFromOptical, placement.cloud)
        assertEquals(V3(1.3f,1.3f,1.3f), placement.cloudScale)
        val d = 1.25f
        val width = (d*source.width/source.fx)*dp/864f
        assertEquals(V3(width,width,width), placement.frameScale)
        assertEquals(head * camera * Pose(V3(.5f*d/source.fx, -.5f*d/source.fy, -d), Turn.ID), placement.frame)
    }

    @Test fun localAxisScaleThenOpticalPoseMatchesOfflineProjection() {
        val on = ReplayProjection.from(record, source, dp, true)
        val world = Pose(V3(2f, 1.2f, -4f), Turn.unit(-.1f, .5f, .03f, .75f))
        // Independent matrix from the fitted rotation vector, in right/down/forward coordinates.
        for (p in listOf(V3.ZERO, V3(1.2f,-.82f,3.1f), V3(-2.5f,1.4f,8.5f), V3(.2f,0f,1.1f))) {
            val x=p.x*.90832513f
            val y=p.y*1.1867442f
            val z=p.z
            val expected = V3(
                .99992271f*x + .00068938f*y + .01241356f*z + .02281868f,
                -.00065334f*x + .99999556f*y - .00290673f*z - .00217597f,
                -.01241551f*x + .00289839f*y + .99991872f*z - .00751242f
            )
            close((world*record.anchorFromOptical).point(expected), (world*on.cloud).point(p.scaled(on.cloudScale)))
        }
    }

    @Test fun liveOutlineMatchesAllFourCorrectedCameraRays() {
        val d = 1.25f
        val photo = source.copy(cx=672f, cy=571f, fy=1171.5f)
        val on = ReplayProjection.from(record, photo, dp, true)
        for (u in listOf(0f,1408f)) for (v in listOf(0f,1056f)) {
            val optical = V3((u-photo.cx)*d/photo.fx, (v-photo.cy)*d/photo.fy, d)
            val panel = V3((u/1408f-.5f)*864/dp, (.5f-v/1056f)*648/dp, 0f)
            close(on.cloud.point(optical.scaled(on.cloudScale)), on.frame.point(panel.scaled(on.frameScale)))
        }
    }

    @Test fun repeatedComparisonHasNoDriftOrCaptureSideEffects() {
        val saved = record.copy()
        val off = ReplayProjection.from(record, source, dp, false)
        val on = ReplayProjection.from(record, source, dp, true)
        assertNotEquals(off, on)
        repeat(100) {
            assertEquals(off, ReplayProjection.from(record, source, dp, false))
            assertEquals(on, ReplayProjection.from(record, source, dp, true))
        }
        assertEquals(saved, record)
    }
}
