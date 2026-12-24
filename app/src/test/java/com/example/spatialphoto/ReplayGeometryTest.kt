package com.example.spatialphoto.replay

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.*
import kotlin.random.Random

class ReplayGeometryTest {
    private fun yaw(degrees: Float): Turn {
        val half = Math.toRadians(degrees/2.0)
        return Turn(0f, sin(half).toFloat(), 0f, cos(half).toFloat())
    }
    private fun pose(x: Float=0f, y: Float=0f, z: Float=0f, degrees: Float=0f) =
        Pose(V3(x,y,z),yaw(degrees))
    private fun almost(a: V3, b: V3) = assertTrue("$a vs $b",(a-b).length()<.00003f)

    @Test fun reconstructAcrossStageAndAnchorChanges() {
        val rng = Random(42)
        fun v() = rng.nextFloat()*6-3
        fun at() = Pose(V3(v(),v(),v()),Turn.unit(v(),v(),v(),v()))
        repeat(1000) {
            val stageFromAnchor = at()
            val stageFromHead = stageFromAnchor*pose(v()*.05f,0f,0f,v()*50f)
            val otherFromStage = at()
            val record = ReplayRecord(UUID.randomUUID(),stageFromAnchor.inverse()*stageFromHead,1L,
                pose(.03f,.02f,-.01f,3f),1.23f)
            val otherFromAnchor = otherFromStage*stageFromAnchor
            val expected = otherFromStage*stageFromHead*record.headFromCamera
            val cloud = otherFromAnchor*record.anchorFromOptical
            val point = V3(v(),v(),abs(v())+.1f)
            almost(expected.p,cloud.p)
            almost(expected.p+expected.q.rotate(V3(point.x,-point.y,-point.z)*record.scale),
                cloud.p+cloud.q.rotate(point*record.scale))
        }
    }
    @Test fun stageOpticalIsRightUpAndForward() {
        val v=Turn.OPTICAL.rotate(V3(.1f,-.25f,1.8f))
        almost(v,V3(.1f,.25f,-1.8f))
    }
    @Test fun swanFrameWordsAndClockDomains() {
        val raw = intArrayOf(0,75709,0,119565744)
        val t = 75_709_119_565_744L
        assertEquals(t,Exposure.nanoseconds(raw,t+50_000_000L))
        assertEquals(t,Exposure.nanoseconds(intArrayOf(75709,0,119565744,0),t))
        assertEquals(t-10_000_000_000L,Exposure.nanoseconds(raw,t-10_000_000_000L,t))
        assertNull(Exposure.nanoseconds(raw,t+3_000_000_000L))
        assertNull(Exposure.nanoseconds(raw,t-10_000_000L))
        assertNull(Exposure.nanoseconds(intArrayOf(0,1,0,1_000_000_000),2_000_000_000))
        assertNull(Exposure.nanoseconds(intArrayOf(1,2),t))
        assertNull(Exposure.nanoseconds(IntArray(4),20))
    }
    @Test fun interpolateAtExposureAndRejectGaps() {
        val b=PoseBuffer()
        b.add(100,pose())
        b.add(50_000_100,pose(.12f,degrees=60f))
        val mid=b.at(25_000_100)!!
        almost(mid.p,V3(.06f,0f,0f))
        almost(mid.q.rotate(V3.FORWARD),yaw(30f).rotate(V3.FORWARD))
        assertNull(b.at(50))
        assertNull(b.at(101_000_100))
        b.add(185_000_100,pose(.15f))
        assertNull(b.at(110_000_100))
        assertNotNull(b.at(185_000_100))
        assertNull(b.latest(400_000_100L))
        b.add(195_000_100,pose(2.3f))
        assertNull(b.at(185_000_100))
        b.clear()
        assertNull(b.at(195_000_100))
    }
    @Test fun recenterRejectsPreResetExposures() {
        val b=PoseBuffer()
        b.add(10_000_000,pose(degrees=0f))
        b.add(20_000_000,pose(degrees=95f))
        assertNull(b.at(15_000_000))
        assertNotNull(b.at(20_000_000))
    }
    @Test fun negativeQuaternionCannotCauseAFullTurn() {
        val q=yaw(80f)
        val opposite=Turn(-q.x,-q.y,-q.z,-q.w)
        almost(q.rotate(V3.FORWARD),q.slerp(opposite,.5f).rotate(V3.FORWARD))
    }
    @Test fun settleOnceThenStayLockedUntilTrackingLoss() {
        val g=ReplayGate()
        fun update(t:Long,x:Float,deg:Float=0f)=g.update(Alignment.between(pose(x,degrees=deg),Pose.ID),t)
        assertFalse(update(0,.09f))
        assertFalse(update(340,.09f,23f))
        assertFalse(update(380,.1f))
        assertFalse(update(779,.1f))
        assertTrue(update(780,.1f))
        assertTrue(update(800,.19f,95f))
        assertTrue(update(850,.23f))
        assertTrue(update(1300,1.2f,180f))
        assertTrue(update(1500,3.8f,70f))
        assertTrue(update(1950,.04f))
        assertFalse(g.update(null,2000))
        assertFalse(update(2050,.23f))
        assertFalse(update(2450,.23f))
        assertFalse(update(2500,.04f))
        assertTrue(update(2900,.04f))
    }
    @Test fun swanHeadMovementDoesNotSendTheViewerBackToGuidance() {
        val g = ReplayGate()
        fun sample(ms: Long, cm: Int, degrees: Float) =
            g.update(Alignment.between(pose(cm / 100f, degrees=degrees), Pose.ID), ms)
        // Rounded Swan transition samples plus a stable interval before lock.
        assertFalse(sample(617, 5, 20f))
        assertFalse(sample(877, 4, 6f))
        assertTrue(sample(1277, 4, 6f))
        assertTrue(sample(3614, 22, 6f))
        assertTrue(sample(5135, 12, 6f))
        assertTrue(sample(10661, 23, 23f))
        assertTrue(sample(15726, 10, 9f))
        assertTrue(sample(19986, 22, 7f))
    }
    @Test fun anchorRefinementRestartsSettlingOnlyBeforeLock() {
        val g = ReplayGate()
        val near = Alignment.between(Pose.ID, pose(.01f))
        assertFalse(g.update(near, 100))
        assertFalse(g.update(near, 490, targetChanged=true))
        assertFalse(g.update(near, 889))
        assertTrue(g.update(near, 890))
        val far = Alignment.between(pose(2f, degrees=170f), pose(.4f))
        assertTrue(g.update(far, 950, targetChanged=true))
        assertTrue(g.update(near, 1050, targetChanged=true))
        assertFalse(ReplayGate().update(far, 1100))
    }
    @Test fun distanceAndTrackingInterruptTheInitialSettleTimer() {
        val g = ReplayGate()
        val near = Alignment.between(pose(.12f), Pose.ID)
        assertFalse(g.update(near, 0))
        assertFalse(g.update(Alignment.between(pose(.121f), Pose.ID), 399))
        assertFalse(g.update(near, 400))
        assertFalse(g.update(null, 799))
        assertFalse(g.update(near, 800))
        assertFalse(g.update(near, 1199))
        assertTrue(g.update(near, 1200))
    }
    @Test fun allViewingAnglesAndOffsetsKeepTheOriginalLock() {
        val g = ReplayGate()
        val home = Alignment.between(Pose.ID, Pose.ID)
        assertFalse(g.update(home, 0))
        assertTrue(g.update(home, 400))
        var time = 450L
        for (offset in listOf(.221f, .35f, .7f, 1.5f, 4f)) {
            for (degrees in -180..180) {
                val head = pose(offset, offset * .25f, -offset, degrees.toFloat())
                assertTrue(g.update(Alignment.between(head, Pose.ID), time))
                time += 50
            }
        }
        assertTrue(g.update(home, time))
    }
    @Test fun sameHeightAndWorldDirections() {
        fun instruction(head: Pose, target: Pose) = ReplayGuide().guide(Alignment.between(head,target)).text
        assertEquals("向右挪约 40 厘米",instruction(Pose.ID,pose(.4f)))
        assertEquals("向左挪约 40 厘米",instruction(pose(degrees=180f),pose(.4f)))
        assertTrue(instruction(Pose.ID,pose(z=.3f)).contains("身后"))
        assertTrue(instruction(Pose.ID,pose(y=.3f)).contains("抬高"))
        assertTrue(instruction(Pose.ID,pose(y=-.3f)).contains("降低"))
        assertEquals("向左转头约 30°",instruction(Pose.ID,pose(degrees=30f)))
        assertEquals("向右转头约 30°",instruction(Pose.ID,pose(degrees=-30f)))
        assertEquals("请原地转身",instruction(Pose.ID,pose(degrees=180f)))
        assertFalse(ReplayGate().update(Alignment.between(pose(y=1.7f),pose(y=1.3f)),0))
    }
    @Test fun stepsUseHorizontalAxesAtDifferentHeadPitches() {
        val g = ReplayGuide()
        for (deg in listOf(-90f,-70f,-32f,0f,50f,90f)) {
            val r = Math.toRadians(deg / 2.0)
            val head = Pose(V3.ZERO, yaw(90f)*Turn(sin(r).toFloat(),0f,0f,cos(r).toFloat()))
            val direction = Alignment.between(head,pose(x=-.45f))
            almost(direction.local, V3(0f,0f,-.45f))
            assertEquals("向前挪约 45 厘米",g.guide(direction).text)
            assertEquals("向右挪约 45 厘米",g.guide(Alignment.between(head,pose(z=-.45f))).text)
        }
    }
    @Test fun diagonalStepsAreStableAndUseTheActualAxisDistance() {
        val guide = ReplayGuide()
        fun step(x: Float, z: Float) = guide.guide(Alignment.between(Pose.ID,pose(x,z=z)))
        assertEquals("向右挪约 40 厘米",step(.40f,-.35f).text)
        assertEquals("向右挪约 40 厘米",step(.39f,-.40f).text)
        assertEquals("向前挪约 35 厘米",step(.1f,-.35f).text)
        assertTrue(step(.1f,.35f).hint.contains("先转身"))
        assertEquals("向左挪约 1.4 米",step(-1.4f,.1f).text)
        assertTrue(step(.05f,.01f).text.contains("已对齐"))
    }
    @Test fun missingTrackingDoesNotClaimTheWrongRoomOrInventDirections() {
        val guide = ReplayGuide()
        assertTrue(guide.searching(0,false).busy)
        assertTrue(guide.searching(4000,true).hint.contains("门框"))
        assertFalse(guide.searching(11999,true).canRetry)
        val lost = guide.searching(12000,true)
        assertTrue(lost.hint.contains("可能不在拍摄现场"))
        assertTrue(lost.canRetry)
        assertFalse(lost.aligned)
        val noHead = guide.searching(12000,false)
        assertTrue(noHead.text.contains("头显"))
        assertFalse(noHead.hint.contains("不在拍摄现场"))
        assertTrue(noHead.canRetry)
        assertFalse(guide.searching(20,true).canRetry)
    }
    @Test fun liveComparisonRetainsOnlyTheWorldFrameAtAnyDistance() {
        val g = ReplayGate()
        assertFalse(g.update(Alignment.between(Pose.ID,Pose.ID),0))
        assertTrue(g.update(Alignment.between(Pose.ID,Pose.ID),400))
        for (d in listOf(0f,.04f,.18f,.25f,.8f,3.5f,5f)) {
            val a = Alignment.between(pose(x=d,degrees=120f),Pose.ID)
            val locked = g.update(a,500)
            assertTrue(locked)
            val now = ReplayLayers.forView(locked,true,a.meters,1.6f)
            assertFalse(now.cloud)
            assertTrue(now.outline)
            assertFalse(now.floor)
            assertEquals(ReplayLayers.PHOTO,ReplayLayers.forView(locked,false,a.meters,1.6f))
        }
    }
    @Test fun beforeLockUseTheMarkerOnlyNearTheAnchorAndAboveTheFloor() {
        assertEquals(ReplayLayers.HIDDEN,ReplayLayers.forView(false,true,4f,1.6f))
        assertEquals(ReplayLayers.LOCATE,ReplayLayers.forView(false,false,.53f,1.6f))
        assertEquals(ReplayLayers.FRAME,ReplayLayers.forView(false,true,.53f,.1f))
        assertEquals(ReplayLayers.FRAME,ReplayLayers.forView(false,false,.09f,1.6f))
    }
    @Test fun rejectBadRecords() {
        assertThrows(IllegalArgumentException::class.java) { ReplayRecord(UUID.randomUUID(),pose(10f), 10L) }
        assertThrows(IllegalArgumentException::class.java) { ReplayRecord(UUID.randomUUID(),pose(), 10L,scale=Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { Turn.unit(0f,0f,0f,0f) }
        assertThrows(IllegalArgumentException::class.java) { V3(Float.NaN,0f,0f) }
    }
}
