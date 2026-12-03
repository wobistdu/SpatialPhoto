package com.example.spatialphoto.data.repository

import android.content.Context
import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal object PrecompiledRuntime {
    fun directory(context: Context) = File(context.noBackupFilesDir, "hd-qnn8-v55-1")
    @Volatile private var ready = false

    @Synchronized fun prepare(context: Context) {
        if (ready) return
        val start = SystemClock.elapsedRealtime()
        val dir = directory(context)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建模型目录" }
        val inventory = context.assets.open("hd-index.json").bufferedReader().use { JSONObject(it.readText()) }
        val buffer = ByteArray(1024 * 1024)
        var copied = 0
        for (name in inventory.keys()) {
            val info = inventory.getJSONObject(name)
            val file = File(dir, name)
            val size = info.getLong("size")
            if (file.isFile && file.length() == size) continue
            val temporary = File(dir, "$name.partial")
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                context.assets.open("hd-runtime/$name", AssetManager.ACCESS_STREAMING).use { input ->
                    temporary.outputStream().use { output ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                        }
                    }
                }
                val hex = digest.digest().joinToString("") { "%02x".format(it) }
                check(temporary.length() == size && hex == info.getString("sha256")) { "模型文件校验失败：$name" }
                check(temporary.renameTo(file)) { "模型保存失败：$name" }
                copied++
            } finally { temporary.delete() }
        }
        ready = true
        Log.i("SpatialPhoto", "PRECOMPILED_READY copied=$copied elapsedMs=${SystemClock.elapsedRealtime()-start}")
    }
}
