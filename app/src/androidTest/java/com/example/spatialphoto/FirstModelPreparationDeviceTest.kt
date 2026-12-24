package com.example.spatialphoto

import androidx.test.platform.app.InstrumentationRegistry
import com.example.spatialphoto.data.repository.PrecompiledRuntime
import java.io.File
import org.json.JSONObject
import org.junit.Test

class FirstModelPreparationDeviceTest {
    @Test fun preparesOnlyThePackaged1024Runtime() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        PrecompiledRuntime.prepare(ctx)
        val index=ctx.assets.open("hd-index.json").bufferedReader().use { JSONObject(it.readText()) }
        for (name in index.keys()) {
            check(File(PrecompiledRuntime.directory(ctx),name).length()==index.getJSONObject(name).getLong("size"))
        }
        check(ctx.assets.list("models").orEmpty().none { it.endsWith(".onnx") || it.endsWith(".data") })
    }
}
