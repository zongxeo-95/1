package com.droidforge.ide.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.droidforge.ide.R
import com.droidforge.ide.build.cloud.CloudBuildEngine
import com.droidforge.ide.build.offline.ToolchainManager
import com.droidforge.ide.data.PreferencesManager
import com.droidforge.ide.databinding.ActivitySettingsBinding
import com.droidforge.ide.model.CloudConfig
import com.droidforge.ide.util.ApkInstaller
import kotlinx.coroutines.launch
import java.io.File

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: PreferencesManager
    private lateinit var toolchain: ToolchainManager
    private lateinit var cloudEngine: CloudBuildEngine

    private var pendingImportTarget: Pair<File, Boolean>? = null

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val (target, exec) = pendingImportTarget ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val res = toolchain.importLocalComponent(uri, target, exec)
            res.onSuccess {
                Toast.makeText(this@SettingsActivity, "Đã nhập ${it.name}", Toast.LENGTH_SHORT).show()
                refreshToolchainStatus()
            }.onFailure {
                Toast.makeText(this@SettingsActivity, "Lỗi nhập tệp: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.droidforge.ide.util.InsetsHelper.applySystemBarsAndIme(this, binding.root)

        prefs = PreferencesManager(this)
        toolchain = ToolchainManager(this, prefs)
        cloudEngine = CloudBuildEngine(prefs)

        binding.toolbar.setNavigationOnClickListener { finish() }

        loadInitialValues()
        refreshToolchainStatus()
        bindActions()
    }

    private fun loadInitialValues() {
        binding.etAndroidJarUrl.setText(prefs.androidJarUrl)
        binding.etAapt2Url.setText(prefs.aapt2Url)
        binding.etD8Url.setText(prefs.d8JarUrl)

        val cloud = prefs.loadCloudConfig()
        binding.etGithubToken.setText(cloud.githubToken)
        binding.etRepoOwner.setText(cloud.repoOwner)
        binding.etRepoName.setText(cloud.repoName)
        binding.etBranch.setText(cloud.branch)
        binding.etWorkflowFile.setText(cloud.workflowFile)
        binding.swReleaseBuild.isChecked = cloud.buildType == "release"

        binding.sliderFontSize.value = prefs.editorFontSize
        binding.tvFontSizeLabel.text = "Cỡ chữ: ${prefs.editorFontSize.toInt()} sp"
        binding.swWordWrap.isChecked = prefs.editorWordWrap
    }

    private fun refreshToolchainStatus() {
        val st = toolchain.checkStatus()
        fun line(name: String, ok: Boolean, detail: String = "") =
            "${if (ok) "✓" else "✗"} $name ${if (detail.isNotBlank()) "($detail)" else if (ok) "(Sẵn sàng)" else "(Chưa có)"}"

        binding.tvToolchainSummary.text = listOf(
            line("ECJ Java Compiler", st.ecjReady, "tích hợp"),
            line("APKSigner v1/v2/v3", st.apkSignerReady, "tích hợp"),
            line("android.jar", st.androidJarFile != null, st.androidJarFile?.let { ApkInstaller.formatSize(it.length()) }.orEmpty()),
            line("aapt2 binary", st.aapt2File != null, st.aapt2File?.let { ApkInstaller.formatSize(it.length()) }.orEmpty()),
            line("d8.jar (DEX)", st.d8JarFile != null, st.d8JarFile?.let { ApkInstaller.formatSize(it.length()) }.orEmpty())
        ).joinToString("\n")
    }

    private fun bindActions() {
        binding.btnManageAiProviders.setOnClickListener {
            startActivity(android.content.Intent(this, AiProvidersActivity::class.java))
        }
        binding.btnDlAndroidJar.setOnClickListener {
            val url = binding.etAndroidJarUrl.text?.toString()?.trim().orEmpty()
            prefs.androidJarUrl = url
            startDownload("android.jar", url, toolchain.getAndroidJarFile(), false)
        }
        binding.btnImportAndroidJar.setOnClickListener {
            pendingImportTarget = toolchain.getAndroidJarFile() to false
            importLauncher.launch(arrayOf("*/*"))
        }

        binding.btnDlAapt2.setOnClickListener {
            val url = binding.etAapt2Url.text?.toString()?.trim().orEmpty()
            prefs.aapt2Url = url
            startDownload("aapt2", url, File(filesDir, "toolchain/aapt2"), true)
        }
        binding.btnImportAapt2.setOnClickListener {
            pendingImportTarget = File(filesDir, "toolchain/aapt2") to true
            importLauncher.launch(arrayOf("*/*"))
        }

        binding.btnDlD8.setOnClickListener {
            val url = binding.etD8Url.text?.toString()?.trim().orEmpty()
            prefs.d8JarUrl = url
            startDownload("d8.jar", url, toolchain.getD8JarFile(), false)
        }
        binding.btnImportD8.setOnClickListener {
            pendingImportTarget = toolchain.getD8JarFile() to false
            importLauncher.launch(arrayOf("*/*"))
        }

        binding.btnSaveCloud.setOnClickListener {
            val cfg = readCloudConfig()
            prefs.saveCloudConfig(cfg)
            Toast.makeText(this, "Đã lưu cấu hình Cloud Build", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestCloud.setOnClickListener {
            val cfg = readCloudConfig()
            prefs.saveCloudConfig(cfg)
            binding.tvCloudTestResult.text = "Đang kiểm tra kết nối GitHub…"
            lifecycleScope.launch {
                cloudEngine.testConnection(cfg)
                    .onSuccess {
                        binding.tvCloudTestResult.text = it
                        binding.tvCloudTestResult.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.ide_success))
                    }
                    .onFailure {
                        binding.tvCloudTestResult.text = "Lỗi: ${it.message}"
                        binding.tvCloudTestResult.setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.ide_error))
                    }
            }
        }

        binding.sliderFontSize.addOnChangeListener { _, value, _ ->
            prefs.editorFontSize = value
            binding.tvFontSizeLabel.text = "Cỡ chữ: ${value.toInt()} sp"
        }

        binding.swWordWrap.setOnCheckedChangeListener { _, isChecked ->
            prefs.editorWordWrap = isChecked
        }
    }

    private fun readCloudConfig() = CloudConfig(
        githubToken = binding.etGithubToken.text?.toString()?.trim().orEmpty(),
        repoOwner = binding.etRepoOwner.text?.toString()?.trim().orEmpty(),
        repoName = binding.etRepoName.text?.toString()?.trim().orEmpty(),
        branch = binding.etBranch.text?.toString()?.trim().orEmpty().ifBlank { "main" },
        workflowFile = binding.etWorkflowFile.text?.toString()?.trim().orEmpty().ifBlank { "android-build.yml" },
        buildType = if (binding.swReleaseBuild.isChecked) "release" else "debug"
    )

    private fun startDownload(label: String, url: String, target: File, exec: Boolean) {
        binding.pbDownload.visibility = View.VISIBLE
        binding.tvDownloadStatus.visibility = View.VISIBLE
        binding.pbDownload.progress = 0
        binding.tvDownloadStatus.text = "Đang tải $label…"

        lifecycleScope.launch {
            val res = toolchain.downloadComponent(url, target, exec) { pct, done, total ->
                runOnUiThread {
                    if (pct >= 0) {
                        binding.pbDownload.isIndeterminate = false
                        binding.pbDownload.progress = pct
                        binding.tvDownloadStatus.text = "Đang tải $label: $pct% (${ApkInstaller.formatSize(done)} / ${ApkInstaller.formatSize(total)})"
                    } else {
                        binding.pbDownload.isIndeterminate = true
                        binding.tvDownloadStatus.text = "Đang tải $label: ${ApkInstaller.formatSize(done)}"
                    }
                }
            }
            binding.pbDownload.visibility = View.GONE
            res.onSuccess {
                binding.tvDownloadStatus.text = "✓ Đã tải xong $label (${ApkInstaller.formatSize(it.length())})"
                refreshToolchainStatus()
            }.onFailure {
                binding.tvDownloadStatus.text = "✗ Lỗi tải $label: ${it.message}"
            }
        }
    }
}
