package com.example.spatialphoto.domain.usecase

/** Weights are elapsed milliseconds on B3110. A job takes a snapshot so other photos
 * cannot move its indicator. Only a successfully finished job trains the next one. */
internal class ReconstructionProgressProfile {
    private val phases = listOf("准备重建" to 500) +
        listOf(800,480,460,7100,6200,5400,4000,185,115,110,400,355,380,325,2150,1800)
            .mapIndexed { index, ms -> modelPart(index + 1,16) to ms } +
        listOf(ENCODE to 6500, GUIDE to 4300, VISIBILITY to 5500, MERGE to 4000,
            SHAPE to 160, DETAIL to 2000, FIT to 7200, WRITE to 25, PREVIEW to 4200, SAVE to 100)
    private val durations = phases.map { it.second.toDouble() }.toDoubleArray()
    private val index = phases.mapIndexed { i, pair -> pair.first to i }.toMap()

    fun start(now: Long, typicalTotal: Long?): Job {
        val factor = typicalTotal?.let { (it / durations.sum()).coerceIn(.65, 1.65) } ?: 1.0
        return Job(index, DoubleArray(durations.size) { durations[it] * factor }, now)
    }
    fun learn(job: Job, now: Long) {
        job.record(now)
        for (i in durations.indices) if (job.actual[i] > 0) {
            val sample = job.actual[i].toDouble().coerceIn(durations[i] * .4, durations[i] * 2.5)
            durations[i] = .7 * durations[i] + .3 * sample
        }
    }
    class Job(private val index: Map<String,Int>, private val weights: DoubleArray, now: Long) {
        private val total = weights.sum()
        private val starts = weights.runningFold(0.0, Double::plus)
        internal val actual = LongArray(weights.size)
        private var phase = 0
        private var since = now
        private var shown = 1
        @Synchronized fun onStage(label: String, now: Long) {
            val next = index[label] ?: return
            if (next <= phase) return
            record(now)
            phase = next
            since = now
        }
        @Synchronized internal fun record(now: Long) { actual[phase] = (now - since).coerceAtLeast(0) }
        @Synchronized fun tick(now: Long): Int {
            val duration = weights[phase]
            val fraction = ((now - since) / duration).coerceIn(0.0, .99)
            val estimate = (1 + 98 * (starts[phase] + duration * fraction) / total).toInt()
            shown = estimate.coerceIn(shown, minOf(shown + 2, 99))
            return shown
        }
    }
    companion object {
        fun modelPart(part: Int, total: Int) = "正在端上重建空间照片（${part}/${total}）"
        const val ENCODE = "正在整理空间点…"
        const val GUIDE = "正在分析原图颜色…"
        const val VISIBILITY = "正在分析侧面可见区域…"
        const val MERGE = "正在合并高斯…"
        const val SHAPE = "正在整理空间形状…"
        const val DETAIL = "正在还原照片细节…"
        const val FIT = "正在拟合原图颜色…"
        const val WRITE = "正在写入空间照片…"
        const val PREVIEW = "正在准备 3D 浏览…"
        const val SAVE = "正在保存空间照片…"
        val nativePhases = listOf(GUIDE, VISIBILITY, MERGE, SHAPE, DETAIL, FIT, WRITE)
    }
}
