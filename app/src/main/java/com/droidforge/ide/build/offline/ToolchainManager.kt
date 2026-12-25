package com.droidforge.ide.build.offline

import android.content.Context
import android.net.Uri
import com.droidforge.ide.DroidForgeApp
import com.droidforge.ide.data.PreferencesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class ToolchainStatus(
    val ecjReady: Boolean,
    val apkSignerReady: Boolean,
    val androidJarFile: File?,
    val aapt2File: File?,
    val d8JarFile: File?
) {
    val isOfflineReady: Boolean
        get() = ecjReady && apkSignerReady && androidJarFile != null && aapt2File != null && d8JarFile != null
}

class ToolchainManager(
    private val context: Context,
    private val prefs: PreferencesManager
) {
    private val dir: File get() = DroidForgeApp.instance.toolchainDir
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getAndroidJarFile(): File = File(dir, "android.jar")
    fun getAapt2File(): File {
        val bundled = File(context.applicationInfo.nativeLibraryDir, "libaapt2.so")
        if (bundled.exists() && bundled.canExecute()) return bundled
        return File(dir, "aapt2")
    }
    fun getD8JarFile(): File = File(dir, "d8.jar")

    fun checkStatus(): ToolchainStatus {
        val ecjOk = runCatching {
            Class.forName("org.eclipse.jdt.core.compiler.batch.BatchCompiler")
            true
        }.getOrDefault(false)

        val signerOk = runCatching {
            Class.forName("com.android.apksig.ApkSigner")
            true
        }.getOrDefault(false)

        val androidJar = getAndroidJarFile().takeIf { it.exists() && it.length() > 100_000L }
        val aapt2 = getAapt2File().takeIf { it.exists() && it.length() > 100_000L }
        val d8 = getD8JarFile().takeIf { it.exists() && it.length() > 100_000L }

        return ToolchainStatus(
            ecjReady = ecjOk,
            apkSignerReady = signerOk,
            androidJarFile = androidJar,
            aapt2File = aapt2,
            d8JarFile = d8
        )
    }

    suspend fun downloadComponent(
        url: String,
        targetFile: File,
        makeExecutable: Boolean = false,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(url.startsWith("https://") || url.startsWith("http://")) {
                "URL không hợp lệ: $url"
            }
            targetFile.parentFile?.mkdirs()
            val tmp = File(targetFile.parentFile, "${targetFile.name}.part")
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${response.code}: ${response.message}")
                }
                val body = response.body ?: error("Phản hồi rỗng từ máy chủ")
                val total = body.contentLength()
                var downloaded = 0L
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        var lastPct = -1
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloaded += read
                            val pct = if (total > 0) ((downloaded * 100) / total).toInt() else -1
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct, downloaded, total)
                            }
                        }
                    }
                }
            }
            if (targetFile.exists()) targetFile.delete()
            tmp.renameTo(targetFile)
            if (makeExecutable) {
                targetFile.setExecutable(true, false)
            }
            targetFile
        }
    }

    suspend fun importLocalComponent(
        uri: Uri,
        targetFile: File,
        makeExecutable: Boolean = false
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            targetFile.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            } ?: error("Không thể đọc tệp đã chọn")
            if (makeExecutable) {
                targetFile.setExecutable(true, false)
            }
            targetFile
        }
    }

    fun getDefaultUrls(): Triple<String, String, String> =
        Triple(prefs.androidJarUrl, prefs.aapt2Url, prefs.d8JarUrl)
}
