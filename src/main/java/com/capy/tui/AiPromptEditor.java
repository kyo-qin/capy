package com.capy.tui;

import com.capy.util.DisplayWidthUtils;

/** AI 输入框的文本和光标位置。 */
public final class AiPromptEditor {

    private final StringBuilder text = new StringBuilder();
    private int cursor;
    private int preferredColumn = -1;

    public String getText() {
        return text.toString();
    }

    public int getCursor() {
        return cursor;
    }

    void setText(String value) {
        text.setLength(0);
        moveTo(0);
        if (value != null) {
            insert(value);
        }
    }

    void insert(String value) {
        text.insert(cursor, value);
        moveTo(cursor + value.length());
    }

    void backspace() {
        if (cursor > 0) {
            int start = text.offsetByCodePoints(cursor, -1);
            text.delete(start, cursor);
            moveTo(start);
        }
    }

    void delete() {
        if (cursor < text.length()) {
            text.delete(cursor, text.offsetByCodePoints(cursor, 1));
            preferredColumn = -1;
        }
    }

    void moveLeft() {
        if (cursor > 0) {
            moveTo(text.offsetByCodePoints(cursor, -1));
        }
    }

    void moveRight() {
        if (cursor < text.length()) {
            moveTo(text.offsetByCodePoints(cursor, 1));
        }
    }

    void moveToLineStart() {
        moveTo(lineStart(cursor));
    }

    void moveToLineEnd() {
        moveTo(lineEnd(cursor));
    }

    void moveVertically(int direction) {
        int start = lineStart(cursor);
        int end = lineEnd(cursor);
        if ((direction < 0 && start == 0) || (direction > 0 && end == text.length())) {
            return;
        }
        if (preferredColumn < 0) {
            preferredColumn = DisplayWidthUtils.displayWidth(text.substring(start, cursor));
        }
        int target = direction < 0 ? lineStart(start - 1) : end + 1;
        int targetEnd = direction < 0 ? start - 1 : lineEnd(target);
        int column = 0;
        while (target < targetEnd) {
            int next = text.offsetByCodePoints(target, 1);
            int width = DisplayWidthUtils.displayWidth(text.substring(target, next));
            if (column + width > preferredColumn) {
                break;
            }
            column += width;
            target = next;
        }
        cursor = target;
    }

    private int lineStart(int position) {
        return text.lastIndexOf("\n", position - 1) + 1;
    }

    private int lineEnd(int position) {
        int end = text.indexOf("\n", position);
        return end < 0 ? text.length() : end;
    }

    private void moveTo(int position) {
        cursor = position;
        preferredColumn = -1;
    }
}
