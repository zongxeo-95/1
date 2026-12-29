package com.droidforge.ide.ai

import android.content.Context
import com.droidforge.ide.DroidForgeApp
import com.droidforge.ide.data.ProjectRepository
import com.droidforge.ide.model.IdeProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

object AntigravityAgentEngine {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val llmClient = MultiProviderLlmClient()
    private val roundRobinCursor = AtomicInteger(0)

    private val _session = MutableStateFlow<AgentTaskSession?>(null)
    val session: StateFlow<AgentTaskSession?> = _session.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var runJob: Job? = null
    @Volatile private var paused = false
    @Volatile private var stopRequested = false
    private val pendingSteerMessages = mutableListOf<String>()
    private val steerLock = Any()

    private fun store(context: Context = DroidForgeApp.instance) = AiConfigStore(context)

    fun loadSessionIntoView(sessionId: String, context: Context = DroidForgeApp.instance): AgentTaskSession? {
        val loaded = store(context).loadSession(sessionId) ?: return null
        if (runJob?.isActive != true) {
            _session.value = loaded
        }
        return loaded
    }

    fun attachOrCreateSession(
        projectId: String?,
        projectName: String?,
        forceNew: Boolean = false,
        context: Context = DroidForgeApp.instance
    ): AgentTaskSession {
        val current = _session.value
        if (!forceNew && current != null && current.projectId == projectId && runJob?.isActive == true) {
            return current
        }
        if (!forceNew) {
            val latest = store(context).listSessions(projectId).firstOrNull()
            if (latest != null) {
                _session.value = latest
                return latest
            }
        }
        val fresh = AgentTaskSession(
            projectId = projectId,
            projectName = projectName,
            title = if (projectName != null) "Task • $projectName" else "Nhiệm vụ Antigravity",
            goal = "",
            status = TaskStatus.IDLE
        )
        _session.value = fresh
        return fresh
    }

    fun isRunning(): Boolean = runJob?.isActive == true

    fun startNewTask(
        context: Context,
        project: IdeProject?,
        goal: String
    ) {
        val trimmed = goal.trim()
        if (trimmed.isBlank()) return

        // If already running for same session, steer instead of wiping progress!
        if (isRunning() && _session.value != null && _session.value?.projectId == project?.id) {
            injectUserMessage(context, trimmed)
            return
        }

        val current = _session.value
        val baseSession = if (current != null &&
            current.projectId == project?.id &&
            current.status in setOf(TaskStatus.IDLE, TaskStatus.COMPLETED, TaskStatus.STOPPED, TaskStatus.FAILED, TaskStatus.PAUSED)
        ) {
            if (current.goal.isBlank()) {
                current.copy(
                    title = trimmed.take(42).let { if (trimmed.length > 42) "$it…" else it },
                    goal = trimmed
                )
            } else {
                current.copy(goal = "${current.goal}\n\n[Yêu cầu bổ sung]: $trimmed")
            }
        } else {
            AgentTaskSession(
                projectId = project?.id,
                projectName = project?.name,
                title = trimmed.take(42).let { if (trimmed.length > 42) "$it…" else it },
                goal = trimmed
            )
        }

        val withUserMsg = baseSession.copy(
            status = TaskStatus.PLANNING,
            cooldownMessage = "",
            timeline = baseSession.timeline + AgentTimelineItem(
                role = AgentMessageRole.USER,
                title = "Nhiệm vụ giao cho AI",
                content = trimmed
            ),
            conversationHistory = baseSession.conversationHistory + LlmMessage("user", trimmed),
            updatedAt = System.currentTimeMillis()
        )
        updateAndSave(context, withUserMsg)
        launchExecutionLoop(context.applicationContext, project)
    }

    fun resumeSession(context: Context, project: IdeProject?) {
        val cur = _session.value ?: return
        if (isRunning()) {
            paused = false
            updateAndSave(context, cur.copy(status = TaskStatus.RUNNING, cooldownMessage = ""))
            return
        }
        if (cur.goal.isBlank()) return
        val resumeHistory = if (cur.conversationHistory.lastOrNull()?.role == "assistant") {
            cur.conversationHistory + LlmMessage(
                "user",
                "Tiếp tục hoàn thành nhiệm vụ còn dang dở từ bước hiện tại. Kiểm tra trạng thái kế hoạch và tiếp tục thực thi cho đến khi xong."
            )
        } else {
            cur.conversationHistory
        }
        val updated = cur.copy(
            status = TaskStatus.RUNNING,
            cooldownMessage = "",
            conversationHistory = resumeHistory,
            timeline = cur.timeline + AgentTimelineItem(
                role = AgentMessageRole.SYSTEM,
                title = "Tiếp tục thực thi",
                content = "Khôi phục từ checkpoint (Bước ${cur.stepCount}, ${cur.changedFiles.size} tệp đã sửa)."
            ),
            updatedAt = System.currentTimeMillis()
        )
        updateAndSave(context, updated)
        launchExecutionLoop(context.applicationContext, project)
    }

