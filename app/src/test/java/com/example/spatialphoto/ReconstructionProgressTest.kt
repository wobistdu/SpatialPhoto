package com.example.spatialphoto

import com.example.spatialphoto.domain.usecase.ReconstructionProgressProfile
import org.junit.Assert.*
import org.junit.Test

class ReconstructionProgressTest {
    @Test fun earlyAndLateStagesAdvanceMonotonicallyWithoutLargeJumps(){
            val profile=ReconstructionProgressProfile()
            val job=profile.start(0,null)
            var previous=1
            for(t in 250L..120_000L step 250){
                when(t){
                    1000L->job.onStage(ReconstructionProgressProfile.modelPart(4,16), t)
                    45000L->job.onStage(ReconstructionProgressProfile.ENCODE,t)
                    50000L->job.onStage(ReconstructionProgressProfile.PREVIEW,t)
                    110000L->job.onStage(ReconstructionProgressProfile.SAVE,t)
                }
                val current=job.tick(t)
                assertTrue(current in previous..minOf(99,previous+2))
                if(t==45000L)assertTrue(current<96)
                previous=current
            }
            profile.learn(job,120000)
            assertEquals(1,profile.start(130000,null).tick(130000))
    }
}
