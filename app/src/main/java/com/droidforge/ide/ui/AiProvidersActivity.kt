package com.droidforge.ide.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.droidforge.ide.R
import com.droidforge.ide.ai.AgentRole
import com.droidforge.ide.ai.AiConfigStore
import com.droidforge.ide.ai.AiEngineSettings
import com.droidforge.ide.ai.AiProviderConfig
import com.droidforge.ide.ai.ApiKeyEntry
import com.droidforge.ide.ai.LlmCallResult
import com.droidforge.ide.ai.MultiProviderLlmClient
import com.droidforge.ide.ai.ProviderPreset
import com.droidforge.ide.ai.ProviderPresets
import com.droidforge.ide.ai.ProviderProtocol
import com.droidforge.ide.ai.RoutingStrategy
import com.droidforge.ide.databinding.ActivityAiProvidersBinding
import com.droidforge.ide.databinding.DialogAiProviderBinding
import com.droidforge.ide.databinding.ItemAiProviderBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class AiProvidersActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAiProvidersBinding
    private lateinit var store: AiConfigStore
    private val llmClient = MultiProviderLlmClient()
    private lateinit var adapter: ProviderAdapter
    private var providers: List<AiProviderConfig> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAiProvidersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.droidforge.ide.util.InsetsHelper.applySystemBarsAndIme(this, binding.root)

        store = AiConfigStore(this)
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = ProviderAdapter(
            onToggle = { p, enabled ->
                store.upsertProvider(p.copy(enabled = enabled))
                refreshAll()
            },
            onMove = { p, delta ->
                store.moveProvider(p.id, delta)
                refreshAll()
            },
            onTest = { p -> testProviderKeys(p) },
            onEdit = { p -> showAddEditDialog(preset = ProviderPresets.byId(p.presetId), existing = p) },
            onDelete = { p ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Xóa nguồn AI?")
                    .setMessage("Xóa '${p.name}' khỏi danh sách failover?")
                    .setNegativeButton(R.string.action_cancel, null)
                    .setPositiveButton(R.string.action_delete) { _, _ ->
                        store.deleteProvider(p.id)
                        refreshAll()
                    }
                    .show()
            }
        )
        binding.rvProviders.layoutManager = LinearLayoutManager(this)
        binding.rvProviders.adapter = adapter

        bindSettings()
        bindActions()
        refreshAll()
    }

    private fun bindSettings() {
        val s = store.loadSettings()
        when (s.routingStrategy) {
            RoutingStrategy.ROLE_SPECIALIZED -> binding.chipRoleSpecialized.isChecked = true
            RoutingStrategy.FAILOVER_CHAIN -> binding.chipFailoverChain.isChecked = true
            RoutingStrategy.ROUND_ROBIN -> binding.chipRoundRobin.isChecked = true
            RoutingStrategy.PARALLEL_COUNCIL -> binding.chipParallelCouncil.isChecked = true
        }
        binding.tvRoutingDesc.text = s.routingStrategy.description
        binding.swInfiniteWait.isChecked = s.infiniteWaitOnAllCooldown
        binding.swAutoSyntax.isChecked = s.autoSyntaxCheck
        binding.swForeground.isChecked = s.runInForegroundService
        binding.sliderMaxSteps.value = s.maxAgentSteps.coerceIn(10, 120).toFloat()
        binding.tvMaxStepsLabel.text = "Giới hạn bước/lượt: ${s.maxAgentSteps}"

        fun saveCurrent(transform: (AiEngineSettings) -> AiEngineSettings) {
            val next = transform(store.loadSettings())
            store.saveSettings(next)
            binding.tvRoutingDesc.text = next.routingStrategy.description
        }

        binding.cgRouting.setOnCheckedStateChangeListener { _, checkedIds ->
            val strat = when (checkedIds.firstOrNull()) {
                R.id.chipFailoverChain -> RoutingStrategy.FAILOVER_CHAIN
                R.id.chipRoundRobin -> RoutingStrategy.ROUND_ROBIN
                R.id.chipParallelCouncil -> RoutingStrategy.PARALLEL_COUNCIL
                else -> RoutingStrategy.ROLE_SPECIALIZED
            }
            saveCurrent { it.copy(routingStrategy = strat) }
        }
        binding.swInfiniteWait.setOnCheckedChangeListener { _, c -> saveCurrent { it.copy(infiniteWaitOnAllCooldown = c) } }
        binding.swAutoSyntax.setOnCheckedChangeListener { _, c -> saveCurrent { it.copy(autoSyntaxCheck = c) } }
        binding.swForeground.setOnCheckedChangeListener { _, c -> saveCurrent { it.copy(runInForegroundService = c) } }
        binding.sliderMaxSteps.addOnChangeListener { _, value, _ ->
            val steps = value.toInt()
            binding.tvMaxStepsLabel.text = "Giới hạn bước/lượt: $steps"
            saveCurrent { it.copy(maxAgentSteps = steps) }
        }
    }

    private fun bindActions() {
        binding.fabAddProvider.setOnClickListener { showPresetPicker() }
        binding.btnResetCooldowns.setOnClickListener {
            store.resetAllCooldowns()
            Toast.makeText(this, "Đã đặt lại cooldown cho tất cả nguồn AI", Toast.LENGTH_SHORT).show()
            refreshAll()
        }
        binding.btnExportJson.setOnClickListener {
            val json = store.exportProvidersJson()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Antigravity AI Providers", json))
            Toast.makeText(this, "Đã sao chép JSON (${providers.size} nguồn) vào Clipboard", Toast.LENGTH_SHORT).show()
        }
        binding.btnImportJson.setOnClickListener { showImportJsonDialog() }
    }

    private fun refreshAll() {
        providers = store.loadProviders()
        adapter.submit(providers)
        binding.emptyProviders.visibility = if (providers.isEmpty()) View.VISIBLE else View.GONE

        val snap = store.getPoolSnapshot()
        binding.tvPoolSummary.text = buildString {
            append("${snap.enabledProviders}/${snap.totalProviders} nguồn đang bật • ")
            append("${snap.readyKeys}/${snap.totalKeys} key sẵn sàng")
            if (snap.cooldownKeys > 0) {
                append(" • ${snap.cooldownKeys} đang nghỉ (${snap.minCooldownSec}s)")
            }
        }
    }

    private fun showPresetPicker() {
        val presets = ProviderPresets.all
        val labels = presets.map { "${it.displayName}  [${it.protocol.badge}]\n${it.description}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Chọn nguồn AI để thêm")
            .setItems(labels) { _, which ->
                showAddEditDialog(preset = presets[which], existing = null)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showAddEditDialog(preset: ProviderPreset, existing: AiProviderConfig?) {
        val d = DialogAiProviderBinding.inflate(layoutInflater)
        d.etName.setText(existing?.name ?: preset.displayName)
        d.etBaseUrl.setText(existing?.baseUrl ?: preset.baseUrl)
        d.etModel.setText(existing?.model ?: preset.defaultModel)
        d.etMaxTokens.setText((existing?.maxTokens ?: 4096).toString())
        d.etTimeout.setText((existing?.timeoutSeconds ?: 90).toString())
        d.cbAllowEmptyKey.isChecked = existing?.allowEmptyKey ?: preset.allowEmptyKey

        when (existing?.protocol ?: preset.protocol) {
            ProviderProtocol.OPENAI_COMPAT -> d.rbOpenAi.isChecked = true
            ProviderProtocol.GEMINI_NATIVE -> d.rbGemini.isChecked = true
            ProviderProtocol.ANTHROPIC -> d.rbAnthropic.isChecked = true
        }

        val existingKeysText = existing?.apiKeys?.joinToString("\n") { it.apiKey }.orEmpty()
        d.etApiKeys.setText(existingKeysText)

        val roles = existing?.roles ?: preset.defaultRoles
        d.cbRoleAny.isChecked = AgentRole.ANY in roles
        d.cbRolePlan.isChecked = AgentRole.PLANNER in roles
        d.cbRoleCode.isChecked = AgentRole.CODER in roles
        d.cbRoleReview.isChecked = AgentRole.REVIEWER in roles
        d.cbRoleOrch.isChecked = AgentRole.ORCHESTRATOR in roles

        d.btnPickModel.setOnClickListener {
            val models = preset.suggestedModels
            if (models.isEmpty()) {
                Toast.makeText(this, "Nhập trực tiếp tên model cho nguồn tùy chỉnh.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("Gợi ý model • ${preset.displayName}")
                .setItems(models.toTypedArray()) { _, idx ->
                    d.etModel.setText(models[idx])
                }
                .show()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Thêm ${preset.displayName}" else "Sửa ${existing.name}")
            .setView(d.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton("Lưu") { _, _ ->
                val name = d.etName.text?.toString()?.trim().orEmpty()
                val baseUrl = d.etBaseUrl.text?.toString()?.trim().orEmpty()
                val model = d.etModel.text?.toString()?.trim().orEmpty()
                if (name.isBlank() || baseUrl.isBlank() || model.isBlank()) {
                    Toast.makeText(this, "Vui lòng điền đủ Tên, Base URL và Model", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val protocol = when (d.rgProtocol.checkedRadioButtonId) {
                    R.id.rbGemini -> ProviderProtocol.GEMINI_NATIVE
                    R.id.rbAnthropic -> ProviderProtocol.ANTHROPIC
                    else -> ProviderProtocol.OPENAI_COMPAT
                }
                val allowEmpty = d.cbAllowEmptyKey.isChecked
                val rawKeys = d.etApiKeys.text?.toString().orEmpty()
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                val existingByValue = existing?.apiKeys?.associateBy { it.apiKey.trim() }.orEmpty()
                val keyEntries = rawKeys.mapIndexed { idx, k ->
                    existingByValue[k] ?: ApiKeyEntry(label = "Key #${idx + 1}", apiKey = k, enabled = true)
                }

                val selectedRoles = mutableSetOf<AgentRole>()
                if (d.cbRoleAny.isChecked) selectedRoles.add(AgentRole.ANY)
                if (d.cbRolePlan.isChecked) selectedRoles.add(AgentRole.PLANNER)
                if (d.cbRoleCode.isChecked) selectedRoles.add(AgentRole.CODER)
                if (d.cbRoleReview.isChecked) selectedRoles.add(AgentRole.REVIEWER)
                if (d.cbRoleOrch.isChecked) selectedRoles.add(AgentRole.ORCHESTRATOR)
                if (selectedRoles.isEmpty()) selectedRoles.add(AgentRole.ANY)

                val saved = (existing ?: AiProviderConfig(
                    name = name,
                    presetId = preset.id,
                    baseUrl = baseUrl,
                    model = model
                )).copy(
                    name = name,
                    protocol = protocol,
                    baseUrl = baseUrl,
                    model = model,
                    apiKeys = keyEntries,
                    roles = selectedRoles,
                    allowEmptyKey = allowEmpty,
                    maxTokens = d.etMaxTokens.text?.toString()?.toIntOrNull()?.coerceIn(128, 16384) ?: 4096,
                    timeoutSeconds = d.etTimeout.text?.toString()?.toIntOrNull()?.coerceIn(15, 240) ?: 90
                )
                store.upsertProvider(saved)
                refreshAll()
                Toast.makeText(this, "Đã lưu ${saved.name} (${saved.apiKeys.size} key)", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun testProviderKeys(provider: AiProviderConfig) {
        val keys = provider.effectiveKeys().filter { it.enabled && (provider.allowEmptyKey || it.apiKey.isNotBlank()) }
        if (keys.isEmpty()) {
            Toast.makeText(this, "Chưa có API key để test", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Đang kiểm tra ${keys.size} key của ${provider.name}…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val report = mutableListOf<String>()
            for (k in keys) {
                when (val res = llmClient.testConnection(provider, k)) {
                    is LlmCallResult.Success -> {
                        store.recordCallSuccess(provider.id, k.id, res.latencyMs)
                        report.add("✓ ${k.label} (${k.maskedKey()}): OK • ${res.latencyMs}ms")
                    }
                    is LlmCallResult.Failure -> {
                        store.recordCallFailure(provider.id, k.id, res.message, 0L)
                        report.add("✗ ${k.label} (${k.maskedKey()}): ${res.kind.name} - ${res.message.take(120)}")
                    }
                }
            }
            refreshAll()
            MaterialAlertDialogBuilder(this@AiProvidersActivity)
                .setTitle("Kết quả test • ${provider.name}")
                .setMessage(report.joinToString("\n\n"))
                .setPositiveButton("Đóng", null)
                .show()
        }
    }

    private fun showImportJsonDialog() {
        val input = EditText(this).apply {
            hint = "Dán JSON danh sách nguồn AI vào đây…"
            minLines = 6
            setTextColor(ContextCompat.getColor(context, R.color.ide_text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.ide_text_muted))
            textSize = 11f
            setPadding(36, 24, 36, 24)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Nhập danh sách nguồn AI (JSON)")
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setNeutralButton("Thay thế toàn bộ") { _, _ ->
                importJson(input.text?.toString().orEmpty(), replace = true)
            }
            .setPositiveButton("Gộp thêm") { _, _ ->
                importJson(input.text?.toString().orEmpty(), replace = false)
            }
            .show()
    }

    private fun importJson(json: String, replace: Boolean) {
        runCatching {
            val count = store.importProvidersJson(json, replace)
            Toast.makeText(this, "Đã nhập thành công $count nguồn AI!", Toast.LENGTH_SHORT).show()
            refreshAll()
        }.onFailure {
            Toast.makeText(this, "Lỗi nhập JSON: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private class ProviderAdapter(
        private val onToggle: (AiProviderConfig, Boolean) -> Unit,
        private val onMove: (AiProviderConfig, Int) -> Unit,
        private val onTest: (AiProviderConfig) -> Unit,
        private val onEdit: (AiProviderConfig) -> Unit,
        private val onDelete: (AiProviderConfig) -> Unit
    ) : RecyclerView.Adapter<ProviderAdapter.VH>() {

        private var items: List<AiProviderConfig> = emptyList()

        fun submit(newItems: List<AiProviderConfig>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(val binding: ItemAiProviderBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemAiProviderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = items[position]
            val b = holder.binding
            val ctx = b.root.context

            b.tvPriorityBadge.text = "#${position + 1}"
            b.tvProviderName.text = p.name
            b.tvProviderModel.text = p.model

            b.swEnabled.setOnCheckedChangeListener(null)
            b.swEnabled.isChecked = p.enabled
            b.swEnabled.setOnCheckedChangeListener { _, checked -> onToggle(p, checked) }

            val keyCount = if (p.apiKeys.isNotEmpty()) "${p.apiKeys.size} keys" else if (p.allowEmptyKey) "Local/No-key" else "0 key"
            val rolesText = p.roles.joinToString(",") { it.shortBadge }
            b.tvBadges.text = "${p.protocol.badge} • $keyCount • [$rolesText]"

            val readyCount = p.usableKeys().size
            val minCd = p.minCooldownRemainingSec()
            val stats = if (p.totalRequests > 0) " • ${p.totalSuccess}/${p.totalRequests} OK" else ""
            val lat = if (p.lastLatencyMs > 0) " • ${p.lastLatencyMs}ms" else ""

            when {
                !p.enabled -> {
                    b.tvStatus.text = "○ Đang tắt"
                    b.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.ide_text_muted))
                }
                !p.hasAnyConfiguredKey() -> {
                    b.tvStatus.text = "⚠ Chưa có API Key — nhấn Sửa để thêm"
                    b.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.ide_warning))
                }
                readyCount > 0 -> {
                    b.tvStatus.text = "● $readyCount key sẵn sàng$stats$lat"
                    b.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.ide_success))
                }
                else -> {
                    b.tvStatus.text = "◐ Đang nghỉ cooldown (${minCd}s)$stats"
                    b.tvStatus.setTextColor(ContextCompat.getColor(ctx, R.color.ide_warning))
                }
            }

            b.btnMoveUp.isEnabled = position > 0
            b.btnMoveDown.isEnabled = position < items.lastIndex
            b.btnMoveUp.setOnClickListener { onMove(p, -1) }
            b.btnMoveDown.setOnClickListener { onMove(p, 1) }
            b.btnTest.setOnClickListener { onTest(p) }
            b.btnEdit.setOnClickListener { onEdit(p) }
            b.btnDelete.setOnClickListener { onDelete(p) }
        }

        override fun getItemCount(): Int = items.size
    }
}