    fun pause(context: Context = DroidForgeApp.instance) {
        paused = true
        _session.value?.let {
            updateAndSave(context, it.copy(status = TaskStatus.PAUSED, cooldownMessage = "Đang tạm dừng theo yêu cầu"))
        }
    }

    fun stop(context: Context = DroidForgeApp.instance) {
        stopRequested = true
        paused = false
        runJob?.cancel()
        runJob = null
        _session.value?.let {
            if (it.status in setOf(TaskStatus.RUNNING, TaskStatus.PLANNING, TaskStatus.WAITING_COOLDOWN, TaskStatus.PAUSED)) {
                updateAndSave(
                    context,
                    it.copy(
                        status = TaskStatus.STOPPED,
                        cooldownMessage = "",
                        timeline = it.timeline + AgentTimelineItem(
                            role = AgentMessageRole.SYSTEM,
                            title = "Đã dừng",
                            content = "Tiến độ đã được lưu checkpoint. Bạn có thể nhấn Tiếp tục bất cứ lúc nào."
                        )
                    )
                )
            }
        }
        AgentForegroundService.stopService(context)
    }

    fun injectUserMessage(context: Context, text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        synchronized(steerLock) { pendingSteerMessages.add(clean) }
        _session.value?.let { cur ->
            updateAndSave(
                context,
                cur.copy(
                    timeline = cur.timeline + AgentTimelineItem(
                        role = AgentMessageRole.USER,
                        title = "Chỉ đạo bổ sung (giữa chừng)",
                        content = clean
                    )
                )
            )
        }
        _events.tryEmit("Đã gửi chỉ đạo bổ sung tới AI đang chạy")
    }

    private fun launchExecutionLoop(appContext: Context, projectArg: IdeProject?) {
        stopRequested = false
        paused = false
        val settings = store(appContext).loadSettings()
        if (settings.runInForegroundService) {
            AgentForegroundService.startService(appContext)
        }

        runJob?.cancel()
        runJob = scope.launch {
            try {
                runLoop(appContext, projectArg)
            } catch (_: CancellationException) {
                // handled cleanly
            } catch (e: Exception) {
                _session.value?.let { cur ->
                    updateAndSave(
                        appContext,
                        cur.copy(
                            status = TaskStatus.FAILED,
                            cooldownMessage = "",
                            timeline = cur.timeline + AgentTimelineItem(
                                role = AgentMessageRole.SYSTEM,
                                title = "Lỗi không mong muốn",
                                content = e.message ?: e.javaClass.simpleName,
                                isError = true
                            )
                        )
                    )
                }
            } finally {
                AgentForegroundService.updateNotification(appContext, _session.value)
                val finalStatus = _session.value?.status
                if (finalStatus !in setOf(TaskStatus.RUNNING, TaskStatus.PLANNING, TaskStatus.WAITING_COOLDOWN)) {
                    AgentForegroundService.stopService(appContext)
                }
            }
        }
    }

