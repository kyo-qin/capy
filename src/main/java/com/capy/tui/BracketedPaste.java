package com.capy.tui;

import com.googlecode.lanterna.input.BasicCharacterPattern;
import com.googlecode.lanterna.input.CharacterPattern;
import com.googlecode.lanterna.input.InputDecoder;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;

import java.util.ArrayList;
import java.util.List;

/** 将终端标记的整段粘贴转换为一次输入事件。 */
final class BracketedPaste implements CharacterPattern {

    private static final String END = "\u001b[201~";
    private static final KeyStroke IN_PROGRESS = new KeyStroke(KeyType.Unknown);
    private static final CharacterPattern START =
            new BasicCharacterPattern(IN_PROGRESS, "\u001b[200~".toCharArray());

    private StringBuilder text;
    private int endPrefix;

    static void install(InputDecoder decoder) {
        BracketedPaste paste = new BracketedPaste();
        List<CharacterPattern> patterns = new ArrayList<CharacterPattern>();
        for (CharacterPattern pattern : decoder.getPatterns()) {
            decoder.removePattern(pattern);
            patterns.add(chars -> paste.text == null ? pattern.match(chars) : null);
        }
        patterns.add(paste);
        decoder.addProfile(() -> patterns);
    }

    static void setEnabled(boolean enabled) {
        System.out.print(enabled ? "\u001b[?2004h" : "\u001b[?2004l");
        System.out.flush();
    }

    @Override
    public Matching match(List<Character> chars) {
        if (text == null) {
            Matching start = START.match(chars);
            if (start != null && start.fullMatch != null) {
                text = new StringBuilder();
            }
            return start;
        }

        // 粘贴期间只消费原始字符，避免回车、制表符和控制键触发界面操作。
        char ch = chars.get(0);
        if (ch == END.charAt(endPrefix)) {
            endPrefix++;
            if (endPrefix == END.length()) {
                Text event = new Text(text.toString());
                text = null;
                endPrefix = 0;
                return new Matching(event);
            }
        } else {
            text.append(END, 0, endPrefix);
            endPrefix = 0;
            if (ch == END.charAt(0)) {
                endPrefix = 1;
            } else {
                text.append(ch);
            }
        }
        return new Matching(IN_PROGRESS);
    }

    static final class Text extends KeyStroke {
        private final String value;

        private Text(String value) {
            super(KeyType.Unknown);
            String normalized = value.replace("\r\n", "\n").replace('\r', '\n');
            StringBuilder cleaned = new StringBuilder(normalized.length());
            for (int i = 0; i < normalized.length(); i++) {
                char ch = normalized.charAt(i);
                if (ch == '\n' || ch == '\t' || !Character.isISOControl(ch)) {
                    cleaned.append(ch);
                }
            }
            this.value = cleaned.toString();
        }

        String getValue() {
            return value;
        }
    }
}
