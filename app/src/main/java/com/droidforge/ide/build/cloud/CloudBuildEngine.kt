package com.droidforge.ide.build.cloud

import android.util.Base64
import com.droidforge.ide.data.PreferencesManager
import com.droidforge.ide.model.BuildEvent
import com.droidforge.ide.model.BuildLogEntry
import com.droidforge.ide.model.CloudConfig
import com.droidforge.ide.model.IdeProject
import com.droidforge.ide.model.LogLevel
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class CloudBuildEngine(private val prefs: PreferencesManager) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun testConnection(config: CloudConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.isConfigured) { "Vui lòng điền Token, Owner và Repo" }
            val url = "https://api.github.com/repos/${config.repoOwner}/${config.repoName}"
            val req = baseRequest(url, config.githubToken).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("GitHub API lỗi HTTP ${resp.code}: ${resp.message}")
                }
                val obj = JsonParser.parseString(resp.body!!.string()).asJsonObject
                val fullName = obj.get("full_name")?.asString ?: "${config.repoOwner}/${config.repoName}"
                val defaultBranch = obj.get("default_branch")?.asString ?: "main"
                val isPrivate = obj.get("private")?.asBoolean ?: false
                "Kết nối thành công: $fullName (${if (isPrivate) "Private" else "Public"}, branch: $defaultBranch)"
            }
        }
    }

    fun buildApk(project: IdeProject): Flow<BuildEvent> = flow {
        val startMs = System.currentTimeMillis()
        try {
            val config = prefs.loadCloudConfig()
            if (!config.isConfigured) {
                val msg = "Chưa cấu hình Cloud Build (GitHub Actions). Mở Cài đặt → Cloud Build để nhập GitHub Token và repository."
                emit(log(LogLevel.ERROR, msg))
                emit(BuildEvent.Finished(false, errorSummary = msg, durationMs = System.currentTimeMillis() - startMs))
                return@flow
            }

            emit(BuildEvent.Progress(10, "Đang đồng bộ mã nguồn lên GitHub…"))
            emit(log(LogLevel.STEP, "[1/4] Đẩy mã nguồn '${project.name}' lên ${config.repoOwner}/${config.repoName}@${config.branch}"))

            val commitSha = pushProjectToGitHub(project, config) { fileCount ->
                emit(log(LogLevel.INFO, "Đã tải lên $fileCount tệp nguồn."))
            }
            emit(log(LogLevel.INFO, "Commit mới: ${commitSha.take(7)}"))

            emit(BuildEvent.Progress(30, "Kích hoạt GitHub Actions workflow…"))
            emit(log(LogLevel.STEP, "[2/4] Kích hoạt workflow '${config.workflowFile}' (${config.buildType})"))
            val triggerTime = System.currentTimeMillis() - 5_000L
            dispatchWorkflow(config)

            emit(BuildEvent.Progress(45, "Đang chờ Cloud Runner biên dịch Gradle…"))
            emit(log(LogLevel.STEP, "[3/4] Đang theo dõi tiến trình build trên GitHub Actions…"))

            val runId = waitForRunId(config, triggerTime)
                ?: error("Không tìm thấy workflow run mới sau khi kích hoạt. Hãy kiểm tra tệp .github/workflows/${config.workflowFile}.")
            emit(log(LogLevel.INFO, "Workflow Run ID: $runId"))

            var completed = false
            var conclusion = ""
            var pollCount = 0
            while (!completed && pollCount < 120) {
                delay(5_000L)
                pollCount++
                val (status, result) = fetchRunStatus(config, runId)
                val pct = (45 + (pollCount * 2)).coerceAtMost(84)
                emit(BuildEvent.Progress(pct, "Cloud build: $status…"))
                if (pollCount % 3 == 1) {
                    emit(log(LogLevel.INFO, "Trạng thái: $status${if (result.isNotBlank()) " ($result)" else ""}"))
                }
                if (status == "completed") {
                    completed = true
                    conclusion = result
                }
            }

            if (!completed || conclusion != "success") {
                val msg = if (!completed) "Hết thời gian chờ Cloud Build" else "Cloud Build thất bại (conclusion: $conclusion)"
                emit(log(LogLevel.ERROR, "$msg. Xem chi tiết tại https://github.com/${config.repoOwner}/${config.repoName}/actions/runs/$runId"))
                emit(BuildEvent.Finished(false, errorSummary = msg, durationMs = System.currentTimeMillis() - startMs))
                return@flow
            }

            emit(BuildEvent.Progress(90, "Đang tải APK artifact về máy…"))
            emit(log(LogLevel.STEP, "[4/4] Tải APK artifact từ GitHub Actions"))
            val apkFile = downloadApkArtifact(project, config, runId)
                ?: error("Build thành công nhưng không tìm thấy artifact APK.")

            val elapsed = System.currentTimeMillis() - startMs
            emit(BuildEvent.Progress(100, "Hoàn tất Cloud Build!"))
            emit(log(LogLevel.SUCCESS, "Đã tải APK: ${apkFile.name} (${apkFile.length() / 1024} KB) trong ${elapsed / 1000.0}s"))
            emit(BuildEvent.Finished(true, apkFile = apkFile, durationMs = elapsed, signedWith = "GitHub Actions (${config.buildType})"))
        } catch (e: Exception) {
            val elapsed = System.currentTimeMillis() - startMs
            emit(log(LogLevel.ERROR, "Lỗi Cloud Build: ${e.message ?: e.javaClass.simpleName}"))
            emit(BuildEvent.Finished(false, errorSummary = e.message, durationMs = elapsed))
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun pushProjectToGitHub(
        project: IdeProject,
        config: CloudConfig,
        onUploaded: suspend (Int) -> Unit
    ): String {
        val repoBase = "https://api.github.com/repos/${config.repoOwner}/${config.repoName}"
        val rootPath = project.rootDir.toPath()

        val files = project.rootDir.walkTopDown()
            .filter { it.isFile }
            .filterNot { f ->
                val rel = rootPath.relativize(f.toPath()).toString().replace('\\', '/')
                rel.startsWith("build/") || rel.startsWith(".droidforge/") || rel.startsWith(".git/") || rel.endsWith(".apk")
            }
            .toList()

        // Create blobs
        val treeItems = JsonArray()
        for (file in files) {
            val relPath = rootPath.relativize(file.toPath()).toString().replace('\\', '/')
            val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            val blobBody = JsonObject().apply {
                addProperty("content", b64)
                addProperty("encoding", "base64")
            }
            val blobReq = baseRequest("$repoBase/git/blobs", config.githubToken)
                .post(blobBody.toString().toRequestBody(jsonMedia))
                .build()
            val blobSha = client.newCall(blobReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Lỗi upload blob '$relPath': HTTP ${resp.code}")
                JsonParser.parseString(resp.body!!.string()).asJsonObject.get("sha").asString
            }
            treeItems.add(JsonObject().apply {
                addProperty("path", relPath)
                addProperty("mode", "100644")
                addProperty("type", "blob")
                addProperty("sha", blobSha)
            })
        }
        onUploaded(files.size)

        // Check existing branch commit (if repo non-empty)
        val parentCommitSha = runCatching {
            val refReq = baseRequest("$repoBase/git/ref/heads/${config.branch}", config.githubToken).get().build()
            client.newCall(refReq).execute().use { resp ->
                if (!resp.isSuccessful) null
                else JsonParser.parseString(resp.body!!.string()).asJsonObject
                    .getAsJsonObject("object").get("sha").asString
            }
        }.getOrNull()

        // Create tree
        val treeBody = JsonObject().apply { add("tree", treeItems) }
        val treeReq = baseRequest("$repoBase/git/trees", config.githubToken)
            .post(treeBody.toString().toRequestBody(jsonMedia))
            .build()
        val treeSha = client.newCall(treeReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Lỗi tạo git tree: HTTP ${resp.code}")
            JsonParser.parseString(resp.body!!.string()).asJsonObject.get("sha").asString
        }

        // Create commit
        val commitBody = JsonObject().apply {
            addProperty("message", "DroidForge IDE sync: ${project.name}")
            addProperty("tree", treeSha)
            if (parentCommitSha != null) {
                add("parents", JsonArray().apply { add(parentCommitSha) })
            }
        }
        val commitReq = baseRequest("$repoBase/git/commits", config.githubToken)
            .post(commitBody.toString().toRequestBody(jsonMedia))
            .build()
        val commitSha = client.newCall(commitReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Lỗi tạo commit: HTTP ${resp.code}")
            JsonParser.parseString(resp.body!!.string()).asJsonObject.get("sha").asString
        }

        // Update or create branch ref
        if (parentCommitSha != null) {
            val patchBody = JsonObject().apply {
                addProperty("sha", commitSha)
                addProperty("force", true)
            }
            val patchReq = baseRequest("$repoBase/git/refs/heads/${config.branch}", config.githubToken)
                .patch(patchBody.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(patchReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Lỗi cập nhật branch '${config.branch}': HTTP ${resp.code}")
            }
        } else {
            val createBody = JsonObject().apply {
                addProperty("ref", "refs/heads/${config.branch}")
                addProperty("sha", commitSha)
            }
            val createReq = baseRequest("$repoBase/git/refs", config.githubToken)
                .post(createBody.toString().toRequestBody(jsonMedia))
                .build()
            client.newCall(createReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Lỗi tạo branch '${config.branch}': HTTP ${resp.code}")
            }
        }
        return commitSha
    }

    private fun dispatchWorkflow(config: CloudConfig) {
        val url = "https://api.github.com/repos/${config.repoOwner}/${config.repoName}/actions/workflows/${config.workflowFile}/dispatches"
        val body = JsonObject().apply {
            addProperty("ref", config.branch)
            add("inputs", JsonObject().apply {
                addProperty("build_type", config.buildType)
            })
        }
        val req = baseRequest(url, config.githubToken)
            .post(body.toString().toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty()
                error("Không kích hoạt được workflow: HTTP ${resp.code} $errBody")
            }
        }
    }

    private suspend fun waitForRunId(config: CloudConfig, afterEpochMs: Long): Long? {
        val url = "https://api.github.com/repos/${config.repoOwner}/${config.repoName}/actions/workflows/${config.workflowFile}/runs?per_page=5"
        repeat(18) {
            delay(3_000L)
            val req = baseRequest(url, config.githubToken).get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val runs = JsonParser.parseString(resp.body!!.string()).asJsonObject
                        .getAsJsonArray("workflow_runs")
                    for (el in runs) {
                        val obj = el.asJsonObject
                        val createdAt = obj.get("created_at")?.asString ?: continue
                        val parsed = runCatching { java.time.Instant.parse(createdAt).toEpochMilli() }.getOrDefault(0L)
                        if (parsed >= afterEpochMs) {
                            return obj.get("id").asLong
                        }
                    }
                }
            }
        }
        return null
    }

    private fun fetchRunStatus(config: CloudConfig, runId: Long): Pair<String, String> {
        val url = "https://api.github.com/repos/${config.repoOwner}/${config.repoName}/actions/runs/$runId"
        val req = baseRequest(url, config.githubToken).get().build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use "unknown" to ""
            val obj = JsonParser.parseString(resp.body!!.string()).asJsonObject
            val status = obj.get("status")?.asString ?: "unknown"
            val conclusion = if (obj.get("conclusion")?.isJsonNull == false) obj.get("conclusion").asString else ""
            status to conclusion
        }
    }

    private fun downloadApkArtifact(project: IdeProject, config: CloudConfig, runId: Long): File? {
        val url = "https://api.github.com/repos/${config.repoOwner}/${config.repoName}/actions/runs/$runId/artifacts"
        val req = baseRequest(url, config.githubToken).get().build()
        val downloadUrl = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Lỗi lấy danh sách artifact: HTTP ${resp.code}")
            val arr = JsonParser.parseString(resp.body!!.string()).asJsonObject.getAsJsonArray("artifacts")
            arr.firstOrNull()?.asJsonObject?.get("archive_download_url")?.asString
        } ?: return null

        val outDir = File(project.apkOutputDir, "cloud").apply { mkdirs() }
        val dlReq = baseRequest(downloadUrl, config.githubToken).get().build()
        var extractedApk: File? = null
        client.newCall(dlReq).execute().use { resp ->
            if (!resp.isSuccessful) error("Lỗi tải artifact: HTTP ${resp.code}")
            val body = resp.body ?: error("Artifact rỗng")
            ZipInputStream(body.byteStream()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                        val fileName = File(entry.name).name
                        val target = File(outDir, fileName)
                        FileOutputStream(target).use { zis.copyTo(it) }
                        extractedApk = target
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        return extractedApk
    }

    private fun baseRequest(url: String, token: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "DroidForge-IDE/1.0")

    private fun log(level: LogLevel, msg: String) = BuildEvent.Log(BuildLogEntry(level, msg))
}
