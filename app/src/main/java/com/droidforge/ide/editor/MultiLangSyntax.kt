package com.droidforge.ide.editor

import android.os.Bundle
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.SimpleAnalyzeManager
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.TextStyle
import io.github.rosemoe.sora.langs.java.JavaLanguage
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import java.io.File
import java.util.regex.Pattern

enum class SyntaxKind {
    KOTLIN, XML, HTML, CSS, JS, JSON, GRADLE, YAML, PLAIN
}

object LanguageFactory {

    fun forFile(file: File): Language = when (file.extension.lowercase()) {
        "java" -> JavaLanguage()
        "kt", "kts" -> if (file.name.endsWith(".gradle.kts")) RegexSyntaxLanguage(SyntaxKind.GRADLE) else RegexSyntaxLanguage(SyntaxKind.KOTLIN)
        "xml" -> RegexSyntaxLanguage(SyntaxKind.XML)
        "html", "htm" -> RegexSyntaxLanguage(SyntaxKind.HTML)
        "css" -> RegexSyntaxLanguage(SyntaxKind.CSS)
        "js", "mjs", "ts" -> RegexSyntaxLanguage(SyntaxKind.JS)
        "json" -> RegexSyntaxLanguage(SyntaxKind.JSON)
        "gradle", "groovy" -> RegexSyntaxLanguage(SyntaxKind.GRADLE)
        "yml", "yaml" -> RegexSyntaxLanguage(SyntaxKind.YAML)
        else -> EmptyLanguage()
    }
}

class RegexSyntaxLanguage(private val kind: SyntaxKind) : EmptyLanguage() {

    private val analyzer = RegexAnalyzeManager(kind)

    override fun getAnalyzeManager(): AnalyzeManager = analyzer

    override fun getInterruptionLevel(): Int = Language.INTERRUPTION_LEVEL_SLIGHT

    override fun getIndentAdvance(content: ContentReference, line: Int, column: Int): Int {
        val text = content.getLine(line).subSequence(0, column.coerceAtMost(content.getColumnCount(line))).toString()
        val trimmed = text.trimEnd()
        return when {
            trimmed.endsWith("{") || trimmed.endsWith("(") -> 4
            kind == SyntaxKind.XML || kind == SyntaxKind.HTML ->
                if (trimmed.endsWith(">") && !trimmed.endsWith("/>") && !trimmed.startsWith("</")) 2 else 0
            else -> 0
        }
    }

    override fun useTab(): Boolean = false

    private class RegexAnalyzeManager(private val kind: SyntaxKind) : SimpleAnalyzeManager<Unit>() {

        private val patterns: List<Pair<Pattern, Long>> = buildRules(kind)

        override fun analyze(text: StringBuilder, delegate: Delegate<Unit>): Styles {
            val styles = Styles()
            val colors = MappedSpans.Builder(16)
            val lines = text.toString().split('\n')
            val normalStyle = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL)

            for (lineIndex in lines.indices) {
                if (delegate.isCancelled) break
                val line = lines[lineIndex]
                if (line.isEmpty()) {
                    colors.addIfNeeded(lineIndex, 0, normalStyle)
                    continue
                }
                val colorArray = LongArray(line.length) { normalStyle }
                val occupied = BooleanArray(line.length)

                for ((pattern, style) in patterns) {
                    val matcher = pattern.matcher(line)
                    while (matcher.find()) {
                        val start = matcher.start()
                        val end = matcher.end().coerceAtMost(line.length)
                        if (start >= end) continue
                        var blocked = false
                        for (k in start until end) {
                            if (occupied[k]) {
                                blocked = true
                                break
                            }
                        }
                        if (!blocked) {
                            for (k in start until end) {
                                colorArray[k] = style
                                occupied[k] = true
                            }
                        }
                    }
                }

                var lastStyle = -1L
                for (col in colorArray.indices) {
                    val st = colorArray[col]
                    if (st != lastStyle) {
                        colors.add(lineIndex, SpanFactory.obtain(col, st))
                        lastStyle = st
                    }
                }
            }

            colors.determine(lines.size)
            styles.spans = colors.build()
            return styles
        }

