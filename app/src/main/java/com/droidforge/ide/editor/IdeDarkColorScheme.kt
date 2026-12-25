package com.droidforge.ide.editor

import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/**
 * GitHub Dark / VS Code Dark Modern inspired color scheme for Sora Editor.
 */
class IdeDarkColorScheme : EditorColorScheme() {
    init {
        setColor(WHOLE_BACKGROUND, 0xFF0D1117.toInt())
        setColor(TEXT_NORMAL, 0xFFE6EDF3.toInt())
        setColor(LINE_NUMBER_BACKGROUND, 0xFF0D1117.toInt())
        setColor(LINE_NUMBER, 0xFF5A6577.toInt())
        setColor(LINE_NUMBER_CURRENT, 0xFFE6EDF3.toInt())
        setColor(LINE_DIVIDER, 0xFF21262D.toInt())
        setColor(CURRENT_LINE, 0xFF161B22.toInt())
        setColor(SELECTION_INSERT, 0xFF4C8DFF.toInt())
        setColor(SELECTION_HANDLE, 0xFF4C8DFF.toInt())
        setColor(SELECTED_TEXT_BACKGROUND, 0xFF264F78.toInt())
        setColor(MATCHED_TEXT_BACKGROUND, 0xFF3E4451.toInt())
        setColor(BLOCK_LINE, 0xFF2D333B.toInt())
        setColor(BLOCK_LINE_CURRENT, 0xFF4C8DFF.toInt())
        setColor(SCROLL_BAR_THUMB, 0xFF303846.toInt())
        setColor(SCROLL_BAR_THUMB_PRESSED, 0xFF4C8DFF.toInt())
        setColor(SCROLL_BAR_TRACK, 0x00000000)
        setColor(HIGHLIGHTED_DELIMITERS_FOREGROUND, 0xFFFFD166.toInt())
        setColor(HIGHLIGHTED_DELIMITERS_BACKGROUND, 0x33FFD166)
        setColor(HIGHLIGHTED_DELIMITERS_UNDERLINE, 0x00000000)

        // Syntax colors
        setColor(KEYWORD, 0xFFFF7B72.toInt())
        setColor(OPERATOR, 0xFF79C0FF.toInt())
        setColor(COMMENT, 0xFF8B949E.toInt())
        setColor(LITERAL, 0xFFA5D6FF.toInt())
        setColor(FUNCTION_NAME, 0xFFD2A8FF.toInt())
        setColor(IDENTIFIER_NAME, 0xFFE6EDF3.toInt())
        setColor(IDENTIFIER_VAR, 0xFFFFA657.toInt())
        setColor(ANNOTATION, 0xFF7EE787.toInt())
        setColor(HTML_TAG, 0xFF7EE787.toInt())
        setColor(ATTRIBUTE_NAME, 0xFF79C0FF.toInt())
        setColor(ATTRIBUTE_VALUE, 0xFFA5D6FF.toInt())

        // Completion popup
        setColor(COMPLETION_WND_BACKGROUND, 0xFF161B22.toInt())
        setColor(COMPLETION_WND_CORNER, 0xFF303846.toInt())
        setColor(COMPLETION_WND_ITEM_CURRENT, 0xFF1F2D45.toInt())
        setColor(COMPLETION_WND_TEXT_PRIMARY, 0xFFE6EDF3.toInt())
        setColor(COMPLETION_WND_TEXT_SECONDARY, 0xFF8B949E.toInt())
    }
}
