package com.droidforge.ide.ui

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.droidforge.ide.R
import com.droidforge.ide.build.cloud.CloudBuildEngine
import com.droidforge.ide.build.offline.ApkSignerHelper
import com.droidforge.ide.build.offline.OfflineBuildEngine
import com.droidforge.ide.build.offline.ToolchainManager
import com.droidforge.ide.data.KeystoreManager
import com.droidforge.ide.data.PreferencesManager
import com.droidforge.ide.data.ProjectRepository
import com.droidforge.ide.databinding.ActivityEditorBinding
import com.droidforge.ide.databinding.ItemApkBinding
import com.droidforge.ide.databinding.ItemFileNodeBinding
import com.droidforge.ide.databinding.ItemLogBinding
import com.droidforge.ide.databinding.ItemTabBinding
import com.droidforge.ide.editor.IdeDarkColorScheme
import com.droidforge.ide.editor.LanguageFactory
import com.droidforge.ide.model.BuildEvent
import com.droidforge.ide.model.BuildLogEntry
import com.droidforge.ide.model.BuildMode
import com.droidforge.ide.model.EditorTab
import com.droidforge.ide.model.FileNode
import com.droidforge.ide.model.IdeProject
import com.droidforge.ide.model.LogLevel
import com.droidforge.ide.model.ProjectType
import com.droidforge.ide.util.ApkInstaller
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.rosemoe.sora.event.ContentChangeEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class EditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEditorBinding
    private lateinit var prefs: PreferencesManager
    private lateinit var repo: ProjectRepository
    private lateinit var toolchain: ToolchainManager
    private lateinit var keystoreManager: KeystoreManager
    private lateinit var offlineEngine: OfflineBuildEngine
    private lateinit var cloudEngine: CloudBuildEngine

    private lateinit var project: IdeProject
    private val expandedDirs = mutableSetOf<String>()
    private val openTabs = mutableListOf<EditorTab>()
    private var activeTabIndex = -1
    private var suppressChangeListener = false

    private val buildLogs = mutableListOf<BuildLogEntry>()
    private val diagnostics = mutableListOf<BuildLogEntry>()
    private var builtApks = listOf<File>()
    private var buildJob: Job? = null
    private var outputExpanded = false
    private var activeOutputTab = 0 // 0=log, 1=apk, 2=diag

    private lateinit var fileTreeAdapter: FileTreeAdapter
    private lateinit var tabAdapter: TabAdapter
    private lateinit var logAdapter: LogAdapter
    private lateinit var diagAdapter: LogAdapter
    private lateinit var apkAdapter: ApkAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.droidforge.ide.util.InsetsHelper.applySystemBarsAndIme(this, binding.root)

        prefs = PreferencesManager(this)
        repo = ProjectRepository()
        toolchain = ToolchainManager(this, prefs)
        keystoreManager = KeystoreManager(prefs)
        offlineEngine = OfflineBuildEngine(this, toolchain, keystoreManager)
        cloudEngine = CloudBuildEngine(prefs)

        val projectId = intent.getStringExtra(EXTRA_PROJECT_ID)
        project = projectId?.let { repo.getProjectById(it) } ?: run {
            Toast.makeText(this, "Không tìm thấy dự án", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setupEditor()
        setupAdapters()
        setupToolbar()
        setupSymbolBar()
        setupOutputPanel()
        setupBackHandling()

        // Expand common source directories initially
        listOf(
            File(project.rootDir, "app"),
            File(project.rootDir, "app/src"),
            File(project.rootDir, "app/src/main"),
            File(project.rootDir, "app/src/main/java"),
            File(project.rootDir, "app/src/main/res"),
            File(project.rootDir, "app/src/main/res/layout"),
            File(project.rootDir, "app/src/main/assets"),
            File(project.rootDir, "app/src/main/assets/www")
        ).forEach { if (it.exists()) expandedDirs.add(it.absolutePath) }

        refreshFileTree()
        refreshApkList()
        openDefaultFile()
    }

    override fun onResume() {
        super.onResume()
        applyEditorPrefs()
        refreshFileTree()
        refreshApkList()
        // Reload active tab if modified externally (e.g. LayoutEditorActivity or AI Agent)
        if (activeTabIndex in openTabs.indices) {
            val tab = openTabs[activeTabIndex]
            if (!tab.isDirty && tab.file.exists()) {
                val diskText = runCatching { tab.file.readText() }.getOrNull()
                if (diskText != null && diskText != tab.content) {
                    tab.content = diskText
                    suppressChangeListener = true
                    binding.codeEditor.setText(diskText)
                    suppressChangeListener = false
                }
            }
        }
    }

    private fun setupEditor() {
        binding.codeEditor.apply {
            colorScheme = IdeDarkColorScheme()
            typefaceText = Typeface.MONOSPACE
            typefaceLineNumber = Typeface.MONOSPACE
            isLineNumberEnabled = true
            isHighlightCurrentLine = true
            isHighlightBracketPair = true
            isScalable = true
            subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                if (suppressChangeListener) return@subscribeEvent
                val tab = openTabs.getOrNull(activeTabIndex) ?: return@subscribeEvent
                tab.content = text.toString()
                if (!tab.isDirty) {
                    tab.isDirty = true
                    tabAdapter.notifyItemChanged(activeTabIndex)
                }
            }
        }
        applyEditorPrefs()
    }

    private fun applyEditorPrefs() {
        binding.codeEditor.setTextSize(prefs.editorFontSize)
        binding.codeEditor.tabWidth = prefs.editorTabSize
        binding.codeEditor.isWordwrap = prefs.editorWordWrap
    }

    private fun setupAdapters() {
        fileTreeAdapter = FileTreeAdapter(
            onItemClick = { node ->
                if (node.isDirectory) {
                    if (!expandedDirs.add(node.path)) expandedDirs.remove(node.path)
                    refreshFileTree()
                } else {
                    openFile(node.file)
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                }
            },
            onItemLongClick = { node -> showFileContextMenu(node) }
        )
        binding.rvFileTree.layoutManager = LinearLayoutManager(this)
        binding.rvFileTree.adapter = fileTreeAdapter

        tabAdapter = TabAdapter(
            onSelect = { index -> selectTab(index) },
            onClose = { index -> closeTab(index) }
        )
        binding.rvTabs.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvTabs.adapter = tabAdapter

        logAdapter = LogAdapter { entry -> jumpToDiagnostic(entry) }
        binding.rvLogs.layoutManager = LinearLayoutManager(this)
        binding.rvLogs.adapter = logAdapter

        diagAdapter = LogAdapter { entry -> jumpToDiagnostic(entry) }
        binding.rvDiagnostics.layoutManager = LinearLayoutManager(this)
        binding.rvDiagnostics.adapter = diagAdapter

        apkAdapter = ApkAdapter(
            onInstall = { ApkInstaller.installApk(this, it) },
            onShare = { ApkInstaller.shareApk(this, it) },
            onVerify = { verifyApkSignature(it) }
        )
        binding.rvApks.layoutManager = LinearLayoutManager(this)
        binding.rvApks.adapter = apkAdapter
    }

    private fun setupToolbar() {
        binding.tvProjectTitle.text = project.name
        updateBuildModeChip()

        binding.btnDrawer.setOnClickListener { binding.drawerLayout.openDrawer(GravityCompat.START) }
        binding.btnBackHome.setOnClickListener {
            saveAllDirtyTabs()
            finish()
        }
        binding.btnNewFile.setOnClickListener { promptCreateEntry(isDirectory = false) }
        binding.btnNewFolder.setOnClickListener { promptCreateEntry(isDirectory = true) }
        binding.btnKeystoreDrawer.setOnClickListener { startActivity(Intent(this, KeystoreActivity::class.java)) }
        binding.btnSettingsDrawer.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.btnAiAgent.setOnClickListener {
            saveAllDirtyTabs()
            startActivity(
                Intent(this, AgentActivity::class.java)
                    .putExtra(AgentActivity.EXTRA_PROJECT_ID, project.id)
            )
        }

        binding.chipBuildMode.setOnClickListener {
            val next = if (project.preferredBuildMode == BuildMode.OFFLINE) BuildMode.CLOUD else BuildMode.OFFLINE
            project = repo.updateBuildMode(project, next)
            updateBuildModeChip()
            Toast.makeText(this, "Chế độ build: ${next.label}", Toast.LENGTH_SHORT).show()
        }

        val isWeb = project.type == ProjectType.WEBVIEW_APP
        binding.btnDesignerOrPreview.setImageResource(if (isWeb) R.drawable.ic_web else R.drawable.ic_design)
        binding.btnDesignerOrPreview.setOnClickListener {
            saveActiveTab()
            if (isWeb) {
                val indexHtml = File(project.webAssetsDir, "index.html")
                startActivity(
                    Intent(this, WebPreviewActivity::class.java)
                        .putExtra(WebPreviewActivity.EXTRA_HTML_PATH, indexHtml.absolutePath)
                        .putExtra(WebPreviewActivity.EXTRA_TITLE, project.name)
                )
            } else {
                val activeXml = openTabs.getOrNull(activeTabIndex)?.file?.takeIf {
                    it.extension.equals("xml", true) && it.parentFile?.name?.startsWith("layout") == true
                }
                val targetXml = activeXml ?: File(project.layoutDir, "activity_main.xml")
                if (!targetXml.exists()) {
                    Toast.makeText(this, "Không tìm thấy tệp layout XML để thiết kế.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                startActivity(
                    Intent(this, LayoutEditorActivity::class.java)
                        .putExtra(LayoutEditorActivity.EXTRA_XML_PATH, targetXml.absolutePath)
                )
            }
        }

        binding.btnSave.setOnClickListener {
            saveAllDirtyTabs()
            Toast.makeText(this, R.string.msg_saved, Toast.LENGTH_SHORT).show()
        }

        binding.btnBuildApk.setOnClickListener {
            if (buildJob?.isActive == true) {
                buildJob?.cancel()
                buildJob = null
                setBuildingUi(false)
                appendLog(BuildLogEntry(LogLevel.WARN, "Đã hủy quá trình build."))
            } else {
                startBuild()
            }
        }
    }

    private fun updateBuildModeChip() {
        val mode = project.preferredBuildMode
        binding.chipBuildMode.text = mode.label
        val tint = if (mode == BuildMode.OFFLINE) R.color.ide_secondary else R.color.ide_info
        binding.chipBuildMode.setTextColor(ContextCompat.getColor(this, tint))
    }

    private fun setupSymbolBar() {
        val items = listOf(
            "Tab" to "\t",
            "{" to "{}",
            "}" to "}",
            "(" to "()",
            ")" to ")",
            "[" to "[]",
            "]" to "]",
            ";" to ";",
            "=" to "=",
            "\"" to "\"\"",
            "'" to "''",
            "<" to "<",
            ">" to ">",
            "/" to "/",
            ":" to ":",
            "." to ".",
            "_" to "_",
            "->" to "->",
            "Undo" to "__UNDO__",
            "Redo" to "__REDO__"
        )
        items.forEach { (label, token) ->
            val btn = TextView(this).apply {
                text = label
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(ContextCompat.getColor(this@EditorActivity, R.color.ide_text_primary))
                setPadding(24, 0, 24, 0)
                gravity = android.view.Gravity.CENTER
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setOnClickListener {
                    when (token) {
                        "__UNDO__" -> binding.codeEditor.undo()
                        "__REDO__" -> binding.codeEditor.redo()
                        "\t" -> binding.codeEditor.insertText("    ", 4)
                        "{}", "()", "[]", "\"\"", "''" -> binding.codeEditor.insertText(token, 1)
                        else -> binding.codeEditor.insertText(token, token.length)
                    }
                }
            }
            binding.symbolBar.addView(btn)
        }
    }

    private fun setupOutputPanel() {
        binding.tabLog.setOnClickListener { showOutputTab(0) }
        binding.tabApks.setOnClickListener { showOutputTab(1) }
        binding.tabDiagnostics.setOnClickListener { showOutputTab(2) }
        binding.btnToggleOutput.setOnClickListener { setOutputExpanded(!outputExpanded) }
    }

    private fun showOutputTab(index: Int) {
        activeOutputTab = index
        if (!outputExpanded) setOutputExpanded(true)

        binding.rvLogs.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.rvApks.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.rvDiagnostics.visibility = if (index == 2) View.VISIBLE else View.GONE

        val activeColor = ContextCompat.getColor(this, R.color.ide_primary)
        val idleColor = ContextCompat.getColor(this, R.color.ide_text_secondary)
        binding.tabLog.setTextColor(if (index == 0) activeColor else idleColor)
        binding.tabApks.setTextColor(if (index == 1) activeColor else idleColor)
        binding.tabDiagnostics.setTextColor(if (index == 2) activeColor else idleColor)
    }

    private fun setOutputExpanded(expanded: Boolean) {
        outputExpanded = expanded
        binding.outputPanel.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.btnToggleOutput.text = if (expanded) "▼" else "▲"
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this) {
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START)
            } else {
                saveAllDirtyTabs()
                finish()
            }
        }
    }

    private fun openDefaultFile() {
        val pp = project.packageName.replace('.', '/')
        val rel = project.type.defaultOpenFile.replace("{pkg}", pp)
        val target = File(project.rootDir, rel)
        if (target.exists()) {
            openFile(target)
        } else {
            val first = project.rootDir.walkTopDown()
                .firstOrNull { it.isFile && it.extension in listOf("java", "kt", "xml", "html") && !it.path.contains(".droidforge") }
            if (first != null) openFile(first) else updateNoFileState()
        }
    }

    private fun openFile(file: File) {
        if (!file.exists() || file.isDirectory) return
        if (file.extension.equals("apk", true)) {
            ApkInstaller.installApk(this, file)
            return
        }
        val existingIdx = openTabs.indexOfFirst { it.file.absolutePath == file.absolutePath }
        if (existingIdx >= 0) {
            selectTab(existingIdx)
            return
        }
        val content = runCatching { file.readText() }.getOrElse {
            Toast.makeText(this, "Không đọc được tệp nhị phân hoặc lỗi: ${it.message}", Toast.LENGTH_SHORT).show()
            return
        }
        openTabs.add(EditorTab(file, content, isDirty = false))
        tabAdapter.submitList(openTabs.toList(), openTabs.lastIndex)
        selectTab(openTabs.lastIndex)
    }

    private fun selectTab(index: Int) {
        if (index !in openTabs.indices) return
        saveCurrentBufferInMemory()
        activeTabIndex = index
        val tab = openTabs[index]

        suppressChangeListener = true
        binding.codeEditor.setEditorLanguage(LanguageFactory.forFile(tab.file))
        binding.codeEditor.setText(tab.content)
        suppressChangeListener = false

        binding.tvActiveFile.text = tab.file.relativeToOrSelf(project.rootDir).path
        tabAdapter.submitList(openTabs.toList(), activeTabIndex)
        updateNoFileState()
    }

    private fun closeTab(index: Int) {
        if (index !in openTabs.indices) return
        val tab = openTabs[index]
        if (tab.isDirty) {
            runCatching { tab.file.writeText(tab.content) }
        }
        openTabs.removeAt(index)
        if (openTabs.isEmpty()) {
            activeTabIndex = -1
            tabAdapter.submitList(emptyList(), -1)
            updateNoFileState()
        } else {
            val next = index.coerceAtMost(openTabs.lastIndex)
            selectTab(next)
        }
    }

    private fun saveCurrentBufferInMemory() {
        val current = openTabs.getOrNull(activeTabIndex) ?: return
        current.content = binding.codeEditor.text.toString()
    }

    private fun saveActiveTab() {
        val tab = openTabs.getOrNull(activeTabIndex) ?: return
        tab.content = binding.codeEditor.text.toString()
        runCatching {
            tab.file.writeText(tab.content)
            tab.isDirty = false
            tabAdapter.notifyItemChanged(activeTabIndex)
        }
    }

    private fun saveAllDirtyTabs() {
        saveCurrentBufferInMemory()
        openTabs.forEachIndexed { idx, tab ->
            if (tab.isDirty) {
                runCatching {
                    tab.file.writeText(tab.content)
                    tab.isDirty = false
                    tabAdapter.notifyItemChanged(idx)
                }
            }
        }
    }

    private fun updateNoFileState() {
        val hasTab = activeTabIndex in openTabs.indices
        binding.tvNoFileOpen.visibility = if (hasTab) View.GONE else View.VISIBLE
        binding.codeEditor.visibility = if (hasTab) View.VISIBLE else View.GONE
        if (!hasTab) binding.tvActiveFile.text = "Chưa mở tệp"
    }

    private fun refreshFileTree() {
        fileTreeAdapter.submitList(repo.buildFileTree(project.rootDir, expandedDirs))
    }

    private fun refreshApkList() {
        builtApks = if (project.apkOutputDir.exists()) {
            project.apkOutputDir.walkTopDown()
                .filter { it.isFile && it.extension.equals("apk", true) }
                .sortedByDescending { it.lastModified() }
                .toList()
        } else emptyList()
        apkAdapter.submitList(builtApks)
        binding.tabApks.text = "APK (${builtApks.size})"
    }

    private fun startBuild() {
        saveAllDirtyTabs()
        buildLogs.clear()
        diagnostics.clear()
        logAdapter.submitList(emptyList())
        diagAdapter.submitList(emptyList())
        binding.tabDiagnostics.text = "Lỗi (0)"

        showOutputTab(0)
        setBuildingUi(true)

        val flow = if (project.preferredBuildMode == BuildMode.OFFLINE) {
            offlineEngine.buildApk(project)
        } else {
            cloudEngine.buildApk(project)
        }

        buildJob = lifecycleScope.launch {
            flow.collect { event ->
                when (event) {
                    is BuildEvent.Progress -> {
                        binding.buildProgress.progress = event.percent
                        binding.tvBuildStage.text = "${event.percent}% • ${event.stage}"
                    }
                    is BuildEvent.Log -> appendLog(event.entry)
                    is BuildEvent.Finished -> {
                        setBuildingUi(false)
                        refreshApkList()
                        if (event.success && event.apkFile != null) {
                            showBuildSuccessDialog(event.apkFile, event.durationMs, event.signedWith)
                        } else if (diagnostics.isNotEmpty()) {
                            showOutputTab(2)
                        }
                    }
                }
            }
        }
    }

    private fun setBuildingUi(building: Boolean) {
        binding.buildProgress.visibility = if (building) View.VISIBLE else View.GONE
        binding.btnBuildApk.setIconResource(if (building) R.drawable.ic_stop else R.drawable.ic_play)
        binding.btnBuildApk.text = if (building) "Dừng" else "APK"
        binding.btnBuildApk.backgroundTintList = ContextCompat.getColorStateList(
            this, if (building) R.color.ide_error else R.color.ide_success
        )
        if (!building) binding.tvBuildStage.text = ""
    }

    private fun appendLog(entry: BuildLogEntry) {
        buildLogs.add(entry)
        logAdapter.submitList(buildLogs.toList())
        binding.rvLogs.scrollToPosition(buildLogs.lastIndex)

        if (entry.level == LogLevel.ERROR || entry.level == LogLevel.WARN) {
            diagnostics.add(entry)
            diagAdapter.submitList(diagnostics.toList())
            binding.tabDiagnostics.text = "Lỗi (${diagnostics.size})"
        }
    }

    private fun jumpToDiagnostic(entry: BuildLogEntry) {
        val path = entry.filePath ?: return
        val file = File(path)
        if (!file.exists()) return
        openFile(file)
        val line = ((entry.line ?: 1) - 1).coerceAtLeast(0)
        val col = ((entry.column ?: 1) - 1).coerceAtLeast(0)
        binding.codeEditor.post {
            runCatching {
                val safeLine = line.coerceAtMost((binding.codeEditor.lineCount - 1).coerceAtLeast(0))
                binding.codeEditor.setSelection(safeLine, col)
                binding.codeEditor.ensureSelectionVisible()
            }
        }
    }

    private fun showBuildSuccessDialog(apkFile: File, durationMs: Long, signedWith: String?) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Xuất APK thành công! ✓")
            .setMessage(
                "Tệp: ${apkFile.name}\n" +
                    "Dung lượng: ${ApkInstaller.formatSize(apkFile.length())}\n" +
                    "Thời gian: ${"%.1f".format(durationMs / 1000.0)} giây\n" +
                    "Chữ ký: ${signedWith ?: "Đã ký"}"
            )
            .setNegativeButton("Đóng", null)
            .setNeutralButton("Chia sẻ") { _, _ -> ApkInstaller.shareApk(this, apkFile) }
            .setPositiveButton("Cài đặt APK") { _, _ -> ApkInstaller.installApk(this, apkFile) }
            .show()
    }

    private fun verifyApkSignature(apkFile: File) {
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                runCatching { ApkSignerHelper.verifyApk(apkFile) }
                    .getOrElse { "Lỗi kiểm tra chữ ký: ${it.message}" }
            }
            MaterialAlertDialogBuilder(this@EditorActivity)
                .setTitle("Chữ ký ${apkFile.name}")
                .setMessage(report)
                .setPositiveButton("Đóng", null)
                .show()
        }
    }

    private fun promptCreateEntry(isDirectory: Boolean, parentDir: File? = null) {
        val base = parentDir ?: openTabs.getOrNull(activeTabIndex)?.file?.parentFile ?: project.rootDir
        val input = EditText(this).apply {
            hint = if (isDirectory) "Tên thư mục mới" else "Tên tệp (vd: Helper.java)"
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(if (isDirectory) "Tạo thư mục mới" else "Tạo tệp mới")
            .setMessage("Tại: ${base.relativeToOrSelf(project.rootDir).path}")
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_create) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) return@setPositiveButton
                val target = File(base, name)
                if (isDirectory) {
                    target.mkdirs()
                    expandedDirs.add(base.absolutePath)
                    expandedDirs.add(target.absolutePath)
                } else {
                    target.parentFile?.mkdirs()
                    target.createNewFile()
                    expandedDirs.add(base.absolutePath)
                    openFile(target)
                }
                refreshFileTree()
            }
            .show()
    }

    private fun showFileContextMenu(node: FileNode) {
        val options = mutableListOf<String>()
        if (node.isDirectory) {
            options.add("Tạo tệp tại đây")
            options.add("Tạo thư mục tại đây")
        }
        options.add("Đổi tên")
        options.add("Xóa")

        MaterialAlertDialogBuilder(this)
            .setTitle(node.name)
            .setItems(options.toTypedArray()) { _, idx ->
                when (options[idx]) {
                    "Tạo tệp tại đây" -> promptCreateEntry(false, node.file)
                    "Tạo thư mục tại đây" -> promptCreateEntry(true, node.file)
                    "Đổi tên" -> promptRename(node)
                    "Xóa" -> {
                        MaterialAlertDialogBuilder(this)
                            .setTitle("Xóa '${node.name}'?")
                            .setNegativeButton(R.string.action_cancel, null)
                            .setPositiveButton(R.string.action_delete) { _, _ ->
                                val tabIdx = openTabs.indexOfFirst { it.file.absolutePath == node.path }
                                if (tabIdx >= 0) closeTab(tabIdx)
                                node.file.deleteRecursively()
                                refreshFileTree()
                            }
                            .show()
                    }
                }
            }
            .show()
    }

    private fun promptRename(node: FileNode) {
        val input = EditText(this).apply {
            setText(node.name)
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Đổi tên")
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_apply) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isBlank()) return@setPositiveButton
                val newFile = File(node.file.parentFile, newName)
                if (node.file.renameTo(newFile)) {
                    refreshFileTree()
                }
            }
            .show()
    }

    // --- Adapters ---

    private class FileTreeAdapter(
        private val onItemClick: (FileNode) -> Unit,
        private val onItemLongClick: (FileNode) -> Unit
    ) : RecyclerView.Adapter<FileTreeAdapter.VH>() {

        private var items = listOf<FileNode>()

        fun submitList(list: List<FileNode>) {
            items = list
            notifyDataSetChanged()
        }

        class VH(val binding: ItemFileNodeBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemFileNodeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val node = items[position]
            val b = holder.binding
            val ctx = b.root.context
            b.root.setPadding((12 + node.depth * 14).dp(ctx), 0, 10, 0)
            b.tvName.text = if (node.isDirectory) {
                (if (node.isExpanded) "▾ " else "▸ ") + node.name
            } else node.name

            val color = when {
                node.isDirectory -> R.color.ide_warning
                node.file.extension == "java" -> R.color.lang_java
                node.file.extension in listOf("kt", "kts") -> R.color.lang_kotlin
                node.file.extension == "xml" -> R.color.lang_xml
                node.file.extension in listOf("html", "css", "js") -> R.color.lang_web
                node.file.extension == "apk" -> R.color.lang_apk
                node.file.extension == "gradle" -> R.color.lang_gradle
                else -> R.color.ide_text_secondary
            }
            b.ivIcon.setImageResource(
                when {
                    node.isDirectory -> R.drawable.ic_folder
                    node.file.extension == "apk" -> R.drawable.ic_apk
                    else -> R.drawable.ic_file
                }
            )
            b.ivIcon.setColorFilter(ContextCompat.getColor(ctx, color))
            b.root.setOnClickListener { onItemClick(node) }
            b.root.setOnLongClickListener {
                onItemLongClick(node)
                true
            }
        }

        override fun getItemCount(): Int = items.size

        private fun Int.dp(ctx: android.content.Context) = (this * ctx.resources.displayMetrics.density).toInt()
    }

    private class TabAdapter(
        private val onSelect: (Int) -> Unit,
        private val onClose: (Int) -> Unit
    ) : RecyclerView.Adapter<TabAdapter.VH>() {

        private var items = listOf<EditorTab>()
        private var selectedIndex = -1

        fun submitList(list: List<EditorTab>, selected: Int) {
            items = list
            selectedIndex = selected
            notifyDataSetChanged()
        }

        class VH(val binding: ItemTabBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemTabBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tab = items[position]
            val b = holder.binding
            val active = position == selectedIndex
            val ctx = b.root.context
            b.tabContainer.setBackgroundColor(
                ContextCompat.getColor(ctx, if (active) R.color.ide_bg else R.color.ide_surface)
            )
            b.tvTabTitle.text = (if (tab.isDirty) "● " else "") + tab.file.name
            b.tvTabTitle.setTextColor(
                ContextCompat.getColor(ctx, if (active) R.color.ide_primary else R.color.ide_text_secondary)
            )
            b.root.setOnClickListener { onSelect(position) }
            b.btnTabClose.setOnClickListener { onClose(position) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class LogAdapter(
        private val onClick: (BuildLogEntry) -> Unit
    ) : RecyclerView.Adapter<LogAdapter.VH>() {

        private var items = listOf<BuildLogEntry>()

        fun submitList(list: List<BuildLogEntry>) {
            items = list
            notifyDataSetChanged()
        }

        class VH(val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = items[position]
            val b = holder.binding
            val ctx = b.root.context
            b.tvLogLine.text = entry.message
            val color = when (entry.level) {
                LogLevel.STEP -> R.color.ide_info
                LogLevel.SUCCESS -> R.color.ide_success
                LogLevel.WARN -> R.color.ide_warning
                LogLevel.ERROR -> R.color.ide_error
                LogLevel.INFO -> R.color.ide_text_secondary
            }
            b.tvLogLine.setTextColor(ContextCompat.getColor(ctx, color))
            b.root.setOnClickListener { onClick(entry) }
        }

        override fun getItemCount(): Int = items.size
    }

    private class ApkAdapter(
        private val onInstall: (File) -> Unit,
        private val onShare: (File) -> Unit,
        private val onVerify: (File) -> Unit
    ) : RecyclerView.Adapter<ApkAdapter.VH>() {

        private var items = listOf<File>()

        fun submitList(list: List<File>) {
            items = list
            notifyDataSetChanged()
        }

        class VH(val binding: ItemApkBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(ItemApkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            val file = items[position]
            val b = holder.binding
            val source = if (file.path.contains("/cloud/")) "Cloud" else "Offline"
            b.tvApkName.text = file.name
            b.tvApkInfo.text = "$source • ${ApkInstaller.formatSize(file.length())}"
            b.btnInstallApk.setOnClickListener { onInstall(file) }
            b.btnShareApk.setOnClickListener { onShare(file) }
            b.btnVerifyApk.setOnClickListener { onVerify(file) }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        const val EXTRA_PROJECT_ID = "extra_project_id"
    }
}
