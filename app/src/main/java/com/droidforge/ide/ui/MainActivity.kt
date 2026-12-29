package com.droidforge.ide.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.droidforge.ide.R
import com.droidforge.ide.build.offline.ToolchainManager
import com.droidforge.ide.data.PreferencesManager
import com.droidforge.ide.data.ProjectRepository
import com.droidforge.ide.databinding.ActivityMainBinding
import com.droidforge.ide.databinding.DialogNewProjectBinding
import com.droidforge.ide.databinding.ItemProjectBinding
import com.droidforge.ide.databinding.ItemTemplateBinding
import com.droidforge.ide.model.IdeProject
import com.droidforge.ide.model.ProjectType
import com.droidforge.ide.util.ApkInstaller
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PreferencesManager
    private lateinit var repo: ProjectRepository
    private lateinit var toolchain: ToolchainManager

    private val importZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "ImportedProject"
            val project = repo.importZipProject(this, uri, name)
            Toast.makeText(this, "Đã nhập dự án: ${project.name}", Toast.LENGTH_SHORT).show()
            openProject(project)
        }.onFailure {
            Toast.makeText(this, "Lỗi nhập ZIP: ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.droidforge.ide.util.InsetsHelper.applySystemBarsAndIme(this, binding.root)

        prefs = PreferencesManager(this)
        repo = ProjectRepository()
        toolchain = ToolchainManager(this, prefs)

        binding.rvTemplates.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvTemplates.adapter = TemplateAdapter(ProjectType.entries) { type ->
            showNewProjectDialog(preselected = type)
        }

        binding.rvProjects.layoutManager = LinearLayoutManager(this)

        binding.fabNewProject.setOnClickListener { showNewProjectDialog(ProjectType.JAVA_VIEWS) }
        binding.btnOpenAgent.setOnClickListener { startActivity(Intent(this, AgentActivity::class.java)) }
        binding.btnAiProviders.setOnClickListener { startActivity(Intent(this, AiProvidersActivity::class.java)) }
        binding.badgeAiStatus.setOnClickListener { startActivity(Intent(this, AiProvidersActivity::class.java)) }
        binding.btnImportZip.setOnClickListener { importZipLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }
        binding.btnKeystore.setOnClickListener { startActivity(Intent(this, KeystoreActivity::class.java)) }
        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.badgeOffline.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.badgeCloud.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshProjects()
    }

    private fun refreshStatus() {
        val aiPool = com.droidforge.ide.ai.AiConfigStore(this).getPoolSnapshot()
        if (aiPool.enabledProviders > 0) {
            binding.badgeAiStatus.text = "● ${aiPool.enabledProviders} AI • ${aiPool.readyKeys}/${aiPool.totalKeys} keys"
            binding.badgeAiStatus.setTextColor(ContextCompat.getColor(this, R.color.ide_success))
        } else {
            binding.badgeAiStatus.text = "○ Chưa thêm AI"
            binding.badgeAiStatus.setTextColor(ContextCompat.getColor(this, R.color.ide_warning))
        }

        val st = toolchain.checkStatus()
        if (st.isOfflineReady) {
            binding.badgeOffline.text = "● Offline Build: Sẵn sàng"
            binding.badgeOffline.setTextColor(ContextCompat.getColor(this, R.color.ide_success))
        } else {
            val missingCount = listOf(st.androidJarFile, st.aapt2File, st.d8JarFile).count { it == null }
            binding.badgeOffline.text = "◐ Offline: Thiếu $missingCount gói"
            binding.badgeOffline.setTextColor(ContextCompat.getColor(this, R.color.ide_warning))
        }

        val cloud = prefs.loadCloudConfig()
        if (cloud.isConfigured) {
            binding.badgeCloud.text = "● Cloud: ${cloud.repoName}"
            binding.badgeCloud.setTextColor(ContextCompat.getColor(this, R.color.ide_success))
        } else {
            binding.badgeCloud.text = "○ Cloud: Chưa cấu hình"
            binding.badgeCloud.setTextColor(ContextCompat.getColor(this, R.color.ide_text_secondary))
        }
    }

    private fun refreshProjects() {
        val projects = repo.listProjects()
        binding.emptyState.visibility = if (projects.isEmpty()) View.VISIBLE else View.GONE
        binding.rvProjects.adapter = ProjectAdapter(
            projects = projects,
            onOpen = { openProject(it) },
            onDelete = { project ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Xóa dự án?")
                    .setMessage("Xóa vĩnh viễn '${project.name}' và toàn bộ tệp nguồn?")
                    .setNegativeButton(R.string.action_cancel, null)
                    .setPositiveButton(R.string.action_delete) { _, _ ->
                        repo.deleteProject(project)
                        refreshProjects()
                    }
                    .show()
            }
        )
    }

    private fun showNewProjectDialog(preselected: ProjectType) {
        val dBinding = DialogNewProjectBinding.inflate(layoutInflater)
        when (preselected) {
            ProjectType.JAVA_VIEWS -> dBinding.rbJavaViews.isChecked = true
            ProjectType.WEBVIEW_APP -> dBinding.rbWebView.isChecked = true
            ProjectType.KOTLIN_COMPOSE -> dBinding.rbKotlinCompose.isChecked = true
            ProjectType.KOTLIN_VIEWS -> dBinding.rbKotlinViews.isChecked = true
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Tạo dự án Android mới")
            .setView(dBinding.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_create) { _, _ ->
                val name = dBinding.etAppName.text?.toString()?.trim().orEmpty()
                val pkg = dBinding.etPackageName.text?.toString()?.trim().orEmpty()
                val minSdk = dBinding.etMinSdk.text?.toString()?.toIntOrNull() ?: 24
                val targetSdk = dBinding.etTargetSdk.text?.toString()?.toIntOrNull() ?: 35

                if (name.isBlank() || !pkg.contains(".")) {
                    Toast.makeText(this, "Tên app hoặc Package Name không hợp lệ (ví dụ: com.example.app)", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val type = when (dBinding.rgProjectType.checkedRadioButtonId) {
                    R.id.rbWebView -> ProjectType.WEBVIEW_APP
                    R.id.rbKotlinCompose -> ProjectType.KOTLIN_COMPOSE
                    R.id.rbKotlinViews -> ProjectType.KOTLIN_VIEWS
                    else -> ProjectType.JAVA_VIEWS
                }
                val accent = when (type) {
                    ProjectType.JAVA_VIEWS -> "#E76F51"
                    ProjectType.KOTLIN_COMPOSE -> "#A371F7"
                    ProjectType.KOTLIN_VIEWS -> "#4C8DFF"
                    ProjectType.WEBVIEW_APP -> "#F59E0B"
                }
                val project = repo.createProject(name, pkg, type, minSdk, targetSdk, accent)
                openProject(project)
            }
            .show()
    }

    private fun openProject(project: IdeProject) {
        repo.touchOpened(project)
        startActivity(
            Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_PROJECT_ID, project.id)
        )
    }

    private class TemplateAdapter(
        private val items: List<ProjectType>,
        private val onClick: (ProjectType) -> Unit
    ) : RecyclerView.Adapter<TemplateAdapter.VH>() {

        class VH(val binding: ItemTemplateBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemTemplateBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val t = items[position]
            val b = holder.binding
            b.tvBadge.text = t.shortBadge
            val color = when (t) {
                ProjectType.JAVA_VIEWS -> 0xFFE76F51.toInt()
                ProjectType.KOTLIN_COMPOSE -> 0xFFA371F7.toInt()
                ProjectType.KOTLIN_VIEWS -> 0xFF4C8DFF.toInt()
                ProjectType.WEBVIEW_APP -> 0xFFF59E0B.toInt()
            }
            b.tvBadge.setTextColor(color)
            b.tvModeBadge.text = if (t.supportsOffline) "Offline + Cloud" else "Cloud Gradle"
            b.tvTemplateName.text = t.displayName
            b.tvTemplateDesc.text = t.description
            b.root.setOnClickListener { onClick(t) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class ProjectAdapter(
        private val projects: List<IdeProject>,
        private val onOpen: (IdeProject) -> Unit,
        private val onDelete: (IdeProject) -> Unit
    ) : RecyclerView.Adapter<ProjectAdapter.VH>() {

        private val dateFormat = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        class VH(val binding: ItemProjectBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemProjectBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = projects[position]
            val b = holder.binding
            b.tvProjectBadge.text = p.type.shortBadge.take(1)
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f
                setColor(runCatching { Color.parseColor(p.accentColor) }.getOrDefault(0xFF4C8DFF.toInt()))
            }
            b.tvProjectBadge.background = bg
            b.tvProjectName.text = p.name
            b.tvPackageName.text = p.packageName
            val apk = p.latestApk()
            val apkText = if (apk != null) "APK ${ApkInstaller.formatSize(apk.length())}" else "Chưa xuất APK"
            b.tvProjectMeta.text = "${p.type.shortBadge} • ${dateFormat.format(Date(p.lastOpened))} • $apkText"
            b.root.setOnClickListener { onOpen(p) }
            b.btnDeleteProject.setOnClickListener { onDelete(p) }
        }

        override fun getItemCount(): Int = projects.size
    }
}
