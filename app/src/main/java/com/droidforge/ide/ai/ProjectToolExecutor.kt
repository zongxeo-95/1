package com.droidforge.ide.ai

import android.content.Context
import com.droidforge.ide.build.offline.OfflineBuildEngine
import com.droidforge.ide.build.offline.ToolchainManager
import com.droidforge.ide.data.KeystoreManager
import com.droidforge.ide.data.PreferencesManager
import com.droidforge.ide.model.BuildEvent
import com.droidforge.ide.model.IdeProject
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.toList
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader

data class AgentAction(
    val tool: String,
    val args: JsonObject
)

data class ParsedAiTurn(
    val thought: String,
    val message: String,
    val actions: List<AgentAction>,
    val isValidJson: Boolean
)

data class ToolExecutionResult(
    val tool: String,
    val ok: Boolean,
    val summary: String,
    val outputForAi: String,
    val filePath: String? = null,
    val diffPreview: String? = null,
    val updatedPlan: List<PlanStep>? = null,
    val isFinished: Boolean = false,
    val finishSummary: String? = null,
    val modifiedFileRelPath: String? = null
)

class ProjectToolExecutor(
    private val context: Context,
    private val rootDir: File,
    private val project: IdeProject?,
    private val subagentRunner: suspend (role: AgentRole, prompt: String) -> String
) {

    private val ignoredDirs = setOf(".git", ".gradle", ".droidforge", "build", ".idea", "node_modules")
    private val canonicalRoot: String get() = rootDir.canonicalPath + File.separator

    fun parseAiResponse(raw: String): ParsedAiTurn {
        // Strip <think>...</think> reasoning blocks produced by DeepSeek R1 / Qwen / etc.
        val cleaned = raw
            .replace(Regex("(?s)<think>.*?</think>"), "")
            .trim()

        val jsonCandidate = extractJsonObject(cleaned)
        if (jsonCandidate != null) {
            val parsed = runCatching { JsonParser.parseString(jsonCandidate).asJsonObject }.getOrNull()
            if (parsed != null) {
                val thought = parsed.getStringOrEmpty("thought")
                val message = parsed.getStringOrEmpty("message")
                val actions = mutableListOf<AgentAction>()

                when {
                    parsed.has("actions") && parsed.get("actions").isJsonArray -> {
                        parsed.getAsJsonArray("actions").forEach { el ->
                            if (el.isJsonObject) {
                                val obj = el.asJsonObject
                                val t = obj.getStringOrEmpty("tool").ifBlank { obj.getStringOrEmpty("name") }
                                val a = when {
                                    obj.has("args") && obj.get("args").isJsonObject -> obj.getAsJsonObject("args")
                                    obj.has("arguments") && obj.get("arguments").isJsonObject -> obj.getAsJsonObject("arguments")
                                    else -> obj
                                }
                                if (t.isNotBlank()) actions.add(AgentAction(t, a))
                            }
                        }
                    }
                    parsed.has("tool") || parsed.has("action") -> {
                        val t = parsed.getStringOrEmpty("tool").ifBlank { parsed.getStringOrEmpty("action") }
                        val a = if (parsed.has("args") && parsed.get("args").isJsonObject) {
                            parsed.getAsJsonObject("args")
                        } else {
                            parsed
                        }
                        if (t.isNotBlank()) actions.add(AgentAction(t, a))
                    }
                }

                if (actions.isNotEmpty() || message.isNotBlank() || thought.isNotBlank()) {
                    return ParsedAiTurn(
                        thought = thought,
                        message = message,
                        actions = actions,
                        isValidJson = true
                    )
                }
            }
        }

        return ParsedAiTurn(
            thought = "",
            message = cleaned,
            actions = emptyList(),
            isValidJson = false
        )
    }

    suspend fun execute(action: AgentAction): ToolExecutionResult {
        return try {
            when (action.tool.lowercase()) {
                "update_plan" -> execUpdatePlan(action.args)
                "list_files" -> execListFiles(action.args)
                "read_file" -> execReadFile(action.args)
                "write_file" -> execWriteFile(action.args)
                "replace_in_file" -> execReplaceInFile(action.args)
                "search_code" -> execSearchCode(action.args)
                "delete_file" -> execDeleteFile(action.args)
                "check_syntax" -> execCheckSyntax(action.args)
                "run_build" -> execRunBuild()
                "delegate_subagent" -> execDelegateSubagent(action.args)
                "finish_task" -> execFinishTask(action.args)
                else -> ToolExecutionResult(
                    tool = action.tool,
                    ok = false,
                    summary = "Công cụ không tồn tại: ${action.tool}",
                    outputForAi = "ERROR: Unknown tool '${action.tool}'. Allowed tools: update_plan, list_files, read_file, write_file, replace_in_file, search_code, delete_file, check_syntax, run_build, delegate_subagent, finish_task."
                )
            }
        } catch (e: Exception) {
            ToolExecutionResult(
                tool = action.tool,
                ok = false,
                summary = "Lỗi ${action.tool}: ${e.message}",
                outputForAi = "ERROR executing ${action.tool}: ${e.message}"
            )
        }
    }

    private fun execUpdatePlan(args: JsonObject): ToolExecutionResult {
        val stepsArr: JsonArray = args.getAsJsonArray("steps")
            ?: return fail("update_plan", "Thiếu mảng 'steps'")
        val steps = mutableListOf<PlanStep>()
        for (el in stepsArr) {
            if (!el.isJsonObject) continue
            val o = el.asJsonObject
            val title = o.getStringOrEmpty("title")
            if (title.isBlank()) continue
            val status = when (o.getStringOrEmpty("status").lowercase()) {
                "done", "completed" -> PlanStepStatus.DONE
                "in_progress", "running" -> PlanStepStatus.IN_PROGRESS
                "failed", "error" -> PlanStepStatus.FAILED
                "skipped" -> PlanStepStatus.SKIPPED
                else -> PlanStepStatus.PENDING
            }
            val role = when (o.getStringOrEmpty("role").uppercase()) {
                "PLANNER", "PLAN" -> AgentRole.PLANNER
                "CODER", "CODE" -> AgentRole.CODER
                "REVIEWER", "REVIEW" -> AgentRole.REVIEWER
                "ORCHESTRATOR", "ORCH" -> AgentRole.ORCHESTRATOR
                else -> AgentRole.ANY
            }
            steps.add(PlanStep(title = title, status = status, assignedRole = role))
        }
        val done = steps.count { it.status == PlanStepStatus.DONE }
        return ToolExecutionResult(
            tool = "update_plan",
            ok = true,
            summary = "Đã cập nhật kế hoạch ($done/${steps.size} hoàn tất)",
            outputForAi = "Plan updated successfully: $done/${steps.size} steps done.",
            updatedPlan = steps
        )
    }

    private fun execListFiles(args: JsonObject): ToolExecutionResult {
        val relPath = args.getStringOrEmpty("path").trim().removePrefix("/")
        val baseDir = if (relPath.isBlank()) rootDir else resolveSafe(relPath)
        if (!baseDir.exists()) {
            return fail("list_files", "Thư mục không tồn tại: $relPath")
        }
        val maxDepth = args.getIntOrDefault("max_depth", 6).coerceIn(1, 10)
        val lines = mutableListOf<String>()

        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth || lines.size >= 250) return
            val children = dir.listFiles()
                ?.filterNot { it.name in ignoredDirs }
                ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                ?: return
            for (c in children) {
                val rel = c.relativeTo(rootDir).path
                if (c.isDirectory) {
                    lines.add("$rel/")
                    walk(c, depth + 1)
                } else {
                    lines.add("$rel (${c.length()} B)")
                }
                if (lines.size >= 250) return
            }
        }
        walk(baseDir, 0)
        val text = if (lines.isEmpty()) "(Thư mục trống)" else lines.joinToString("\n")
        return ToolExecutionResult(
            tool = "list_files",
            ok = true,
            summary = "Tìm thấy ${lines.size} mục${if (relPath.isNotBlank()) " trong $relPath" else ""}",
            outputForAi = text
        )
    }

    private fun execReadFile(args: JsonObject): ToolExecutionResult {
        val path = args.getStringOrEmpty("path").trim()
        if (path.isBlank()) return fail("read_file", "Thiếu tham số 'path'")
        val file = resolveSafe(path)
        if (!file.exists() || !file.isFile) return fail("read_file", "Không tìm thấy tệp: $path")
        val allLines = file.readLines()
        val start = args.getIntOrDefault("start_line", 1).coerceAtLeast(1)
        val end = args.getIntOrDefault("end_line", minOf(allLines.size, start + 249))
            .coerceIn(start, maxOf(start, allLines.size))
        val slice = if (allLines.isEmpty()) {
            "(empty file)"
        } else {
            (start..end).joinToString("\n") { lineNo ->
                "$lineNo: ${allLines[lineNo - 1]}"
            }
        }
        val rel = file.relativeTo(rootDir).path
        val truncatedNote = if (end < allLines.size) "\n... (total ${allLines.size} lines)" else ""
        return ToolExecutionResult(
            tool = "read_file",
            ok = true,
            summary = "Đọc $rel (dòng $start–$end/${allLines.size})",
            outputForAi = "FILE: $rel\n$slice$truncatedNote",
            filePath = rel
        )
    }

    private fun execWriteFile(args: JsonObject): ToolExecutionResult {
        val path = args.getStringOrEmpty("path").trim()
        if (path.isBlank()) return fail("write_file", "Thiếu tham số 'path'")
        val content = args.getStringOrEmpty("content")
        val file = resolveSafe(path)
        val oldContent = if (file.exists() && file.isFile) file.readText() else null
        file.parentFile?.mkdirs()
        file.writeText(content)
        val rel = file.relativeTo(rootDir).path
        val diff = buildCompactDiff(oldContent, content)
        val actionLabel = if (oldContent == null) "Tạo mới" else "Cập nhật"
        return ToolExecutionResult(
            tool = "write_file",
            ok = true,
            summary = "$actionLabel $rel (${content.lines().size} dòng)",
            outputForAi = "SUCCESS: Wrote $rel (${content.length} chars, ${content.lines().size} lines).\n$diff",
            filePath = rel,
            diffPreview = diff,
            modifiedFileRelPath = rel
        )
    }

    private fun execReplaceInFile(args: JsonObject): ToolExecutionResult {
        val path = args.getStringOrEmpty("path").trim()
        val target = args.getStringOrEmpty("target")
        val replacement = args.getStringOrEmpty("replacement")
        if (path.isBlank() || target.isEmpty()) {
            return fail("replace_in_file", "Thiếu 'path' hoặc 'target'")
        }
        val file = resolveSafe(path)
        if (!file.exists() || !file.isFile) return fail("replace_in_file", "Không tìm thấy tệp: $path")
        val original = file.readText()
        if (!original.contains(target)) {
            return fail(
                "replace_in_file",
                "Không tìm thấy đoạn mã cần thay trong $path. Hãy dùng read_file để kiểm tra chính xác."
            )
        }
        val replaceAll = args.getBooleanOrDefault("replace_all", false)
        val updated = if (replaceAll) original.replace(target, replacement) else original.replaceFirst(target, replacement)
        file.writeText(updated)
        val rel = file.relativeTo(rootDir).path
        val diff = buildCompactDiff(target, replacement)
        return ToolExecutionResult(
            tool = "replace_in_file",
            ok = true,
            summary = "Đã sửa $rel",
            outputForAi = "SUCCESS: Updated $rel.\n$diff",
            filePath = rel,
            diffPreview = diff,
            modifiedFileRelPath = rel
        )
    }

    private fun execSearchCode(args: JsonObject): ToolExecutionResult {
        val query = args.getStringOrEmpty("query")
        if (query.isBlank()) return fail("search_code", "Thiếu từ khóa 'query'")
        val matches = mutableListOf<String>()
        rootDir.walkTopDown()
            .onEnter { dir -> dir.name !in ignoredDirs }
            .filter { it.isFile && it.length() < 512_000 }
            .forEach { f ->
                if (matches.size >= 80) return@forEach
                val rel = f.relativeTo(rootDir).path
                runCatching {
                    f.readLines().forEachIndexed { idx, line ->
                        if (matches.size < 80 && line.contains(query, ignoreCase = true)) {
                            matches.add("$rel:${idx + 1}: ${line.trim().take(140)}")
                        }
                    }
                }
            }
        val text = if (matches.isEmpty()) "Không tìm thấy '$query'" else matches.joinToString("\n")
        return ToolExecutionResult(
            tool = "search_code",
            ok = true,
            summary = "Tìm '$query': ${matches.size} kết quả",
            outputForAi = text
        )
    }

    private fun execDeleteFile(args: JsonObject): ToolExecutionResult {
        val path = args.getStringOrEmpty("path").trim()
        if (path.isBlank()) return fail("delete_file", "Thiếu 'path'")
        val file = resolveSafe(path)
        if (!file.exists()) return fail("delete_file", "Tệp không tồn tại: $path")
        val rel = file.relativeTo(rootDir).path
        val deleted = file.deleteRecursively()
        return ToolExecutionResult(
            tool = "delete_file",
            ok = deleted,
            summary = if (deleted) "Đã xóa $rel" else "Không thể xóa $rel",
            outputForAi = if (deleted) "SUCCESS: Deleted $rel" else "ERROR: Failed to delete $rel",
            filePath = rel
        )
    }

    private fun execCheckSyntax(args: JsonObject): ToolExecutionResult {
        val path = args.getStringOrEmpty("path").trim()
        val filesToCheck = if (path.isNotBlank()) {
            listOf(resolveSafe(path)).filter { it.exists() && it.isFile }
        } else {
            rootDir.walkTopDown()
                .onEnter { it.name !in ignoredDirs }
                .filter {
                    it.isFile && it.extension.lowercase() in setOf("xml", "json", "java", "kt", "js")
                }
                .take(40)
                .toList()
        }
        val errors = validateFiles(filesToCheck)
        return if (errors.isEmpty()) {
            ToolExecutionResult(
                tool = "check_syntax",
                ok = true,
                summary = "Cú pháp OK (${filesToCheck.size} tệp)",
                outputForAi = "SYNTAX OK: Checked ${filesToCheck.size} file(s), no errors detected."
            )
        } else {
            ToolExecutionResult(
                tool = "check_syntax",
                ok = false,
                summary = "Phát hiện ${errors.size} lỗi cú pháp",
                outputForAi = "SYNTAX ERRORS:\n${errors.joinToString("\n")}"
            )
        }
    }

    fun validateModifiedFiles(relPaths: List<String>): List<String> {
        val files = relPaths.mapNotNull { runCatching { resolveSafe(it) }.getOrNull() }
            .filter { it.exists() && it.isFile }
        return validateFiles(files)
    }

    private fun validateFiles(files: List<File>): List<String> {
        val errors = mutableListOf<String>()
        for (f in files) {
            val rel = f.relativeTo(rootDir).path
            when (f.extension.lowercase()) {
                "xml" -> {
                    runCatching {
                        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
                        val parser = factory.newPullParser()
                        parser.setInput(StringReader(f.readText()))
                        var event = parser.eventType
                        while (event != XmlPullParser.END_DOCUMENT) {
                            event = parser.next()
                        }
                    }.onFailure { e ->
                        errors.add("$rel: XML error - ${e.message?.take(160)}")
                    }
                }
                "json" -> {
                    runCatching { JsonParser.parseString(f.readText()) }
                        .onFailure { e -> errors.add("$rel: JSON error - ${e.message?.take(160)}") }
                }
                "java", "kt", "js" -> {
                    val braceErr = checkBalancedBraces(f.readText())
                    if (braceErr != null) {
                        errors.add("$rel: $braceErr")
                    }
                }
            }
        }
        return errors
    }

    private suspend fun execRunBuild(): ToolExecutionResult {
        val proj = project ?: return ToolExecutionResult(
            tool = "run_build",
            ok = false,
            summary = "Không gắn dự án Android",
            outputForAi = "No Android project attached to this session. Use check_syntax instead."
        )
        val prefs = PreferencesManager(context)
        val toolchain = ToolchainManager(context, prefs)
        val status = toolchain.checkStatus()
        if (!proj.type.supportsOffline || !status.isOfflineReady) {
            val syntaxRes = execCheckSyntax(JsonObject())
            val reason = if (!proj.type.supportsOffline) {
                "Dự án ${proj.type.displayName} dùng Cloud Gradle build."
            } else {
                "Offline Toolchain chưa đủ (thiếu android.jar/aapt2/d8.jar)."
            }
            return ToolExecutionResult(
                tool = "run_build",
                ok = syntaxRes.ok,
                summary = "$reason Đã chạy check_syntax: ${syntaxRes.summary}",
                outputForAi = "BUILD NOTE: $reason Fallback syntax check result:\n${syntaxRes.outputForAi}"
            )
        }

        val engine = OfflineBuildEngine(context, toolchain, KeystoreManager(prefs))
        val events = engine.buildApk(proj).toList()
        val finished = events.filterIsInstance<BuildEvent.Finished>().lastOrNull()
        val logs = events.filterIsInstance<BuildEvent.Log>().map { "[${it.entry.level}] ${it.entry.message}" }
        val ok = finished?.success == true
        val tail = logs.takeLast(25).joinToString("\n")
        return ToolExecutionResult(
            tool = "run_build",
            ok = ok,
            summary = if (ok) "Build APK thành công: ${finished?.apkFile?.name}" else "Build thất bại: ${finished?.errorSummary}",
            outputForAi = if (ok) {
                "BUILD SUCCESS: ${finished?.apkFile?.name} (${finished?.durationMs}ms)\n$tail"
            } else {
                "BUILD FAILED: ${finished?.errorSummary}\n$tail"
            }
        )
    }

    private suspend fun execDelegateSubagent(args: JsonObject): ToolExecutionResult {
        val roleStr = args.getStringOrEmpty("role").uppercase()
        val prompt = args.getStringOrEmpty("prompt").trim()
        if (prompt.isBlank()) return fail("delegate_subagent", "Thiếu tham số 'prompt'")
        val role = when (roleStr) {
            "PLANNER", "PLAN" -> AgentRole.PLANNER
            "CODER", "CODE" -> AgentRole.CODER
            "REVIEWER", "REVIEW" -> AgentRole.REVIEWER
            "ORCHESTRATOR", "ORCH" -> AgentRole.ORCHESTRATOR
            else -> AgentRole.ANY
        }
        val response = subagentRunner(role, prompt)
        return ToolExecutionResult(
            tool = "delegate_subagent",
            ok = true,
            summary = "Sub-agent ${role.shortBadge} đã hoàn tất phản hồi",
            outputForAi = "SUBAGENT (${role.label}) RESPONSE:\n${response.take(6000)}"
        )
    }

    private fun execFinishTask(args: JsonObject): ToolExecutionResult {
        val summary = args.getStringOrEmpty("summary").ifBlank { "Đã hoàn thành nhiệm vụ." }
        return ToolExecutionResult(
            tool = "finish_task",
            ok = true,
            summary = "Hoàn thành nhiệm vụ",
            outputForAi = "TASK COMPLETED",
            isFinished = true,
            finishSummary = summary
        )
    }

    private fun resolveSafe(relPath: String): File {
        val clean = relPath.removePrefix("/").replace('\\', '/')
        val candidate = File(rootDir, clean)
        val canon = candidate.canonicalPath
        if (canon != rootDir.canonicalPath && !canon.startsWith(canonicalRoot)) {
            throw SecurityException("Truy cập ngoài thư mục dự án bị từ chối: $relPath")
        }
        return candidate
    }

    private fun fail(tool: String, message: String) = ToolExecutionResult(
        tool = tool,
        ok = false,
        summary = message,
        outputForAi = "ERROR: $message"
    )

    private fun buildCompactDiff(oldText: String?, newText: String): String {
        if (oldText == null) {
            val preview = newText.lines().take(20).joinToString("\n") { "+ $it" }
            val more = (newText.lines().size - 20).takeIf { it > 0 }?.let { "\n… (+$it dòng)" }.orEmpty()
            return preview + more
        }
        val oldLines = oldText.lines()
        val newLines = newText.lines()
        val removed = oldLines.filterNot { it in newLines }.take(12).map { "- $it" }
        val added = newLines.filterNot { it in oldLines }.take(12).map { "+ $it" }
        val combined = (removed + added)
        return if (combined.isEmpty()) "(không đổi dòng)" else combined.joinToString("\n")
    }

    private fun checkBalancedBraces(code: String): String? {
        var curly = 0
        var paren = 0
        var inStr: Char? = null
        var inLineComment = false
        var inBlockComment = false
        var i = 0
        while (i < code.length) {
            val c = code[i]
            val next = code.getOrNull(i + 1)
            if (inLineComment) {
                if (c == '\n') inLineComment = false
                i++; continue
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') { inBlockComment = false; i += 2; continue }
                i++; continue
            }
            if (inStr != null) {
                if (c == '\\') { i += 2; continue }
                if (c == inStr) inStr = null
                i++; continue
            }
            if (c == '/' && next == '/') { inLineComment = true; i += 2; continue }
            if (c == '/' && next == '*') { inBlockComment = true; i += 2; continue }
            if (c == '"' || c == '\'') { inStr = c; i++; continue }
            when (c) {
                '{' -> curly++
                '}' -> { curly--; if (curly < 0) return "Thừa dấu '}'" }
                '(' -> paren++
                ')' -> { paren--; if (paren < 0) return "Thừa dấu ')'" }
            }
            i++
        }
        return when {
            curly != 0 -> "Thiếu dấu '}' (lệch $curly)"
            paren != 0 -> "Thiếu dấu ')' (lệch $paren)"
            else -> null
        }
    }

    private fun extractJsonObject(text: String): String? {
        // 1. Prefer fenced ```json ... ```
        val fenceRegex = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```", RegexOption.IGNORE_CASE)
        fenceRegex.find(text)?.groupValues?.getOrNull(1)?.let { return it }

        // 2. Try whole text if starts with {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed

        // 3. Find first balanced top-level JSON object containing "tool" or "actions" or "message"
        var start = text.indexOf('{')
        while (start >= 0) {
            var depth = 0
            var inString = false
            var escape = false
            for (i in start until text.length) {
                val c = text[i]
                if (escape) { escape = false; continue }
                if (inString) {
                    if (c == '\\') escape = true
                    else if (c == '"') inString = false
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            val slice = text.substring(start, i + 1)
                            if (slice.contains("\"tool\"") || slice.contains("\"actions\"") || slice.contains("\"message\"")) {
                                return slice
                            }
                            break
                        }
                    }
                }
            }
            start = text.indexOf('{', start + 1)
        }
        return null
    }

    private fun JsonObject.getStringOrEmpty(key: String): String =
        runCatching {
            val el = get(key) ?: return ""
            if (el.isJsonNull) "" else el.asString
        }.getOrDefault("")

    private fun JsonObject.getIntOrDefault(key: String, defaultVal: Int): Int =
        runCatching {
            val el = get(key) ?: return defaultVal
            if (el.isJsonNull) defaultVal else el.asInt
        }.getOrDefault(defaultVal)

    private fun JsonObject.getBooleanOrDefault(key: String, defaultVal: Boolean): Boolean =
        runCatching {
            val el = get(key) ?: return defaultVal
            if (el.isJsonNull) defaultVal else el.asBoolean
        }.getOrDefault(defaultVal)
}
