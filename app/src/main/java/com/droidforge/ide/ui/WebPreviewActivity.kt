package com.droidforge.ide.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.droidforge.ide.databinding.ActivityWebPreviewBinding
import java.io.File

class WebPreviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebPreviewBinding
    private val consoleLines = mutableListOf<String>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebPreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val htmlPath = intent.getStringExtra(EXTRA_HTML_PATH)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "WebView Preview"

        binding.toolbar.title = title
        binding.toolbar.setNavigationOnClickListener { finish() }

        val file = htmlPath?.let { File(it) }
        if (file == null || !file.exists()) {
            Toast.makeText(this, "Không tìm thấy index.html", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
        }
        binding.webView.webViewClient = WebViewClient()
        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                consoleLines.add("[${msg.messageLevel()}] ${msg.message()} (:${msg.lineNumber()})")
                if (consoleLines.size > 40) consoleLines.removeAt(0)
                binding.tvConsole.text = consoleLines.joinToString("\n")
                return true
            }
        }
        binding.webView.addJavascriptInterface(PreviewBridge(), "Android")
        binding.webView.loadUrl("file://${file.absolutePath}")

        binding.btnReload.setOnClickListener {
            consoleLines.clear()
            binding.tvConsole.text = "Đang tải lại…"
            binding.webView.reload()
        }
    }

    inner class PreviewBridge {
        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread { Toast.makeText(this@WebPreviewActivity, message, Toast.LENGTH_SHORT).show() }
        }
    }

    companion object {
        const val EXTRA_HTML_PATH = "extra_html_path"
        const val EXTRA_TITLE = "extra_title"
    }
}
