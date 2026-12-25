package com.droidforge.ide.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.util.Xml
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.droidforge.ide.R
import com.droidforge.ide.databinding.ActivityLayoutEditorBinding
import com.droidforge.ide.editor.IdeDarkColorScheme
import com.droidforge.ide.editor.RegexSyntaxLanguage
import com.droidforge.ide.editor.SyntaxKind
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader

data class UiNode(
    val tag: String,
    val attrs: MutableMap<String, String> = linkedMapOf(),
    val children: MutableList<UiNode> = mutableListOf(),
    var parent: UiNode? = null
)

class LayoutEditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLayoutEditorBinding
    private lateinit var xmlFile: File
    private var rootNode: UiNode = defaultRoot()
    private var selectedNode: UiNode? = null
    private var codeMode = false
    private var idCounter = 1

    private val paletteWidgets = listOf(
        "TextView", "Button", "EditText", "ImageView",
        "CheckBox", "Switch", "ProgressBar", "LinearLayout", "FrameLayout", "WebView"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLayoutEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val path = intent.getStringExtra(EXTRA_XML_PATH)
        xmlFile = path?.let { File(it) } ?: run {
            finish()
            return
        }

        binding.toolbar.subtitle = xmlFile.name
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.xmlCodeEditor.apply {
            colorScheme = IdeDarkColorScheme()
            setEditorLanguage(RegexSyntaxLanguage(SyntaxKind.XML))
            typefaceText = Typeface.MONOSPACE
            setTextSize(13f)
        }

        setupPalette()
        setupActions()

        loadXmlFromDisk()
        renderCanvas()
    }

    private fun setupPalette() {
        paletteWidgets.forEach { widget ->
            val chip = Chip(this).apply {
                text = "+ $widget"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.ide_text_primary))
                setChipBackgroundColorResource(R.color.ide_elevated)
                setChipStrokeColorResource(R.color.ide_border)
                chipStrokeWidth = 1f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 10 }
                setOnClickListener { addWidget(widget) }
            }
            binding.paletteBar.addView(chip)
        }
    }

    private fun setupActions() {
        binding.btnToggleMode.setOnClickListener {
            if (!codeMode) {
                binding.xmlCodeEditor.setText(serializeXml(rootNode))
                codeMode = true
                binding.btnToggleMode.text = "Design"
                binding.designContainer.visibility = View.GONE
                binding.paletteScroll.visibility = View.GONE
                binding.inspectorBar.visibility = View.GONE
                binding.xmlCodeEditor.visibility = View.VISIBLE
            } else {
                val parsed = parseXml(binding.xmlCodeEditor.text.toString())
                if (parsed != null) {
                    rootNode = parsed
                    selectedNode = rootNode
                } else {
                    Toast.makeText(this, "XML chưa hợp lệ, giữ nguyên cây cũ.", Toast.LENGTH_SHORT).show()
                }
                codeMode = false
                binding.btnToggleMode.text = "XML"
                binding.xmlCodeEditor.visibility = View.GONE
                binding.designContainer.visibility = View.VISIBLE
                binding.paletteScroll.visibility = View.VISIBLE
                binding.inspectorBar.visibility = View.VISIBLE
                renderCanvas()
            }
        }

        binding.btnSaveXml.setOnClickListener {
            val content = if (codeMode) binding.xmlCodeEditor.text.toString() else serializeXml(rootNode)
            runCatching {
                xmlFile.writeText(content)
                Toast.makeText(this, "Đã lưu ${xmlFile.name}", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "Lỗi lưu XML: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }

        binding.btnEditProps.setOnClickListener {
            val node = selectedNode ?: return@setOnClickListener
            showPropertyDialog(node)
        }

        binding.btnDeleteNode.setOnClickListener {
            val node = selectedNode ?: return@setOnClickListener
            val parent = node.parent ?: run {
                Toast.makeText(this, "Không thể xóa layout gốc", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            parent.children.remove(node)
            selectedNode = parent
            renderCanvas()
        }

        binding.btnMoveUp.setOnClickListener { moveSelected(-1) }
        binding.btnMoveDown.setOnClickListener { moveSelected(1) }
    }

    private fun moveSelected(delta: Int) {
        val node = selectedNode ?: return
        val parent = node.parent ?: return
        val idx = parent.children.indexOf(node)
        val target = idx + delta
        if (idx >= 0 && target in parent.children.indices) {
            parent.children.removeAt(idx)
            parent.children.add(target, node)
            renderCanvas()
        }
    }

    private fun addWidget(tag: String) {
        val targetContainer = when {
            selectedNode != null && isContainer(selectedNode!!.tag) -> selectedNode!!
            selectedNode?.parent != null -> selectedNode!!.parent!!
            else -> rootNode
        }
        val id = "${tag.lowercase()}_${idCounter++}"
        val attrs = linkedMapOf(
            "android:id" to "@+id/$id",
            "android:layout_width" to if (tag in listOf("EditText", "LinearLayout", "FrameLayout", "WebView", "ProgressBar")) "match_parent" else "wrap_content",
            "android:layout_height" to if (tag in listOf("FrameLayout", "WebView")) "160dp" else "wrap_content",
            "android:layout_marginTop" to "12dp"
        )
        when (tag) {
            "TextView" -> {
                attrs["android:text"] = "TextView mới"
                attrs["android:textColor"] = "#E6EDF3"
                attrs["android:textSize"] = "16sp"
            }
            "Button" -> {
                attrs["android:text"] = "Nút bấm"
                attrs["android:backgroundTint"] = "#4C8DFF"
                attrs["android:textColor"] = "#FFFFFF"
            }
            "EditText" -> {
                attrs["android:hint"] = "Nhập nội dung…"
                attrs["android:textColor"] = "#E6EDF3"
            }
            "CheckBox", "Switch" -> {
                attrs["android:text"] = tag
                attrs["android:textColor"] = "#E6EDF3"
            }
            "LinearLayout" -> {
                attrs["android:orientation"] = "vertical"
                attrs["android:padding"] = "12dp"
                attrs["android:background"] = "#161B22"
            }
            "FrameLayout" -> {
                attrs["android:background"] = "#161B22"
                attrs["android:padding"] = "8dp"
            }
        }
        val newNode = UiNode(tag, attrs, parent = targetContainer)
        targetContainer.children.add(newNode)
        selectedNode = newNode
        renderCanvas()
    }

    private fun showPropertyDialog(node: UiNode) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val keys = listOf(
            "android:id",
            "android:text",
            "android:hint",
            "android:layout_width",
            "android:layout_height",
            "android:textSize",
            "android:textColor",
            "android:background",
            "android:backgroundTint",
            "android:padding",
            "android:layout_marginTop",
            "android:orientation",
            "android:gravity"
        )
        val inputs = linkedMapOf<String, EditText>()
        keys.forEach { k ->
            val label = TextView(this).apply {
                text = k
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.ide_text_secondary))
                setPadding(0, 10, 0, 0)
            }
            val et = EditText(this).apply {
                setText(node.attrs[k].orEmpty())
                textSize = 13f
            }
            form.addView(label)
            form.addView(et)
            inputs[k] = et
        }

        val scroll = ScrollView(this).apply { addView(form) }

        MaterialAlertDialogBuilder(this)
            .setTitle("Thuộc tính: ${node.tag}")
            .setView(scroll)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_apply) { _, _ ->
                inputs.forEach { (k, et) ->
                    val v = et.text.toString().trim()
                    if (v.isBlank()) node.attrs.remove(k) else node.attrs[k] = v
                }
                renderCanvas()
            }
            .show()
    }

    private fun renderCanvas() {
        binding.phoneFrame.removeAllViews()
        val view = buildPreviewView(rootNode, isRoot = true)
        binding.phoneFrame.addView(view)

        val sel = selectedNode
        binding.tvSelectedNode.text = if (sel != null) {
            val id = sel.attrs["android:id"]?.substringAfter("/") ?: "no-id"
            "${sel.tag} (#$id)"
        } else "Chưa chọn"
    }

    private fun buildPreviewView(node: UiNode, isRoot: Boolean): View {
        val isSelected = node === selectedNode
        val view: View = when (node.tag) {
            "LinearLayout", "androidx.appcompat.widget.LinearLayoutCompat" -> LinearLayout(this).apply {
                orientation = if (node.attrs["android:orientation"] == "horizontal") LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                if (node.attrs["android:gravity"]?.contains("center") == true) gravity = Gravity.CENTER
                node.children.forEach { child -> addView(buildPreviewView(child, false)) }
            }
            "FrameLayout", "ScrollView", "androidx.constraintlayout.widget.ConstraintLayout" -> FrameLayout(this).apply {
                node.children.forEach { child -> addView(buildPreviewView(child, false)) }
            }
            "TextView" -> TextView(this).apply {
                text = node.attrs["android:text"] ?: "TextView"
                textSize = parseSp(node.attrs["android:textSize"], 14f)
                setTextColor(parseColorSafe(node.attrs["android:textColor"], 0xFFE6EDF3.toInt()))
                if (node.attrs["android:textStyle"]?.contains("bold") == true) setTypeface(typeface, Typeface.BOLD)
            }
            "Button" -> Button(this).apply {
                text = node.attrs["android:text"] ?: "Button"
                isAllCaps = false
                setTextColor(parseColorSafe(node.attrs["android:textColor"], Color.WHITE))
                node.attrs["android:backgroundTint"]?.let {
                    setBackgroundColor(parseColorSafe(it, 0xFF4C8DFF.toInt()))
                }
            }
            "EditText" -> EditText(this).apply {
                hint = node.attrs["android:hint"] ?: "Nhập văn bản…"
                setText(node.attrs["android:text"].orEmpty())
                setTextColor(parseColorSafe(node.attrs["android:textColor"], 0xFFE6EDF3.toInt()))
                setHintTextColor(0xFF6E7681.toInt())
                isEnabled = false
            }
            "CheckBox" -> CheckBox(this).apply {
                text = node.attrs["android:text"] ?: "CheckBox"
                setTextColor(parseColorSafe(node.attrs["android:textColor"], 0xFFE6EDF3.toInt()))
                isClickable = false
            }
            "Switch" -> Switch(this).apply {
                text = node.attrs["android:text"] ?: "Switch"
                setTextColor(parseColorSafe(node.attrs["android:textColor"], 0xFFE6EDF3.toInt()))
                isClickable = false
            }
            "ProgressBar" -> ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                progress = 60
                max = 100
            }
            "ImageView" -> ImageView(this).apply {
                setImageResource(R.drawable.ic_apk)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                minimumHeight = dp(64)
                minimumWidth = dp(64)
            }
            "WebView" -> TextView(this).apply {
                text = "🌐 WebView Preview Area"
                gravity = Gravity.CENTER
                setTextColor(0xFF79C0FF.toInt())
                setBackgroundColor(0xFF161B22.toInt())
            }
            else -> TextView(this).apply {
                text = "<${node.tag}>"
                setTextColor(0xFF9BA7B4.toInt())
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
        }

        val w = if (isRoot) ViewGroup.LayoutParams.MATCH_PARENT else parseDim(node.attrs["android:layout_width"], ViewGroup.LayoutParams.WRAP_CONTENT)
        val h = if (isRoot) dp(516) else parseDim(node.attrs["android:layout_height"], ViewGroup.LayoutParams.WRAP_CONTENT)
        val lp = LinearLayout.LayoutParams(w, h).apply {
            topMargin = parsePx(node.attrs["android:layout_marginTop"], 0)
            bottomMargin = parsePx(node.attrs["android:layout_marginBottom"], 0)
        }
        view.layoutParams = lp

        val pad = parsePx(node.attrs["android:padding"], if (isRoot) dp(16) else 0)
        view.setPadding(pad, pad, pad, pad)

        val bgColor = parseColorSafe(node.attrs["android:background"], if (isRoot) 0xFF0D1117.toInt() else Color.TRANSPARENT)
        if (isSelected) {
            view.background = GradientDrawable().apply {
                setColor(bgColor)
                setStroke(dp(2), 0xFF4C8DFF.toInt())
                cornerRadius = dp(6).toFloat()
            }
        } else if (bgColor != Color.TRANSPARENT || isRoot) {
            view.setBackgroundColor(bgColor)
        }

        view.setOnClickListener {
            selectedNode = node
            renderCanvas()
        }
        return view
    }

    private fun loadXmlFromDisk() {
        val parsed = runCatching { parseXml(xmlFile.readText()) }.getOrNull()
        rootNode = parsed ?: defaultRoot()
        selectedNode = rootNode
    }

    private fun parseXml(xml: String): UiNode? {
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(StringReader(xml))
            val stack = ArrayDeque<UiNode>()
            var root: UiNode? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val attrs = linkedMapOf<String, String>()
                        for (i in 0 until parser.attributeCount) {
                            val name = parser.getAttributeName(i)
                            val value = parser.getAttributeValue(i)
                            attrs[name] = value
                        }
                        val node = UiNode(parser.name, attrs)
                        if (stack.isEmpty()) {
                            root = node
                        } else {
                            val parent = stack.last()
                            node.parent = parent
                            parent.children.add(node)
                        }
                        stack.addLast(node)
                    }
                    XmlPullParser.END_TAG -> {
                        if (stack.isNotEmpty()) stack.removeLast()
                    }
                }
                event = parser.next()
            }
            root
        }.getOrNull()
    }

    private fun serializeXml(root: UiNode): String = buildString {
        appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
        fun writeNode(node: UiNode, indent: Int, isRoot: Boolean) {
            val pad = "    ".repeat(indent)
            append(pad).append("<").append(node.tag)
            if (isRoot && node.attrs.keys.none { it == "xmlns:android" }) {
                append("\n").append(pad).append("""    xmlns:android="http://schemas.android.com/apk/res/android"""")
            }
            node.attrs.forEach { (k, v) ->
                val escaped = v.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
                append("\n").append(pad).append("    ").append(k).append("=\"").append(escaped).append("\"")
            }
            if (node.children.isEmpty()) {
                append(" />\n")
            } else {
                append(">\n\n")
                node.children.forEach { child ->
                    writeNode(child, indent + 1, false)
                    append("\n")
                }
                append(pad).append("</").append(node.tag).append(">\n")
            }
        }
        writeNode(root, 0, true)
    }

    private fun defaultRoot() = UiNode(
        tag = "LinearLayout",
        attrs = linkedMapOf(
            "android:layout_width" to "match_parent",
            "android:layout_height" to "match_parent",
            "android:orientation" to "vertical",
            "android:padding" to "16dp",
            "android:background" to "#0D1117"
        )
    )

    private fun isContainer(tag: String) =
        tag in listOf("LinearLayout", "FrameLayout", "ScrollView", "androidx.constraintlayout.widget.ConstraintLayout")

    private fun parseDim(value: String?, fallback: Int): Int = when (value) {
        "match_parent", "fill_parent" -> ViewGroup.LayoutParams.MATCH_PARENT
        "wrap_content", null -> fallback
        else -> parsePx(value, fallback)
    }

    private fun parsePx(value: String?, fallback: Int): Int {
        if (value == null) return fallback
        val num = value.replace("dp", "").replace("sp", "").replace("px", "").trim().toFloatOrNull() ?: return fallback
        return dp(num.toInt())
    }

    private fun parseSp(value: String?, fallback: Float): Float =
        value?.replace("sp", "")?.replace("dp", "")?.trim()?.toFloatOrNull() ?: fallback

    private fun parseColorSafe(value: String?, fallback: Int): Int =
        if (!value.isNullOrBlank() && value.startsWith("#")) runCatching { Color.parseColor(value) }.getOrDefault(fallback) else fallback

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    companion object {
        const val EXTRA_XML_PATH = "extra_xml_path"
    }
}
