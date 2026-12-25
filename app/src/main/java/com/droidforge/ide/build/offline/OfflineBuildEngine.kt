package com.droidforge.ide.build.offline

import android.content.Context
import com.droidforge.ide.data.KeystoreManager
import com.droidforge.ide.model.BuildEvent
import com.droidforge.ide.model.BuildLogEntry
import com.droidforge.ide.model.IdeProject
import com.droidforge.ide.model.LogLevel
import dalvik.system.DexClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.eclipse.jdt.core.compiler.batch.BatchCompiler
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.PrintWriter
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class OfflineBuildEngine(
    private val context: Context,
    private val toolchainManager: ToolchainManager,
    private val keystoreManager: KeystoreManager
) {

    fun buildApk(project: IdeProject): Flow<BuildEvent> = flow {
        val startMs = System.currentTimeMillis()
        try {
            emit(BuildEvent.Progress(5, "Kiểm tra dự án & Toolchain…"))
            emit(log(LogLevel.STEP, "[1/7] Kiểm tra dự án ${project.name} (${project.packageName})"))

            if (!project.type.supportsOffline) {
                val msg = "Dự án ${project.type.displayName} yêu cầu Gradle/Kotlin Compiler đầy đủ. Hãy chuyển sang chế độ Cloud (GitHub Actions) để xuất APK."
                emit(log(LogLevel.ERROR, msg))
                emit(BuildEvent.Finished(false, errorSummary = msg, durationMs = System.currentTimeMillis() - startMs))
                return@flow
            }

            val status = toolchainManager.checkStatus()
            val missing = mutableListOf<String>()
            if (!status.ecjReady) missing.add("ECJ")
            if (!status.apkSignerReady) missing.add("APKSigner")
            if (status.androidJarFile == null) missing.add("android.jar")
            if (status.aapt2File == null) missing.add("aapt2")
            if (status.d8JarFile == null) missing.add("d8.jar")

            if (missing.isNotEmpty()) {
                val msg = "Thiếu thành phần Offline Toolchain: ${missing.joinToString(", ")}. Mở Cài đặt → Toolchain để tải về hoặc nhập tệp cục bộ."
                emit(log(LogLevel.ERROR, msg))
                emit(BuildEvent.Finished(false, errorSummary = msg, durationMs = System.currentTimeMillis() - startMs))
                return@flow
            }

            val androidJar = status.androidJarFile!!
            val aapt2 = status.aapt2File!!
            val d8Jar = status.d8JarFile!!
            if (aapt2.absolutePath.startsWith(context.filesDir.absolutePath)) {
                aapt2.setExecutable(true, false)
            }

            val appDir = File(project.rootDir, "app/src/main")
            val manifestFile = File(appDir, "AndroidManifest.xml")
            val resDir = File(appDir, "res")
            val javaDir = File(appDir, "java")
            val assetsDir = File(appDir, "assets")

            require(manifestFile.exists()) { "Không tìm thấy AndroidManifest.xml tại ${manifestFile.path}" }

            val workDir = File(project.rootDir, "build/offline_work").apply {
                deleteRecursively()
                mkdirs()
            }
            val compiledResZip = File(workDir, "compiled_res.zip")
            val genDir = File(workDir, "gen").apply { mkdirs() }
            val classesDir = File(workDir, "classes").apply { mkdirs() }
            val dexDir = File(workDir, "dex").apply { mkdirs() }
            val resourcesApk = File(workDir, "resources.apk")
            val unsignedApk = File(workDir, "unsigned.apk")

            // Step 2: aapt2 compile
            emit(BuildEvent.Progress(18, "Biên dịch tài nguyên (aapt2 compile)…"))
            emit(log(LogLevel.STEP, "[2/7] aapt2 compile res/"))
            val hasRes = resDir.exists() && resDir.listFiles()?.isNotEmpty() == true
            if (hasRes) {
                val (exitCode, output) = runProcess(
                    listOf(
                        aapt2.absolutePath, "compile",
                        "--dir", resDir.absolutePath,
                        "-o", compiledResZip.absolutePath
                    )
                )
                if (output.isNotBlank()) {
                    emit(log(if (exitCode == 0) LogLevel.INFO else LogLevel.ERROR, output))
                }
                if (exitCode != 0) {
                    emit(BuildEvent.Finished(false, errorSummary = "aapt2 compile lỗi (code $exitCode)", durationMs = System.currentTimeMillis() - startMs))
                    return@flow
                }
            } else {
                emit(log(LogLevel.WARN, "Không có tài nguyên trong res/, bỏ qua bước compile."))
            }

            // Step 3: aapt2 link
            emit(BuildEvent.Progress(35, "Liên kết tài nguyên & sinh R.java (aapt2 link)…"))
            emit(log(LogLevel.STEP, "[3/7] aapt2 link → resources.apk + R.java"))
            val linkCmd = mutableListOf(
                aapt2.absolutePath, "link",
                "-I", androidJar.absolutePath,
                "--manifest", manifestFile.absolutePath,
                "--java", genDir.absolutePath,
                "--auto-add-overlay",
                "--min-sdk-version", project.minSdk.toString(),
                "--target-sdk-version", project.targetSdk.toString(),
                "-o", resourcesApk.absolutePath
            )
            if (compiledResZip.exists()) {
                linkCmd.add(compiledResZip.absolutePath)
            }
            val (linkCode, linkOut) = runProcess(linkCmd)
            if (linkOut.isNotBlank()) {
                emit(log(if (linkCode == 0) LogLevel.INFO else LogLevel.ERROR, linkOut))
            }
            if (linkCode != 0) {
                emit(BuildEvent.Finished(false, errorSummary = "aapt2 link lỗi (code $linkCode)", durationMs = System.currentTimeMillis() - startMs))
                return@flow
            }

            // Step 4: ECJ compile Java
            emit(BuildEvent.Progress(52, "Biên dịch Java (ECJ)…"))
            emit(log(LogLevel.STEP, "[4/7] Biên dịch mã nguồn Java bằng Eclipse Compiler (ECJ)"))

            val javaSources = mutableListOf<File>()
            if (javaDir.exists()) {
                javaSources.addAll(javaDir.walkTopDown().filter { it.isFile && it.extension == "java" })
            }
            javaSources.addAll(genDir.walkTopDown().filter { it.isFile && it.extension == "java" })
            require(javaSources.isNotEmpty()) { "Không tìm thấy tệp nguồn .java nào để biên dịch" }

            val outBuf = ByteArrayOutputStream()
            val errBuf = ByteArrayOutputStream()
            val args = mutableListOf(
                "-1.8",
                "-nowarn",
                "-bootclasspath", androidJar.absolutePath,
                "-classpath", androidJar.absolutePath,
                "-d", classesDir.absolutePath,
                "-encoding", "UTF-8",
                "-proc:none"
            )
            args.addAll(javaSources.map { it.absolutePath })

            val ok = BatchCompiler.compile(
                args.toTypedArray(),
                PrintWriter(outBuf, true),
                PrintWriter(errBuf, true),
                null
            )
            val errText = errBuf.toString("UTF-8")
            val outText = outBuf.toString("UTF-8")
            if (outText.isNotBlank()) emit(log(LogLevel.INFO, outText.trim()))
            if (errText.isNotBlank()) {
                parseEcjDiagnostics(errText).forEach { emit(BuildEvent.Log(it)) }
            }
            if (!ok) {
                emit(BuildEvent.Finished(false, errorSummary = "Biên dịch Java (ECJ) có lỗi cú pháp.", durationMs = System.currentTimeMillis() - startMs))
                return@flow
            }
            emit(log(LogLevel.INFO, "Đã biên dịch ${javaSources.size} tệp Java → .class"))

            // Step 5: D8 dexing
            emit(BuildEvent.Progress(72, "Chuyển bytecode sang DEX (D8)…"))
            emit(log(LogLevel.STEP, "[5/7] Chạy D8 chuyển .class → classes.dex"))
            val classFiles = classesDir.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
            require(classFiles.isNotEmpty()) { "Không tìm thấy tệp .class nào sau khi biên dịch" }

            runD8(d8Jar, androidJar, classFiles, dexDir, project.minSdk)
            val dexFile = File(dexDir, "classes.dex")
            require(dexFile.exists()) { "D8 không tạo được classes.dex" }
            emit(log(LogLevel.INFO, "Đã tạo classes.dex (${dexFile.length() / 1024} KB)"))

            // Step 6: Package APK (resources + dex + assets)
            emit(BuildEvent.Progress(86, "Đóng gói APK (resources + dex + assets)…"))
            emit(log(LogLevel.STEP, "[6/7] Đóng gói unsigned.apk"))
            packageApk(resourcesApk, dexDir, assetsDir, unsignedApk)
            emit(log(LogLevel.INFO, "Đã đóng gói unsigned.apk (${unsignedApk.length() / 1024} KB)"))

            // Step 7: Sign APK with v1 + v2 + v3
            emit(BuildEvent.Progress(94, "Ký APK (v1/v2/v3)…"))
            val keystoreCfg = keystoreManager.getActiveKeystore()
            val signingKey = keystoreManager.loadSigningKey(keystoreCfg)
            val variant = if (keystoreCfg.isDebug) "debug" else "release"
            emit(log(LogLevel.STEP, "[7/7] Ký APK bằng '${keystoreCfg.displayName}' ($variant)"))

            val safeName = project.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "app" }
            val outApk = File(project.apkOutputDir, "offline/${safeName}-${variant}.apk")
            ApkSignerHelper.signApk(unsignedApk, outApk, signingKey, project.minSdk)

            val elapsed = System.currentTimeMillis() - startMs
            emit(BuildEvent.Progress(100, "Hoàn tất!"))
            emit(log(LogLevel.SUCCESS, "Xuất APK thành công: ${outApk.name} (${outApk.length() / 1024} KB) trong ${elapsed / 1000.0}s"))
            emit(BuildEvent.Finished(true, apkFile = outApk, durationMs = elapsed, signedWith = keystoreCfg.displayName))
        } catch (e: Exception) {
            val elapsed = System.currentTimeMillis() - startMs
            emit(log(LogLevel.ERROR, "Lỗi build offline: ${e.message ?: e.javaClass.simpleName}"))
            emit(BuildEvent.Finished(false, errorSummary = e.message, durationMs = elapsed))
        }
    }.flowOn(Dispatchers.IO)

    private fun runProcess(command: List<String>): Pair<Int, String> {
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        val process = pb.start()
        val output = process.inputStream.bufferedReader().readText()
        val code = process.waitFor()
        return code to output.trim()
    }

    private fun runD8(
        d8Jar: File,
        androidJar: File,
        classFiles: List<File>,
        outputDir: File,
        minSdk: Int
    ) {
        val d8Args = mutableListOf(
            "--min-api", minSdk.coerceAtLeast(21).toString(),
            "--lib", androidJar.absolutePath,
            "--output", outputDir.absolutePath
        )
        d8Args.addAll(classFiles.map { it.absolutePath })

        val d8Class = runCatching { Class.forName("com.android.tools.r8.D8") }.getOrElse {
            val dexOpt = File(context.codeCacheDir, "d8_opt").apply { mkdirs() }
            val loader = DexClassLoader(
                d8Jar.absolutePath,
                dexOpt.absolutePath,
                null,
                context.classLoader
            )
            loader.loadClass("com.android.tools.r8.D8")
        }
        val mainMethod = d8Class.getMethod("main", Array<String>::class.java)
        mainMethod.invoke(null, d8Args.toTypedArray())
    }

    private fun packageApk(
        resourcesApk: File,
        dexDir: File,
        assetsDir: File,
        outApk: File
    ) {
        outApk.parentFile?.mkdirs()
        if (outApk.exists()) outApk.delete()

        ZipOutputStream(FileOutputStream(outApk)).use { zos ->
            val added = HashSet<String>()

            // Copy compiled resources (keep resources.arsc uncompressed!)
            ZipInputStream(FileInputStream(resourcesApk)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.name.startsWith("META-INF/") && added.add(entry.name)) {
                        val bytes = zis.readBytes()
                        val storeUncompressed = entry.name == "resources.arsc" || entry.name.endsWith(".png") || entry.name.endsWith(".webp")
                        val newEntry = ZipEntry(entry.name).apply {
                            if (storeUncompressed) {
                                method = ZipEntry.STORED
                                size = bytes.size.toLong()
                                compressedSize = bytes.size.toLong()
                                crc = CRC32().apply { update(bytes) }.value
                            }
                        }
                        zos.putNextEntry(newEntry)
                        zos.write(bytes)
                        zos.closeEntry()
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            // Add all classes*.dex files
            dexDir.listFiles()?.filter { it.extension == "dex" }?.sortedBy { it.name }?.forEach { dex ->
                if (added.add(dex.name)) {
                    zos.putNextEntry(ZipEntry(dex.name))
                    dex.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }

            // Add assets/** (critical for WebView HTML/CSS/JS APKs)
            if (assetsDir.exists()) {
                val basePath = assetsDir.toPath()
                assetsDir.walkTopDown().filter { it.isFile }.forEach { asset ->
                    val rel = "assets/" + basePath.relativize(asset.toPath()).toString().replace('\\', '/')
                    if (added.add(rel)) {
                        zos.putNextEntry(ZipEntry(rel))
                        asset.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
    }

    private fun parseEcjDiagnostics(raw: String): List<BuildLogEntry> {
        val entries = mutableListOf<BuildLogEntry>()
        val headerRegex = Regex("""^\d+\.\s+(ERROR|WARNING)\s+in\s+(.+?)\s+\(at line (\d+)\)""")
        val lines = raw.lines()
        var i = 0
        while (i < lines.size) {
            val match = headerRegex.find(lines[i].trim())
            if (match != null) {
                val kind = match.groupValues[1]
                val file = match.groupValues[2]
                val lineNo = match.groupValues[3].toIntOrNull()
                val detail = buildString {
                    append(lines[i].trim())
                    var j = i + 1
                    while (j < lines.size && !headerRegex.containsMatchIn(lines[j].trim()) && j <= i + 4) {
                        val t = lines[j].trimEnd()
                        if (t.isNotBlank() && !t.startsWith("----------")) {
                            append("\n  ").append(t)
                        }
                        j++
                    }
                }
                entries.add(
                    BuildLogEntry(
                        level = if (kind == "ERROR") LogLevel.ERROR else LogLevel.WARN,
                        message = detail,
                        filePath = file,
                        line = lineNo
                    )
                )
            }
            i++
        }
        if (entries.isEmpty() && raw.isNotBlank()) {
            entries.add(BuildLogEntry(LogLevel.ERROR, raw.trim()))
        }
        return entries
    }

    private fun log(level: LogLevel, msg: String) = BuildEvent.Log(BuildLogEntry(level, msg))
}
