// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.io.InputStream

/** Import is a bounded, validated replacement. A failed import retains existing models. */
class ModelRepository(private val context:Context) {
    companion object { private val installLock=Any() }
    private val required=setOf("encoder.onnx","decoder.onnx","joiner.onnx","tokens.txt","keywords.txt","ggml-base.bin","silero.bin")
    private val allowed=required+setOf("speaker.onnx","voiceprint.json","manifest.json")
    fun missing():Set<String> = required.filterNot { File(context.filesDir,"models/$it").isFile }.toSet()
    fun import(uri:Uri) = synchronized(installLock) {
        context.contentResolver.openInputStream(uri)!!.use(::install)
    }
    fun ensureBundled() = synchronized(installLock) {
        val current=File(context.filesDir,"models")
        val backup=File(context.filesDir,"models.previous")
        if(!current.exists() && backup.exists()) check(backup.renameTo(current)) { "旧语音模型恢复失败" }
        // Retain explicitly imported models and any existing speaker identity.
        if(current.isDirectory && current.list().orEmpty().isNotEmpty()) return@synchronized
        context.assets.open("voice/default.zip").use(::install)
    }
    private fun install(input:InputStream) {
        val archive=File(context.cacheDir,"voice-import.zip")
        val staging=File(context.filesDir,"models.incoming")
        val backup=File(context.filesDir,"models.previous")
        require(!staging.exists() || staging.deleteRecursively());staging.mkdirs()
        try {
            archive.outputStream().use { out ->
                val buffer=ByteArray(65536);var total=0L
                while(true) { val count=input.read(buffer);if(count<0) break;total+=count;require(total<=600L*1024*1024) { "模型包超过 600 MiB" };out.write(buffer,0,count) }
            }
            val seen=HashSet<String>();var extracted=0L
            ZipFile(archive).use { zip ->
                for(entry in zip.entries()) {
                    require(!entry.isDirectory && entry.name in allowed && seen.add(entry.name)) { "模型包包含未知、重复或目录条目" }
                    zip.getInputStream(entry).use { input->File(staging,entry.name).outputStream().use { out->
                        val buffer=ByteArray(65536)
                        while(true) { val count=input.read(buffer);if(count<0) break;extracted+=count;require(extracted<=600L*1024*1024);out.write(buffer,0,count) }
                    } }
                }
            }
            require(seen.containsAll(required+"manifest.json")) { "模型包缺少必要文件" }
            val manifest=JSONObject(File(staging,"manifest.json").readText())
            require(manifest.keys().asSequence().toSet()==seen-"manifest.json") { "manifest 必须精确覆盖模型包" }
            for(name in seen-"manifest.json") {
                val hash=MessageDigest.getInstance("SHA-256")
                File(staging,name).inputStream().use { input->val buffer=ByteArray(65536);while(true) { val count=input.read(buffer);if(count<0) break;hash.update(buffer,0,count) } }
                require(hash.digest().joinToString("") { "%02x".format(it) }==manifest.getString(name)) { "$name 校验失败" }
            }
            val current=File(context.filesDir,"models")
            require(!backup.exists() || backup.deleteRecursively())
            if(current.exists()) check(current.renameTo(backup))
            if(!staging.renameTo(current)) { if(backup.exists()) check(backup.renameTo(current));error("模型替换失败，旧模型已保留") }
            backup.deleteRecursively()
        } finally { staging.deleteRecursively();archive.delete() }
    }
}
