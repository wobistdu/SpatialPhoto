package com.example.spatialphoto.replay

import android.util.Log
import com.example.spatialphoto.data.repository.PhotoColorRefinement
import com.example.spatialphoto.domain.model.PhotoItem
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.core.math.Vector3
import kotlinx.coroutines.*
import java.io.File

/** Main-thread Stage ownership. Anchor is the sole parent that applies the world's transform. */
internal class ReplayScene(
    private val content: SpatialViewContent,
    private val frame: Entity,
    private val marker: Entity,
    private val controls: Entity,
    private val dpPerMeter: Float,
    private val cacheDir: File
) : AutoCloseable {
    private val hud = Entity()
    private var root: Entity? = null
    private var model: Entity? = null
    private var resource: ReplayCloud? = null
    private var guidePose: Pose? = null
    private var appliedCorrection: Boolean? = null
    private var closed = false
    private var layers = ReplayLayers.HIDDEN

    init {
        hud.components[AnchorComponent::class.java] = AnchorComponent()
        // Stay just below the old picture in both eyes. The guide never owns navigation.
        controls.place(Pose(V3(0f,-.361f,-.72f),Turn.ID),.82f)
        hud.addChild(controls)
        content.addEntity(hud)
        frame.enabled = false
        marker.enabled = false
        content.addEntity(marker)
    }

    private fun Entity.place(pose: Pose, scale: Float=1f) = place(pose, Vector3(scale))

    private fun Entity.place(pose: Pose, scale: Vector3) {
        val node = checkNotNull(components[TransformComponent::class.java])
        node.setPosition(pose.p.vector())
        node.setQuaternion(pose.q.quaternion())
        node.setScaleVector(scale)
    }

    suspend fun prepare(item: PhotoItem) {
        check(!closed && resource==null)
        val geometry = requireNotNull(item.scene)
        val file = File(geometry.path)
        check(file.name=="scene.ply" && file.parentFile == File(item.id).parentFile)
        val job = currentCoroutineContext()
        var pending: ReplayCloud? = null
        try {
            withContext(Dispatchers.IO) {
                // WindowPhotoGeometry compresses metric depth, so use the pre-window fitted cloud.
                val metric = PhotoColorRefinement.prepare(file,item.photo) { job.ensureActive() }
                job.ensureActive()
                pending = ReplayEdge.load(metric, cacheDir, item.photo) { job.ensureActive() }
            }
            job.ensureActive()
            check(!closed)
            resource = checkNotNull(pending)
            pending = null
            Log.i(REPLAY_TAG,"METRIC_RESOURCE_READY count=${geometry.count} windowMapped=false")
        } finally { pending?.close() }
    }

    private fun applyProjection(record: ReplayRecord, item: PhotoItem, corrected: Boolean) {
        if (appliedCorrection == corrected) return
        val placement = ReplayProjection.from(record, item.photo, dpPerMeter, corrected)
        checkNotNull(model).place(placement.cloud, placement.cloudScale.vector())
        frame.place(placement.frame, placement.frameScale.vector())
        appliedCorrection = corrected
        Log.i(REPLAY_TAG, "PROJECTION corrected=$corrected")
    }

    fun bind(record: ReplayRecord, item: PhotoItem, corrected: Boolean) {
        check(!closed)
        if (root != null) {
            applyProjection(record, item, corrected)
            return
        }
        val world = Entity().also { root = it }
        world.components[AnchorComponent::class.java] = AnchorComponent(
            AnchorTarget.createWorldAnchorTarget(record.anchor),
            AnchorComponent.TrackingMode.CONTINUOUS
        )
        val cloud = Entity().also { model = it }
        cloud.enabled = false
        applyProjection(record, item, corrected)
        cloud.components[GaussianSplattingComponent::class.java] = GaussianSplattingComponent().apply {
            gaussianSplattingResource = checkNotNull(resource).resource
            enablePerformanceMode = false
        }
        world.addChild(cloud)
        world.addChild(frame)
        content.addEntity(world)
        Log.i(REPLAY_TAG,"WORLD_BOUND tracking=CONTINUOUS scale=${record.scale}")
    }

    fun present(target: Pose, next: ReplayLayers) {
        if (closed) return
        if (next.floor && target!=guidePose) {
            guidePose = target
            // Stage floor is y=0. Keep the marker horizontal, facing the wearer above it.
            marker.place(Pose(V3(target.p.x,.016f,target.p.z),
                Turn.unit(1f,0f,0f,1f)),.32f*dpPerMeter/240f)
        }
        applyLayers(next)
    }
    private fun applyLayers(next: ReplayLayers) {
        if (closed || next == layers) return
        if (next.cloud != layers.cloud) {
            checkNotNull(model).enabled = next.cloud
            ReplayDiagnostics.visible = next.cloud
            Log.i(REPLAY_TAG, "REPLAY_VISIBLE value=${next.cloud}")
        }
        if (next.outline != layers.outline) frame.enabled = next.outline
        if (next.floor != layers.floor) marker.enabled = next.floor
        layers = next
        ReplayDiagnostics.layers = next
        Log.i(REPLAY_TAG, "LAYERS cloud=${next.cloud} frame=${next.outline} floor=${next.floor}")
    }
    fun hide() = applyLayers(ReplayLayers.HIDDEN)
    override fun close() {
        if (closed) return
        closed=true
        ReplayDiagnostics.visible=false
        ReplayDiagnostics.layers=ReplayLayers.HIDDEN
        // Compose owns attachments. They must be detached before their manual parents die.
        fun release(block: ()->Unit) {
            runCatching(block).onFailure { Log.w(REPLAY_TAG,"Stage release warning",it) }
        }
        release { if(hud.valid && controls.valid) hud.removeChild(controls) }
        release { root?.takeIf{ it.valid && frame.valid }?.removeChild(frame) }
        release { if(marker.valid) marker.enabled=false }
        release { root?.takeIf { it.valid }?.destroy() }
        root=null
        model=null
        release { hud.takeIf { it.valid }?.destroy() }
        release { resource?.close() }
        resource=null
        Log.i(REPLAY_TAG,"STAGE_RESOURCES_RELEASED")
    }
}

/** Read-only runtime evidence for the instrumented checks. No synthetic poses or camera bypass. */
internal object ReplayDiagnostics {
    @Volatile var layers = ReplayLayers.HIDDEN
    @Volatile var visible = false
    @Volatile var anchored = false
    @Volatile var phase = ""
    @Volatile var distanceCm = -1
    @Volatile var angle = -1
}