        private fun buildRules(kind: SyntaxKind): List<Pair<Pattern, Long>> {
            val kw = TextStyle.makeStyle(EditorColorScheme.KEYWORD, 0, true, false, false)
            val str = TextStyle.makeStyle(EditorColorScheme.LITERAL)
            val cmt = TextStyle.makeStyle(EditorColorScheme.COMMENT, 0, false, true, false)
            val num = TextStyle.makeStyle(EditorColorScheme.IDENTIFIER_VAR)
            val ann = TextStyle.makeStyle(EditorColorScheme.ANNOTATION)
            val tag = TextStyle.makeStyle(EditorColorScheme.HTML_TAG)
            val attr = TextStyle.makeStyle(EditorColorScheme.ATTRIBUTE_NAME)
            val fn = TextStyle.makeStyle(EditorColorScheme.FUNCTION_NAME)

            return when (kind) {
                SyntaxKind.KOTLIN -> listOf(
                    Pattern.compile("//.*") to cmt,
                    Pattern.compile("/\\*.*?\\*/") to cmt,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("'(?:\\\\.|[^'\\\\])*'") to str,
                    Pattern.compile("@[A-Za-z_][A-Za-z0-9_]*") to ann,
                    Pattern.compile("\\b(package|import|class|interface|object|fun|val|var|override|private|public|protected|internal|open|abstract|data|sealed|enum|if|else|when|for|while|do|return|try|catch|finally|throw|true|false|null|this|super|is|as|in|companion|by|lateinit|suspend|const|init|Unit|Boolean|Int|Long|Double|Float|String)\\b") to kw,
                    Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*(?=\\s*\\()") to fn,
                    Pattern.compile("\\b\\d+(?:\\.\\d+)?[fFL]?\\b") to num
                )
                SyntaxKind.GRADLE -> listOf(
                    Pattern.compile("//.*") to cmt,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("'(?:\\\\.|[^'\\\\])*'") to str,
                    Pattern.compile("\\b(plugins|id|version|apply|false|true|android|defaultConfig|buildTypes|buildFeatures|compileOptions|kotlinOptions|dependencies|implementation|testImplementation|coreLibraryDesugaring|platform|include|rootProject|repositories|google|mavenCentral|gradlePluginPortal)\\b") to kw,
                    Pattern.compile("\\b\\d+(?:\\.\\d+)*\\b") to num
                )
                SyntaxKind.XML, SyntaxKind.HTML -> listOf(
                    Pattern.compile("<!--.*?-->") to cmt,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("</?[A-Za-z][A-Za-z0-9_.:-]*|/?>") to tag,
                    Pattern.compile("\\b[a-zA-Z_:][a-zA-Z0-9_.:-]*(?=\\s*=)") to attr
                )
                SyntaxKind.CSS -> listOf(
                    Pattern.compile("/\\*.*?\\*/") to cmt,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("'(?:\\\\.|[^'\\\\])*'") to str,
                    Pattern.compile("#[0-9a-fA-F]{3,8}\\b") to num,
                    Pattern.compile("\\b[a-z-]+(?=\\s*:)") to attr,
                    Pattern.compile("\\b\\d+(?:\\.\\d+)?(?:px|em|rem|vh|vw|%|s|ms)?\\b") to num,
                    Pattern.compile("[.#][A-Za-z_-][A-Za-z0-9_-]*") to tag
                )
                SyntaxKind.JS -> listOf(
                    Pattern.compile("//.*") to cmt,
                    Pattern.compile("/\\*.*?\\*/") to cmt,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("'(?:\\\\.|[^'\\\\])*'") to str,
                    Pattern.compile("`[^`]*`") to str,
                    Pattern.compile("\\b(const|let|var|function|return|if|else|for|while|switch|case|break|continue|class|new|import|export|from|async|await|try|catch|finally|throw|true|false|null|undefined|this|window|document|console)\\b") to kw,
                    Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*(?=\\s*\\()") to fn,
                    Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b") to num
                )
                SyntaxKind.JSON -> listOf(
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"(?=\\s*:)") to attr,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("\\b(true|false|null)\\b") to kw,
                    Pattern.compile("-?\\b\\d+(?:\\.\\d+)?\\b") to num
                )
                SyntaxKind.YAML -> listOf(
                    Pattern.compile("#.*") to cmt,
                    Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"") to str,
                    Pattern.compile("'(?:\\\\.|[^'\\\\])*'") to str,
                    Pattern.compile("^[ \\t-]*[A-Za-z0-9_.-]+(?=\\s*:)") to attr,
                    Pattern.compile("\\b(true|false|null|on|off|yes|no)\\b") to kw
                )
                SyntaxKind.PLAIN -> emptyList()
            }
        }
    }
}
