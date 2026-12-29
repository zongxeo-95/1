package com.droidforge.ide.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.droidforge.ide.R
import com.droidforge.ide.ai.AgentMessageRole
import com.droidforge.ide.ai.AgentTaskSession
import com.droidforge.ide.ai.AgentTimelineItem
import com.droidforge.ide.ai.AiConfigStore
import com.droidforge.ide.ai.AntigravityAgentEngine
import com.droidforge.ide.ai.PlanStep
import com.droidforge.ide.ai.PlanStepStatus
import com.droidforge.ide.ai.RoutingStrategy
import com.droidforge.ide.ai.TaskStatus
import com.droidforge.ide.data.ProjectRepository
import com.droidforge.ide.databinding.ActivityAgentBinding
import com.droidforge.ide.databinding.ItemAgentTimelineBinding
import com.droidforge.ide.databinding.ItemPlanStepBinding
import com.droidforge.ide.model.IdeProject
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class AgentActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAgentBinding
    private lateinit var store: AiConfigStore
    private var project: IdeProject? = null
    private var planExpanded = true
    private var lastTimelineCount = 0

    private lateinit var planAdapter: PlanAdapter
    private lateinit var timelineAdapter: TimelineAdapter

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* non-blocking: foreground service works regardless */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAgentBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.droidforge.ide.util.InsetsHelper.applySystemBarsAndIme(this, binding.root)

        store = AiConfigStore(this)
        val projectId = intent.getStringExtra(EXTRA_PROJECT_ID)
        project = projectId?.let { ProjectRepository().getProjectById(it) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setupViews()
        AntigravityAgentEngine.attachOrCreateSession(
            projectId = project?.id,
            projectName = project?.name,
            forceNew = false,
            context = this
        )
        observeEngine()
    }

    override fun onResume() {
        super.onResume()
        refreshPoolHeader()
    }

    private fun setupViews() {
        binding.tvWorkspaceBadge.text = project?.let { "Dự án: ${it.name} (${it.type.shortBadge})" }
            ?: "Workspace tự do (có thể tạo tệp & chạy đa AI)"

        planAdapter = PlanAdapter()
        binding.rvPlanSteps.layoutManager = LinearLayoutManager(this)
        binding.rvPlanSteps.adapter = planAdapter

        timelineAdapter = TimelineAdapter()
        binding.rvTimeline.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        binding.rvTimeline.adapter = timelineAdapter

        binding.btnBack.setOnClickListener { finish() }
        binding.chipProviders.setOnClickListener { startActivity(Intent(this, AiProvidersActivity::class.java)) }
        binding.btnSetupApisEmpty.setOnClickListener { startActivity(Intent(this, AiProvidersActivity::class.java)) }
        binding.btnSessions.setOnClickListener { showSessionsDialog() }
        binding.btnNewSession.setOnClickListener {
            if (AntigravityAgentEngine.isRunning()) {
                AntigravityAgentEngine.stop(this)
            }
            AntigravityAgentEngine.attachOrCreateSession(
                projectId = project?.id,
                projectName = project?.name,
                forceNew = true,
                context = this
            )
            lastTimelineCount = 0
        }

        binding.planHeader.setOnClickListener {
            planExpanded = !planExpanded
            binding.rvPlanSteps.visibility = if (planExpanded) View.VISIBLE else View.GONE
            binding.tvPlanToggle.text = if (planExpanded) "▼" else "▲"
        }

        binding.btnPauseResume.setOnClickListener {
            val s = AntigravityAgentEngine.session.value ?: return@setOnClickListener
            if (s.status == TaskStatus.PAUSED || s.status == TaskStatus.STOPPED || s.status == TaskStatus.FAILED) {
                AntigravityAgentEngine.resumeSession(this, project)
            } else {
                AntigravityAgentEngine.pause(this)
            }
        }

        binding.btnStop.setOnClickListener {
            AntigravityAgentEngine.stop(this)
        }

        binding.tvResumeHint.setOnClickListener {
            AntigravityAgentEngine.resumeSession(this, project)
        }

        binding.tvStrategyBadge.setOnClickListener { cycleStrategy() }

        binding.btnSend.setOnClickListener { submitPrompt() }
    }

    private fun submitPrompt() {
        val text = binding.etPrompt.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return

        val snap = store.getPoolSnapshot()
        if (snap.enabledProviders == 0) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Chưa có nguồn API AI")
                .setMessage("Hãy thêm ít nhất 1 nguồn AI (Gemini, OpenRouter, Groq, OpenAI, Claude, DeepSeek, Ollama…) để bắt đầu.")
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton("Mở Nguồn API") { _, _ ->
                    startActivity(Intent(this, AiProvidersActivity::class.java))
                }
                .show()
            return
        }

        binding.etPrompt.setText("")
        AntigravityAgentEngine.startNewTask(this, project, text)
    }

    private fun cycleStrategy() {
        val all = RoutingStrategy.entries
        val cur = store.loadSettings()
        val next = all[(all.indexOf(cur.routingStrategy) + 1) % all.size]
        store.saveSettings(cur.copy(routingStrategy = next))
        refreshPoolHeader()
        Toast.makeText(this, "Chiến lược: ${next.label}", Toast.LENGTH_SHORT).show()
    }

    private fun refreshPoolHeader() {
        val snap = store.getPoolSnapshot()
        binding.chipProviders.text = if (snap.cooldownKeys > 0) {
            "${snap.readyKeys}/${snap.totalKeys} AI"
        } else {
            "${snap.enabledProviders} AI (${snap.totalKeys}k)"
        }
        val strat = store.loadSettings().routingStrategy
        binding.tvStrategyBadge.text = "Chiến lược: ${strat.label}"
    }

    private fun observeEngine() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AntigravityAgentEngine.session.collect { session ->
                        if (session != null) renderSession(session)
                    }
                }
                launch {
                    AntigravityAgentEngine.events.collect { msg ->
                        Toast.makeText(this@AgentActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun renderSession(s: AgentTaskSession) {
        binding.tvSessionTitle.text = s.title
        refreshPoolHeader()

        val statusDot = when (s.status) {
            TaskStatus.RUNNING, TaskStatus.PLANNING -> "●"
            TaskStatus.WAITING_COOLDOWN -> "◐"
            TaskStatus.COMPLETED -> "✓"
            TaskStatus.FAILED -> "✗"
            TaskStatus.PAUSED -> "❚❚"
            else -> "○"
        }
        val activeModel = if (s.activeProviderName.isNotBlank()) " • ${s.activeProviderName}" else ""
        binding.tvActiveStatus.text = "$statusDot ${s.status.label} • Bước ${s.stepCount}$activeModel"

        val statusColor = when (s.status) {
            TaskStatus.RUNNING, TaskStatus.PLANNING -> R.color.ide_info
            TaskStatus.WAITING_COOLDOWN, TaskStatus.PAUSED -> R.color.ide_warning
            TaskStatus.COMPLETED -> R.color.ide_success
            TaskStatus.FAILED -> R.color.ide_error
            else -> R.color.ide_text_secondary
        }
        binding.tvActiveStatus.setTextColor(ContextCompat.getColor(this, statusColor))

        binding.tvFailoverBadge.visibility = if (s.failoverCount > 0 || s.retryCount > 0) View.VISIBLE else View.GONE
        binding.tvFailoverBadge.text = "↻ ${s.failoverCount}" + if (s.retryCount > 0) " • retry ${s.retryCount}" else ""

        val isActive = s.status in setOf(TaskStatus.RUNNING, TaskStatus.PLANNING, TaskStatus.WAITING_COOLDOWN)
        val canResume = s.goal.isNotBlank() && s.status in setOf(TaskStatus.PAUSED, TaskStatus.STOPPED, TaskStatus.FAILED)

        binding.btnPauseResume.visibility = if (isActive || canResume) View.VISIBLE else View.GONE
        binding.btnPauseResume.setImageResource(if (isActive) R.drawable.ic_pause else R.drawable.ic_play)
        binding.btnStop.visibility = if (isActive) View.VISIBLE else View.GONE
        binding.tvResumeHint.visibility = if (canResume) View.VISIBLE else View.GONE

        binding.tvCooldownBanner.visibility = if (s.cooldownMessage.isNotBlank()) View.VISIBLE else View.GONE
        binding.tvCooldownBanner.text = s.cooldownMessage

        // Plan checklist
        if (s.planSteps.isNotEmpty()) {
            val doneCount = s.planSteps.count { it.status == PlanStepStatus.DONE }
            binding.cardPlan.visibility = View.VISIBLE
            binding.tvPlanTitle.text = "Kế hoạch thực thi ($doneCount/${s.planSteps.size})"
            planAdapter.submit(s.planSteps)
        } else {
            binding.cardPlan.visibility = View.GONE
        }

        // Changed files bar
        if (s.changedFiles.isNotEmpty()) {
            binding.changedFilesScroll.visibility = View.VISIBLE
            binding.changedFilesBar.removeAllViews()
            s.changedFiles.forEach { rel ->
                val chip = TextView(this).apply {
                    text = "📄 ${rel.substringAfterLast('/')}"
                    textSize = 10f
                    setTextColor(ContextCompat.getColor(context, R.color.ide_success))
                    setBackgroundColor(ContextCompat.getColor(context, R.color.ide_secondary_container))
                    setPadding(16, 6, 16, 6)
                    val lp = ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { rightMargin = 8 }
                    layoutParams = lp
                    setOnClickListener {
                        if (project != null) {
                            Toast.makeText(context, "Đã lưu: $rel (mở lại Editor để xem)", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Tệp workspace: $rel", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                binding.changedFilesBar.addView(chip)
            }
        } else {
            binding.changedFilesScroll.visibility = View.GONE
        }

        // Timeline
        binding.emptyTimeline.visibility = if (s.timeline.isEmpty()) View.VISIBLE else View.GONE
        timelineAdapter.submit(s.timeline)
        if (s.timeline.size > lastTimelineCount) {
            binding.rvTimeline.scrollToPosition((s.timeline.size - 1).coerceAtLeast(0))
            lastTimelineCount = s.timeline.size
        }
    }

    private fun showSessionsDialog() {
        val sessions = store.listSessions(projectId = null)
        if (sessions.isEmpty()) {
            Toast.makeText(this, "Chưa có phiên nào được lưu.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = sessions.map {
            "${it.title}\n${it.status.label} • Bước ${it.stepCount} • ${it.changedFiles.size} tệp" +
                (it.projectName?.let { n -> " • $n" } ?: "")
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle("Lịch sử phiên & Checkpoint")
            .setItems(labels) { _, idx ->
                val chosen = sessions[idx]
                if (AntigravityAgentEngine.isRunning()) {
                    AntigravityAgentEngine.stop(this)
                }
                project = chosen.projectId?.let { ProjectRepository().getProjectById(it) }
                AntigravityAgentEngine.loadSessionIntoView(chosen.id, this)
                lastTimelineCount = 0
                binding.tvWorkspaceBadge.text = project?.let { "Dự án: ${it.name} (${it.type.shortBadge})" }
                    ?: "Workspace tự do"
            }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private class PlanAdapter : RecyclerView.Adapter<PlanAdapter.VH>() {
        private var steps: List<PlanStep> = emptyList()
        fun submit(newSteps: List<PlanStep>) { steps = newSteps; notifyDataSetChanged() }

        class VH(val binding: ItemPlanStepBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemPlanStepBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = steps[position]
            val b = holder.binding
            val ctx = b.root.context
            b.tvStepTitle.text = s.title
            b.tvStepRole.text = s.assignedRole.shortBadge
            when (s.status) {
                PlanStepStatus.DONE -> {
                    b.tvStepIcon.text = "✓"
                    b.tvStepIcon.setTextColor(ContextCompat.getColor(ctx, R.color.ide_success))
                }
                PlanStepStatus.IN_PROGRESS -> {
                    b.tvStepIcon.text = "●"
                    b.tvStepIcon.setTextColor(ContextCompat.getColor(ctx, R.color.ide_info))
                }
                PlanStepStatus.FAILED -> {
                    b.tvStepIcon.text = "✗"
                    b.tvStepIcon.setTextColor(ContextCompat.getColor(ctx, R.color.ide_error))
                }
                PlanStepStatus.SKIPPED -> {
                    b.tvStepIcon.text = "–"
                    b.tvStepIcon.setTextColor(ContextCompat.getColor(ctx, R.color.ide_text_muted))
                }
                PlanStepStatus.PENDING -> {
                    b.tvStepIcon.text = "○"
                    b.tvStepIcon.setTextColor(ContextCompat.getColor(ctx, R.color.ide_text_muted))
                }
            }
        }

        override fun getItemCount(): Int = steps.size
    }

    private class TimelineAdapter : RecyclerView.Adapter<TimelineAdapter.VH>() {
        private var items: List<AgentTimelineItem> = emptyList()
        fun submit(newItems: List<AgentTimelineItem>) { items = newItems; notifyDataSetChanged() }

        class VH(val binding: ItemAgentTimelineBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemAgentTimelineBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val b = holder.binding
            val ctx = b.root.context

            b.tvItemTitle.text = item.title.ifBlank { item.role.name }
            b.tvItemContent.text = item.content

            val metaParts = mutableListOf<String>()
            if (item.modelName.isNotBlank()) metaParts.add(item.modelName.take(20))
            if (item.latencyMs > 0) metaParts.add("${item.latencyMs}ms")
            b.tvItemMeta.text = metaParts.joinToString(" • ")

            when (item.role) {
                AgentMessageRole.USER -> {
                    b.cardItem.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.ide_primary_container))
                    b.cardItem.strokeColor = Color.parseColor("#2E5490")
                    b.tvItemTitle.setTextColor(ContextCompat.getColor(ctx, R.color.ide_on_primary_container))
                }
                AgentMessageRole.FAILOVER -> {
                    b.cardItem.setCardBackgroundColor(Color.parseColor("#2E2208"))
                    b.cardItem.strokeColor = ContextCompat.getColor(ctx, R.color.ide_warning)
                    b.tvItemTitle.setTextColor(ContextCompat.getColor(ctx, R.color.ide_warning))
                }
                AgentMessageRole.TOOL -> {
                    b.cardItem.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.ide_surface_variant))
                    b.cardItem.strokeColor = ContextCompat.getColor(
                        ctx,
                        if (item.isError) R.color.ide_error else R.color.ide_border
                    )
                    b.tvItemTitle.setTextColor(
                        ContextCompat.getColor(ctx, if (item.isError) R.color.ide_error else R.color.ide_info)
                    )
                }
                AgentMessageRole.PLAN -> {
                    b.cardItem.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.ide_tertiary_container))
                    b.cardItem.strokeColor = ContextCompat.getColor(ctx, R.color.ide_tertiary)
                    b.tvItemTitle.setTextColor(ContextCompat.getColor(ctx, R.color.ide_tertiary))
                }
                AgentMessageRole.SYSTEM -> {
                    b.cardItem.setCardBackgroundColor(
                        ContextCompat.getColor(ctx, if (item.isError) R.color.ide_surface else R.color.ide_secondary_container)
                    )
                    b.cardItem.strokeColor = ContextCompat.getColor(
                        ctx,
                        if (item.isError) R.color.ide_error else R.color.ide_secondary
                    )
                    b.tvItemTitle.setTextColor(
                        ContextCompat.getColor(ctx, if (item.isError) R.color.ide_error else R.color.ide_success)
                    )
                }
                AgentMessageRole.ASSISTANT -> {
                    b.cardItem.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.ide_surface))
                    b.cardItem.strokeColor = ContextCompat.getColor(ctx, R.color.ide_border)
                    b.tvItemTitle.setTextColor(ContextCompat.getColor(ctx, R.color.ide_primary))
                }
            }

            if (!item.diffPreview.isNullOrBlank()) {
                b.tvDiffPreview.visibility = View.VISIBLE
                b.tvDiffPreview.text = item.diffPreview
            } else {
                b.tvDiffPreview.visibility = View.GONE
            }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        const val EXTRA_PROJECT_ID = "extra_project_id"
    }
}