    private suspend fun runLoop(appContext: Context, projectArg: IdeProject?) {
        val configStore = store(appContext)
        val initialSession = _session.value ?: return
        val project = projectArg ?: initialSession.projectId?.let { ProjectRepository().getProjectById(it) }
        val workspaceDir = project?.rootDir ?: configStore.workspaceDirFor(initialSession.id)

        val providers = configStore.loadProviders().filter { it.enabled && it.hasAnyConfiguredKey() }
        if (providers.isEmpty()) {
            updateAndSave(
                appContext,
                initialSession.copy(
                    status = TaskStatus.FAILED,
                    timeline = initialSession.timeline + AgentTimelineItem(
                        role = AgentMessageRole.SYSTEM,
                        title = "Chưa có nguồn API AI",
                        content = "Hãy mở mục 'Nguồn API & Đa AI' để thêm ít nhất 1 nguồn AI (Gemini, OpenRouter, Groq, OpenAI, Claude, DeepSeek, Ollama…).",
                        isError = true
                    )
                )
            )
            return
        }

        val toolExecutor = ProjectToolExecutor(
            context = appContext,
            rootDir = workspaceDir,
            project = project,
            subagentRunner = { role, prompt ->
                runSubagentCall(appContext, role, prompt, project, workspaceDir)
            }
        )

        // Optional Parallel Council phase on brand new task when PARALLEL_COUNCIL strategy is active
        val initSettings = configStore.loadSettings()
        if (initSettings.routingStrategy == RoutingStrategy.PARALLEL_COUNCIL &&
            initialSession.stepCount == 0 &&
            providers.size >= 2
        ) {
            runParallelCouncilPlanning(appContext, workspaceDir, project, initialSession.goal)
        }

        var invalidJsonStreak = 0

        while (!stopRequested) {
            // Pause handling
            while (paused && !stopRequested) {
                delay(400)
            }
            if (stopRequested) break

            val settings = configStore.loadSettings()
            var cur = _session.value ?: break

            if (cur.stepCount >= settings.maxAgentSteps) {
                updateAndSave(
                    appContext,
                    cur.copy(
                        status = TaskStatus.PAUSED,
                        cooldownMessage = "Đã đạt giới hạn ${settings.maxAgentSteps} bước — nhấn Tiếp tục để chạy thêm.",
                        timeline = cur.timeline + AgentTimelineItem(
                            role = AgentMessageRole.SYSTEM,
                            title = "Đạt checkpoint ${settings.maxAgentSteps} bước",
                            content = "AI đã thực hiện ${cur.stepCount} bước. Nhấn 'Tiếp tục' để cho AI chạy thêm mà không mất tiến độ."
                        )
                    )
                )
                break
            }

            // Drain any live user steering messages
            val steered = synchronized(steerLock) {
                if (pendingSteerMessages.isEmpty()) null
                else {
                    val copy = pendingSteerMessages.joinToString("\n")
                    pendingSteerMessages.clear()
                    copy
                }
            }
            if (steered != null) {
                cur = cur.copy(
                    conversationHistory = cur.conversationHistory + LlmMessage("user", "[Chỉ đạo bổ sung]: $steered")
                )
                updateAndSave(appContext, cur)
            }

            // Determine role for this step based on plan / progress
            val stepRole = determineRoleForStep(cur)
            cur = cur.copy(
                activeRole = stepRole,
                status = if (cur.planSteps.isEmpty()) TaskStatus.PLANNING else TaskStatus.RUNNING,
                cooldownMessage = ""
            )
            updateAndSave(appContext, cur)
            AgentForegroundService.updateNotification(appContext, cur)

            val systemPrompt = buildSystemPrompt(project, workspaceDir, cur, stepRole)
            val contextMessages = compactHistory(cur.conversationHistory, settings.maxContextMessages)

            val callResult = callWithNeverStopFailover(
                appContext = appContext,
                role = stepRole,
                systemPrompt = systemPrompt,
                messages = contextMessages,
                settings = settings
            )

            if (callResult == null) {
                // Stopped or no providers left when infinite wait disabled
                break
            }

            cur = _session.value ?: break
            val parsed = toolExecutor.parseAiResponse(callResult.text)
            val assistantMsgText = buildString {
                if (parsed.message.isNotBlank()) append(parsed.message)
                if (parsed.actions.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append(parsed.actions.joinToString(" • ") { "⚙ ${it.tool}" })
                }
            }.ifBlank { callResult.text.take(600) }

            val timelineAdditions = mutableListOf<AgentTimelineItem>()
            if (parsed.message.isNotBlank() || parsed.thought.isNotBlank() || !parsed.isValidJson) {
                timelineAdditions.add(
                    AgentTimelineItem(
                        role = AgentMessageRole.ASSISTANT,
                        title = "${stepRole.shortBadge} • ${callResult.provider.name}",
                        content = buildString {
                            if (parsed.thought.isNotBlank()) {
                                append("💭 ")
                                append(parsed.thought)
                                if (parsed.message.isNotBlank()) append("\n\n")
                            }
                            if (parsed.message.isNotBlank()) append(parsed.message)
                            else if (!parsed.isValidJson) append(callResult.text.take(1500))
                        },
                        providerName = callResult.provider.name,
                        modelName = callResult.provider.model,
                        latencyMs = callResult.latencyMs
                    )
                )
            }

            var updatedPlan = cur.planSteps
            val updatedChangedFiles = cur.changedFiles.toMutableList()
            val toolFeedbackParts = mutableListOf<String>()
            var taskFinished = false
            var finishSummary = ""

            if (parsed.actions.isNotEmpty()) {
                invalidJsonStreak = 0
                for (action in parsed.actions) {
                    if (stopRequested) break
                    val res = toolExecutor.execute(action)
                    if (res.updatedPlan != null) {
                        updatedPlan = res.updatedPlan
                    }
                    if (res.modifiedFileRelPath != null && res.modifiedFileRelPath !in updatedChangedFiles) {
                        updatedChangedFiles.add(res.modifiedFileRelPath)
                    }

                    // Before accepting finish_task, auto-verify syntax of modified files!
                    if (res.isFinished && settings.autoSyntaxCheck && updatedChangedFiles.isNotEmpty()) {
                        val syntaxErrors = toolExecutor.validateModifiedFiles(updatedChangedFiles)
                        if (syntaxErrors.isNotEmpty()) {
                            val errText = syntaxErrors.joinToString("\n")
                            timelineAdditions.add(
                                AgentTimelineItem(
                                    role = AgentMessageRole.TOOL,
                                    title = "Tự kiểm tra cú pháp",
                                    content = "Phát hiện ${syntaxErrors.size} lỗi trước khi hoàn tất — yêu cầu AI sửa ngay:\n$errText",
                                    toolName = "check_syntax",
                                    isError = true
                                )
                            )
                            toolFeedbackParts.add(
                                "AUTO-CHECK FAILED before finish_task! Fix these syntax errors before finishing:\n$errText"
                            )
                            continue
                        }
                    }

                    if (res.isFinished) {
                        taskFinished = true
                        finishSummary = res.finishSummary.orEmpty()
                        updatedPlan = updatedPlan.map {
                            if (it.status == PlanStepStatus.PENDING || it.status == PlanStepStatus.IN_PROGRESS) {
                                it.copy(status = PlanStepStatus.DONE)
                            } else it
                        }
                    }

                    timelineAdditions.add(
                        AgentTimelineItem(
                            role = if (action.tool.equals("update_plan", true)) AgentMessageRole.PLAN else AgentMessageRole.TOOL,
                            title = "${action.tool} • ${res.summary}",
                            content = if (res.ok) res.summary else res.outputForAi.take(600),
                            toolName = action.tool,
                            filePath = res.filePath,
                            diffPreview = res.diffPreview,
                            isError = !res.ok
                        )
                    )
                    toolFeedbackParts.add("[Tool ${action.tool}] ${res.outputForAi.take(5500)}")
                }
            } else {
                invalidJsonStreak++
                if (invalidJsonStreak <= 3) {
                    toolFeedbackParts.add(
                        "REMINDER: Reply ONLY with a single valid JSON object matching the action protocol with 'actions' array. " +
                            "Use tools (list_files, read_file, write_file, replace_in_file, update_plan, check_syntax, run_build) " +
                            "or call finish_task with a complete Vietnamese summary when the task is truly done."
                    )
                } else {
                    // Graceful finish if AI keeps answering directly without tools (e.g., pure Q&A task!)
                    taskFinished = true
                    finishSummary = parsed.message.ifBlank { callResult.text }
                }
            }

            val nextHistory = cur.conversationHistory +
                LlmMessage("assistant", callResult.text.take(8000)) +
                if (!taskFinished) {
                    listOf(LlmMessage("user", toolFeedbackParts.joinToString("\n\n").ifBlank { "Continue." }))
                } else {
                    emptyList()
                }

            val nextSession = cur.copy(
                planSteps = updatedPlan,
                changedFiles = updatedChangedFiles,
                timeline = cur.timeline + timelineAdditions,
                conversationHistory = nextHistory,
                stepCount = cur.stepCount + 1,
                activeProviderName = callResult.provider.name,
                activeModelName = callResult.provider.model,
                status = if (taskFinished) TaskStatus.COMPLETED else TaskStatus.RUNNING,
                cooldownMessage = "",
                updatedAt = System.currentTimeMillis()
            )
            updateAndSave(appContext, nextSession)
            AgentForegroundService.updateNotification(appContext, nextSession)

            if (taskFinished) {
                val finalItem = AgentTimelineItem(
                    role = AgentMessageRole.SYSTEM,
                    title = "✓ Nhiệm vụ đã hoàn thành",
                    content = buildString {
                        append(finishSummary)
                        if (updatedChangedFiles.isNotEmpty()) {
                            append("\n\nTệp đã tạo/chỉnh sửa (${updatedChangedFiles.size}):\n")
                            updatedChangedFiles.forEach { append("• $it\n") }
                        }
                    }.trim()
                )
                updateAndSave(
                    appContext,
                    nextSession.copy(
                        timeline = nextSession.timeline + finalItem,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                _events.tryEmit("Hoàn thành: ${nextSession.title}")
                break
            }

            // Slight pacing gap to keep CPU/battery cool and respect burst limits
            delay(250)
        }
    }

    private suspend fun runParallelCouncilPlanning(
        appContext: Context,
        workspaceDir: File,
        project: IdeProject?,
        goal: String
    ) {
        val configStore = store(appContext)
        val candidates = configStore.loadProviders()
            .filter { it.enabled && it.usableKeys().isNotEmpty() }
            .take(3)
        if (candidates.size < 2) return

        val cur = _session.value ?: return
        updateAndSave(
            appContext,
            cur.copy(
                timeline = cur.timeline + AgentTimelineItem(
                    role = AgentMessageRole.SYSTEM,
                    title = "Hội đồng đa AI (${candidates.size} AI song song)",
                    content = "Đang hỏi ý kiến lập kế hoạch đồng thời từ: ${candidates.joinToString(", ") { it.name }}"
                )
            )
        )

        val fileSummary = workspaceDir.listFiles()?.take(20)?.joinToString(", ") { it.name }.orEmpty()
        val prompt = """
            Nhiệm vụ: $goal
            Dự án: ${project?.name ?: "Tự do"} ($fileSummary)
            Hãy đề xuất kế hoạch triển khai ngắn gọn gồm 3-6 bước, nêu rõ rủi ro và tệp cần chỉnh sửa. Trả lời bằng tiếng Việt.
        """.trimIndent()

        val results = coroutineScope {
            candidates.map { provider ->
                async {
                    val key = provider.usableKeys().firstOrNull() ?: return@async null
                    val res = llmClient.chat(
                        provider = provider,
                        apiKey = key,
                        systemPrompt = "Bạn là chuyên gia kiến trúc phần mềm Android/Fullstack.",
                        messages = listOf(LlmMessage("user", prompt))
                    )
                    when (res) {
                        is LlmCallResult.Success -> {
                            configStore.recordCallSuccess(provider.id, key.id, res.latencyMs)
                            Triple(provider, res.text, res.latencyMs)
                        }
                        is LlmCallResult.Failure -> {
                            configStore.recordCallFailure(provider.id, key.id, res.message, 20)
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        if (results.isNotEmpty()) {
            val latest = _session.value ?: return
            val synthesis = results.joinToString("\n\n---\n\n") { (p, text, ms) ->
                "### ${p.name} (${p.model}, ${ms}ms)\n${text.take(1200)}"
            }
            updateAndSave(
                appContext,
                latest.copy(
                    timeline = latest.timeline + AgentTimelineItem(
                        role = AgentMessageRole.PLAN,
                        title = "Tổng hợp từ Hội đồng (${results.size} AI)",
                        content = synthesis
                    ),
                    conversationHistory = latest.conversationHistory + LlmMessage(
                        "user",
                        "Đây là các đề xuất kế hoạch từ Hội đồng đa AI:\n$synthesis\nHãy tổng hợp thành kế hoạch tốt nhất bằng update_plan rồi bắt đầu thực thi ngay!"
                    )
                )
            )
        }
    }

    private suspend fun runSubagentCall(
        appContext: Context,
        role: AgentRole,
        prompt: String,
        project: IdeProject?,
        workspaceDir: File
    ): String {
        val settings = store(appContext).loadSettings()
        val sys = """
            Bạn là Sub-Agent chuyên trách vai trò: ${role.label} trong hệ thống Antigravity Android IDE.
            Dự án: ${project?.name ?: "Workspace tự do"} (${workspaceDir.name})
            Hãy trả lời ngắn gọn, chính xác, hữu ích cho Agent điều phối chính (ưu tiên tiếng Việt, giữ nguyên code).
        """.trimIndent()
        val res = callWithNeverStopFailover(
            appContext = appContext,
            role = role,
            systemPrompt = sys,
            messages = listOf(LlmMessage("user", prompt)),
            settings = settings
        )
        return res?.text ?: "(Sub-agent đã dừng)"
    }

    /**
     * Core Anti-Stop engine: rotates across ALL keys and ALL enabled providers,
     * applies smart cooldowns, retries transient failures with backoff,
     * and optionally WAITS until the earliest key exits cooldown instead of stopping.
     */
    private suspend fun callWithNeverStopFailover(
        appContext: Context,
        role: AgentRole,
        systemPrompt: String,
        messages: List<LlmMessage>,
        settings: AiEngineSettings
    ): LlmCallResult.Success? {
        val configStore = store(appContext)
        var attemptsInRound = 0
        var lastUsedProviderId: String? = null

        while (!stopRequested) {
            while (paused && !stopRequested) delay(400)
            if (stopRequested) return null

            val allEnabled = configStore.loadProviders()
                .filter { it.enabled && it.hasAnyConfiguredKey() }
            if (allEnabled.isEmpty()) {
                _session.value?.let { cur ->
                    updateAndSave(
                        appContext,
                        cur.copy(
                            status = TaskStatus.FAILED,
                            timeline = cur.timeline + AgentTimelineItem(
                                role = AgentMessageRole.SYSTEM,
                                title = "Không còn nguồn AI nào đang bật",
                                content = "Vui lòng bật hoặc thêm nguồn API trong 'Nguồn API & Đa AI'.",
                                isError = true
                            )
                        )
                    )
                }
                return null
            }

            val orderedCandidates = buildCandidateQueue(allEnabled, role, settings.routingStrategy)
            val readyCandidates = orderedCandidates.filter { (p, k) -> k.isReady() && (p.allowEmptyKey || k.apiKey.isNotBlank()) }

            if (readyCandidates.isEmpty()) {
                if (!settings.infiniteWaitOnAllCooldown) {
                    _session.value?.let { cur ->
                        updateAndSave(
                            appContext,
                            cur.copy(
                                status = TaskStatus.PAUSED,
                                cooldownMessage = "Tất cả API đang nghỉ giới hạn. Nhấn Tiếp tục sau."
                            )
                        )
                    }
                    return null
                }

                // Wait for shortest cooldown and auto-resume!
                val minWait = allEnabled.minOfOrNull { it.minCooldownRemainingSec() }?.coerceAtLeast(3L) ?: 10L
                val cappedWait = minWait.coerceAtMost(90L)
                for (secLeft in cappedWait downTo 1) {
                    if (stopRequested) return null
                    while (paused && !stopRequested) delay(400)
                    _session.value?.let { cur ->
                        val msg = "Tất cả nguồn AI đang nghỉ giới hạn (429/lỗi) — tự tiếp tục sau ${secLeft}s…"
                        _session.value = cur.copy(
                            status = TaskStatus.WAITING_COOLDOWN,
                            cooldownMessage = msg
                        )
                        if (secLeft % 5 == 0L || secLeft == cappedWait) {
                            AgentForegroundService.updateNotification(appContext, _session.value)
                        }
                    }
                    delay(1000)
                }
                continue
            }

            for ((provider, key) in readyCandidates) {
                if (stopRequested) return null
                while (paused && !stopRequested) delay(400)
                if (stopRequested) return null

                // Indicate active provider
                _session.value?.let { cur ->
                    val isSwitch = lastUsedProviderId != null && lastUsedProviderId != provider.id
                    _session.value = cur.copy(
                        activeProviderName = provider.name,
                        activeModelName = provider.model,
                        activeRole = role,
                        cooldownMessage = ""
                    )
                    if (isSwitch) {
                        AgentForegroundService.updateNotification(appContext, _session.value)
                    }
                }

                val maxRetries = settings.maxRetriesPerKey.coerceIn(0, 4)
                var retryIdx = 0
                while (retryIdx <= maxRetries && !stopRequested) {
                    attemptsInRound++
                    val result = llmClient.chat(provider, key, systemPrompt, messages)
                    when (result) {
                        is LlmCallResult.Success -> {
                            configStore.recordCallSuccess(provider.id, key.id, result.latencyMs)
                            return result
                        }
                        is LlmCallResult.Failure -> {
                            lastUsedProviderId = provider.id
                            val shouldRetrySameKey = result.kind in setOf(
                                LlmErrorKind.NETWORK,
                                LlmErrorKind.SERVER_ERROR,
                                LlmErrorKind.TIMEOUT,
                                LlmErrorKind.EMPTY_RESPONSE
                            ) && retryIdx < maxRetries

                            if (shouldRetrySameKey) {
                                retryIdx++
                                _session.value?.let { cur ->
                                    updateAndSave(
                                        appContext,
                                        cur.copy(
                                            retryCount = cur.retryCount + 1,
                                            cooldownMessage = "Thử lại ${provider.name} ($retryIdx/$maxRetries)…"
                                        )
                                    )
                                }
                                delay(1200L * retryIdx)
                                continue
                            }

                            // Put failing key on smart cooldown and FAILOVER immediately!
                            val cooldownSec = when (result.kind) {
                                LlmErrorKind.RATE_LIMIT -> result.retryAfterSec?.coerceIn(5, 600) ?: settings.rateLimitCooldownSec.toLong()
                                LlmErrorKind.QUOTA_EXHAUSTED -> 300L
                                LlmErrorKind.AUTH_INVALID -> 600L
                                LlmErrorKind.MODEL_NOT_FOUND -> 600L
                                LlmErrorKind.BAD_REQUEST -> 30L
                                else -> settings.errorCooldownSec.toLong()
                            }
                            configStore.recordCallFailure(provider.id, key.id, result.message, cooldownSec)

                            val nextTarget = readyCandidates
                                .firstOrNull { (np, nk) -> !(np.id == provider.id && nk.id == key.id) }
                                ?.let { (np, nk) -> "${np.name} (${nk.label})" }
                                ?: "chờ hồi quota"

                            _session.value?.let { cur ->
                                updateAndSave(
                                    appContext,
                                    cur.copy(
                                        failoverCount = cur.failoverCount + 1,
                                        timeline = cur.timeline + AgentTimelineItem(
                                            role = AgentMessageRole.FAILOVER,
                                            title = "↻ Tự chuyển dự phòng (${result.kind.name})",
                                            content = "${provider.name} [${key.label}] lỗi: ${result.message.take(140)}\n→ Nghỉ ${cooldownSec}s, chuyển sang $nextTarget",
                                            providerName = provider.name,
                                            modelName = provider.model,
                                            isError = true
                                        )
                                    )
                                )
                            }
                            break
                        }
                    }
                }
            }

            if (attemptsInRound >= 50 && !settings.infiniteWaitOnAllCooldown) {
                return null
            }
            delay(800)
        }
        return null
    }

    private fun buildCandidateQueue(
        enabledProviders: List<AiProviderConfig>,
        role: AgentRole,
        strategy: RoutingStrategy
    ): List<Pair<AiProviderConfig, ApiKeyEntry>> {
        val sortedProviders = when (strategy) {
            RoutingStrategy.ROLE_SPECIALIZED, RoutingStrategy.PARALLEL_COUNCIL -> {
                val matched = enabledProviders.filter { it.supportsRole(role) }.sortedBy { it.priority }
                val others = enabledProviders.filterNot { it.supportsRole(role) }.sortedBy { it.priority }
                matched + others
            }
            RoutingStrategy.FAILOVER_CHAIN -> {
                enabledProviders.sortedBy { it.priority }
            }
            RoutingStrategy.ROUND_ROBIN -> {
                val sorted = enabledProviders.sortedBy { it.priority }
                if (sorted.size <= 1) sorted
                else {
                    val shift = Math.floorMod(roundRobinCursor.getAndIncrement(), sorted.size)
                    sorted.drop(shift) + sorted.take(shift)
                }
            }
        }

        val pairs = mutableListOf<Pair<AiProviderConfig, ApiKeyEntry>>()
        for (p in sortedProviders) {
            val keys = p.effectiveKeys().filter { it.enabled && (p.allowEmptyKey || it.apiKey.isNotBlank()) }
            for (k in keys) {
                pairs.add(p to k)
            }
        }
        return pairs
    }

    private fun determineRoleForStep(session: AgentTaskSession): AgentRole {
        if (session.planSteps.isEmpty()) return AgentRole.PLANNER
        val activeStep = session.planSteps.firstOrNull { it.status == PlanStepStatus.IN_PROGRESS }
            ?: session.planSteps.firstOrNull { it.status == PlanStepStatus.PENDING }
        if (activeStep != null && activeStep.assignedRole != AgentRole.ANY) {
            return activeStep.assignedRole
        }
        val allDone = session.planSteps.all { it.status == PlanStepStatus.DONE || it.status == PlanStepStatus.SKIPPED }
        return if (allDone) AgentRole.REVIEWER else AgentRole.CODER
    }

    private fun buildSystemPrompt(
        project: IdeProject?,
        workspaceDir: File,
        session: AgentTaskSession,
        role: AgentRole
    ): String {
        val planText = if (session.planSteps.isEmpty()) {
            "(Chưa có kế hoạch — hãy tạo kế hoạch trước bằng update_plan)"
        } else {
            session.planSteps.mapIndexed { i, s -> "${i + 1}. [${s.status.name}] ${s.title}" }.joinToString("\n")
        }
        val changedText = if (session.changedFiles.isEmpty()) "(chưa có)" else session.changedFiles.joinToString(", ")

        return """
Bạn là **Antigravity AI Agent** chạy trực tiếp trên Android IDE (${project?.name ?: "Workspace tự do"}).
Vai trò hiện tại: ${role.label} (${role.shortBadge}).
Mục tiêu chính:
${session.goal}

Thông tin workspace:
- Loại dự án: ${project?.type?.displayName ?: "General / Web / Code Workspace"}
- Package: ${project?.packageName ?: "N/A"}
- Thư mục gốc: ${workspaceDir.name}
- Tệp đã chỉnh sửa: $changedText
- Kế hoạch hiện tại:
$planText

QUY TẮC BẮT BUỘC:
1. Trả lời DUY NHẤT bằng MỘT đối tượng JSON hợp lệ (không bọc text thừa bên ngoài).
2. Khi mới bắt đầu, hãy dùng `list_files` để hiểu dự án và `update_plan` để lập checklist các bước cụ thể.
3. Hoàn thành từng bước một cách chắc chắn, kiểm tra file trước khi sửa, sau khi sửa dùng `check_syntax` (hoặc `run_build` nếu dự án hỗ trợ).
4. Bạn có thể gọi `delegate_subagent` để nhờ AI chuyên biệt khác (PLANNER / CODER / REVIEWER) phân tích hoặc review code.
5. Không dừng giữa chừng! Chỉ gọi `finish_task` khi mọi yêu cầu đã thực sự hoàn tất và kiểm tra sạch lỗi.
6. Giao tiếp trường `message` và `summary` bằng tiếng Việt rõ ràng, súc tích.

CẤU TRÚC JSON PHẢN HỒI:
{
  "thought": "Suy nghĩ ngắn gọn",
  "message": "Giải thích ngắn cho người dùng (tiếng Việt)",
  "actions": [
    { "tool": "TEN_CONG_CU", "args": { ... } }
  ]
}

DANH SÁCH CÔNG CỤ (`tool`):
- `update_plan`: {"steps": [{"title": "...", "status": "PENDING|IN_PROGRESS|DONE|FAILED|SKIPPED", "role": "PLANNER|CODER|REVIEWER|ANY"}]}
- `list_files`: {"path": "", "max_depth": 6}
- `read_file`: {"path": "relative/path", "start_line": 1, "end_line": 250}
- `write_file`: {"path": "relative/path", "content": "full file content"}
- `replace_in_file`: {"path": "relative/path", "target": "exact old code", "replacement": "new code", "replace_all": false}
- `search_code`: {"query": "search text"}
- `delete_file`: {"path": "relative/path"}
- `check_syntax`: {"path": ""}  (rỗng = kiểm tra toàn bộ xml/json/java/kt/js)
- `run_build`: {}  (biên dịch APK offline nếu sẵn sàng hoặc kiểm tra cú pháp)
- `delegate_subagent`: {"role": "PLANNER|CODER|REVIEWER", "prompt": "..."}
- `finish_task`: {"summary": "Tổng kết chi tiết kết quả bằng tiếng Việt"}
        """.trimIndent()
    }

    private fun compactHistory(history: List<LlmMessage>, maxMessages: Int): List<LlmMessage> {
        val limit = maxMessages.coerceIn(8, 60)
        if (history.size <= limit) return history
        val head = history.take(2)
        val tail = history.takeLast(limit - 3)
        val summaryStub = LlmMessage(
            "user",
            "[Đã rút gọn ${history.size - head.size - tail.size} lượt trao đổi trước để tối ưu context. Tiếp tục dựa theo kế hoạch & tệp hiện có trong workspace.]"
        )
        return head + summaryStub + tail
    }

    private fun updateAndSave(context: Context, updated: AgentTaskSession) {
        val stamped = updated.copy(updatedAt = System.currentTimeMillis())
        _session.value = stamped
        store(context).saveSession(stamped)
    }

    fun newSessionId(): String = UUID.randomUUID().toString().take(10)
}
