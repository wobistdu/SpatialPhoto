package com.example.spatialphoto.data.repository

import ai.onnxruntime.*
import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.system.Os
import android.util.Log
import com.example.spatialphoto.domain.model.*
import java.io.File
import java.nio.FloatBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

class LabSharp(private val ctx:Context):SharpRepository {
    private val models=PrecompiledRuntime.directory(ctx)
    private val npuStages=setOf(0,1,2,7,8,9,13,14)
    private val env=OrtEnvironment.getEnvironment()
    private var registered=false
    override suspend fun predict(photo:CapturePhoto,progress:(String)->Unit):GaussianOutput {
        withContext(Dispatchers.IO) { PrecompiledRuntime.prepare(ctx) }
        return withContext(Dispatchers.Default){pipeline(photo,progress)}

    }
    private class Stage(val opt:OrtSession.SessionOptions,val session:OrtSession,val result:OrtSession.Result):AutoCloseable {
        val names=result.map{it.key}
        override fun close(){result.close();session.close();opt.close()}
    }
    private fun execute(index:Int,name:String,npu:Boolean,feeds:Map<String,OnnxTensor>,row:JSONObject):Stage {
        val opt=OrtSession.SessionOptions()
        var s:OrtSession?=null;var r:OrtSession.Result?=null
        try {
            opt.setIntraOpNumThreads(4);opt.setInterOpNumThreads(1);opt.setCPUArenaAllocator(false);opt.setMemoryPatternOptimization(false)
            opt.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            val source=File(models,name);val cache=File(models,"cache54-${index}.onnx")
            val cached=npu && cache.isFile
            check(!npu || cached) { "预编译模型不完整" }
            if(npu){
                val libs=models
                if(!registered){
                    Os.setenv("ADSP_LIBRARY_PATH",libs.path+";/vendor/lib/rfsa/adsp;/vendor/dsp;/system/lib/rfsa/adsp",true)
                    System.loadLibrary("cdsprpc")
                    env.registerExecutionProviderLibrary("QNNExecutionProvider",File(libs,"libonnxruntime_providers_qnn.so").path)
                    registered=true
                }
                val devices=env.epDevices.filter{it.epName=="QNNExecutionProvider"}
                check(devices.isNotEmpty())
                opt.addExecutionProvider(devices,mapOf("backend_path" to File(libs,"libQnnHtp.so").path,"htp_performance_mode" to "burst","enable_htp_fp16_precision" to "1","htp_graph_finalization_optimization_mode" to "1"))
            }
            val a=SystemClock.elapsedRealtime();s=env.createSession(if(cached)cache.path else source.path,opt)
            val b=SystemClock.elapsedRealtime();r=s.run(s.inputNames.associateWith{feeds.getValue(it)})
            row.put("loadMs",b-a).put("runMs",SystemClock.elapsedRealtime()-b).put("cached",cached)
            return Stage(opt,s,r)
        } catch(t:Throwable){r?.close();s?.close();opt.close();throw t}
    }
    private suspend fun pipeline(photo:CapturePhoto,progress:(String)->Unit):GaussianOutput {
        val job = currentCoroutineContext()
        val mode="mix:0,1,2,7,8,9,13,14"
        val manifest=JSONObject(File(models,"manifest.json").readText());val parts=manifest.getJSONArray("parts");val last=manifest.getJSONObject("lastUse")
        val bmp=checkNotNull(BitmapFactory.decodeFile(photo.path));val pixels=IntArray(bmp.width*bmp.height);bmp.getPixels(pixels,0,bmp.width,0,0,bmp.width,bmp.height)
        val rgb=SharpImageUseCase.resizeAlignCorners(pixels,bmp.width,bmp.height,1024);bmp.recycle()
        val img=OnnxTensor.createTensor(env,FloatBuffer.wrap(rgb),longArrayOf(1,3,1024,1024))
        val focal=OnnxTensor.createTensor(env,FloatBuffer.wrap(floatArrayOf(photo.fx/photo.width)),longArrayOf(1));val live=mutableMapOf("image" to img,"disparity_factor" to focal)
        val owners=mutableListOf<Stage>();val rows=JSONArray();val report=JSONObject().put("mode",mode).put("input",photo.path).put("parts",rows)
        val reportFile=File(File(photo.path).parentFile,"segments.json")
        fun save(){reportFile.writeText(report.toString())}
        try {
            for(i in 0 until parts.length()){
                job.ensureActive()
                val name=parts.getJSONObject(i).getString("file");val row=JSONObject().put("i",i);rows.put(row)
                progress(com.example.spatialphoto.domain.usecase.ReconstructionProgressProfile.modelPart(i+1,parts.length()))
                row.put("pending",true);save()
                val backend=if(i in npuStages)"qnn" else "cpu"
                val primary=JSONObject();row.put(backend,primary)
                val got=execute(i,name,backend=="qnn",live,primary)
                owners.add(got)
                job.ensureActive()
                got.result.forEach{live[it.key]=it.value as OnnxTensor}
                live.keys.filter{last.optInt(it,-1)<=i}.forEach{live.remove(it)}
                val expired=owners.filter{it.names.none(live::containsKey)};expired.forEach{it.close()};owners.removeAll(expired.toSet())
                row.put("pending",false);save()
            }
            fun take(n:String):FloatArray {val b=checkNotNull(live.getValue(n).floatBuffer);return FloatArray(b.remaining()).also{b.get(it)}}
            return GaussianOutput(take("means"),take("scales"),take("quaternions"),take("colors"),take("opacities"))
        } finally {owners.forEach{it.close()};img.close();focal.close()}
    }
}
