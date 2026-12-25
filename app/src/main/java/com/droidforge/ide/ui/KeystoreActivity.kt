package com.droidforge.ide.ui

import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.droidforge.ide.DroidForgeApp
import com.droidforge.ide.R
import com.droidforge.ide.data.KeystoreManager
import com.droidforge.ide.data.PreferencesManager
import com.droidforge.ide.databinding.ActivityKeystoreBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Locale

class KeystoreActivity : AppCompatActivity() {

    private lateinit var binding: ActivityKeystoreBinding
    private lateinit var prefs: PreferencesManager
    private lateinit var keystoreManager: KeystoreManager
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        promptImportKeystoreDetails(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityKeystoreBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PreferencesManager(this)
        keystoreManager = KeystoreManager(prefs)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnCreateKeystore.setOnClickListener { showCreateKeystoreDialog() }
        binding.btnImportKeystore.setOnClickListener { importLauncher.launch(arrayOf("*/*")) }

        refresh()
    }

    private fun refresh() {
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { keystoreManager.getAllKeystores() }
            val active = withContext(Dispatchers.IO) { keystoreManager.getActiveKeystore() }
            val loaded = withContext(Dispatchers.IO) { runCatching { keystoreManager.loadSigningKey(active) }.getOrNull() }

            binding.tvActiveKeyInfo.text = if (loaded != null) {
                "Tên: ${loaded.config.displayName}\n" +
                    "Alias: ${loaded.config.alias}\n" +
                    "Subject: ${loaded.subjectDn}\n" +
                    "Hết hạn: ${dateFmt.format(loaded.validUntil)}\n" +
                    "SHA-1: ${loaded.sha1}\n" +
                    "SHA-256: ${loaded.sha256.take(47)}…"
            } else {
                "Không thể tải keystore '${active.displayName}'"
            }

            binding.llKeystoreList.removeAllViews()
            all.forEach { ks ->
                val isActive = ks.id == active.id
                val card = MaterialCardView(this@KeystoreActivity).apply {
                    setCardBackgroundColor(ContextCompat.getColor(context, R.color.ide_surface))
                    strokeColor = ContextCompat.getColor(context, if (isActive) R.color.ide_primary else R.color.ide_border)
                    strokeWidth = if (isActive) 3 else 1
                    radius = 24f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = 20 }
                }
                val inner = LinearLayout(this@KeystoreActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(36, 28, 36, 28)
                }
                inner.addView(TextView(this@KeystoreActivity).apply {
                    text = (if (isActive) "✓ " else "") + ks.displayName
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, if (isActive) R.color.ide_primary else R.color.ide_text_primary))
                })
                inner.addView(TextView(this@KeystoreActivity).apply {
                    text = "Alias: ${ks.alias} • ${if (ks.isDebug) "Debug" else "Release"}"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.ide_text_secondary))
                })
                val row = LinearLayout(this@KeystoreActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 16, 0, 0)
                }
                if (!isActive) {
                    row.addView(MaterialButton(this@KeystoreActivity).apply {
                        text = "Sử dụng"
                        setOnClickListener {
                            prefs.activeKeystoreId = ks.id
                            refresh()
                        }
                    })
                }
                if (!ks.isDebug) {
                    row.addView(MaterialButton(this@KeystoreActivity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                        text = "Xóa"
                        setTextColor(ContextCompat.getColor(context, R.color.ide_error))
                        setOnClickListener {
                            keystoreManager.deleteKeystore(ks.id)
                            refresh()
                        }
                    })
                }
                inner.addView(row)
                card.addView(inner)
                binding.llKeystoreList.addView(card)
            }
        }
    }

    private fun showCreateKeystoreDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        fun field(hintText: String, defaultText: String = ""): EditText = EditText(this).apply {
            hint = hintText
            setText(defaultText)
            form.addView(this)
        }
        val etName = field("Tên gợi nhớ (vd: Release Prod)", "Release Key")
        val etAlias = field("Alias", "releasekey")
        val etStorePass = field("Store Password (≥ 6 ký tự)", "")
        val etKeyPass = field("Key Password (để trống = giống Store)", "")
        val etCn = field("Họ tên / Tên app (CN)", "DroidForge Developer")
        val etOrg = field("Tổ chức (O)", "My Studio")
        val etCountry = field("Mã quốc gia (C)", "VN")
        val etYears = field("Thời hạn (năm)", "25")

        val scroll = ScrollView(this).apply { addView(form) }

        MaterialAlertDialogBuilder(this)
            .setTitle("Tạo Release Keystore (PKCS12 / RSA-2048)")
            .setView(scroll)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_create) { _, _ ->
                val storePass = etStorePass.text.toString()
                if (storePass.length < 6) {
                    Toast.makeText(this, "Mật khẩu phải từ 6 ký tự trở lên", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val keyPass = etKeyPass.text.toString().ifBlank { storePass }
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            keystoreManager.createReleaseKeystore(
                                displayName = etName.text.toString(),
                                alias = etAlias.text.toString().ifBlank { "releasekey" },
                                storePassword = storePass,
                                keyPassword = keyPass,
                                commonName = etCn.text.toString(),
                                organization = etOrg.text.toString(),
                                orgUnit = "Android",
                                locality = "Ho Chi Minh",
                                state = "VN",
                                country = etCountry.text.toString(),
                                validityYears = etYears.text.toString().toIntOrNull() ?: 25
                            )
                        }
                    }
                    result.onSuccess {
                        Toast.makeText(this@KeystoreActivity, "Đã tạo keystore: ${it.displayName}", Toast.LENGTH_SHORT).show()
                        refresh()
                    }.onFailure {
                        Toast.makeText(this@KeystoreActivity, "Lỗi tạo keystore: ${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    private fun promptImportKeystoreDetails(uri: android.net.Uri) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        fun field(hintText: String, defaultText: String = ""): EditText = EditText(this).apply {
            hint = hintText
            setText(defaultText)
            form.addView(this)
        }
        val etName = field("Tên gợi nhớ", "Imported Key")
        val etAlias = field("Alias (để trống = tự dò)")
        val etStorePass = field("Store Password")
        val etKeyPass = field("Key Password (để trống = giống Store)")

        MaterialAlertDialogBuilder(this)
            .setTitle("Nhập Keystore (.jks / .keystore / .p12)")
            .setView(form)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton("Nhập") { _, _ ->
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val file = File(DroidForgeApp.instance.keystoresDir, "imported_${System.currentTimeMillis()}.keystore")
                            contentResolver.openInputStream(uri)?.use { input ->
                                FileOutputStream(file).use { input.copyTo(it) }
                            } ?: error("Không đọc được tệp keystore")
                            val sp = etStorePass.text.toString()
                            val kp = etKeyPass.text.toString().ifBlank { sp }
                            keystoreManager.registerImportedKeystore(
                                displayName = etName.text.toString().ifBlank { "Imported Key" },
                                copiedFile = file,
                                alias = etAlias.text.toString(),
                                storePassword = sp,
                                keyPassword = kp
                            )
                        }
                    }
                    res.onSuccess {
                        Toast.makeText(this@KeystoreActivity, "Nhập keystore thành công!", Toast.LENGTH_SHORT).show()
                        refresh()
                    }.onFailure {
                        Toast.makeText(this@KeystoreActivity, "Lỗi nhập keystore: ${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }
}
