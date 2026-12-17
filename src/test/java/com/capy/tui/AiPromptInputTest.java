package com.capy.tui;

import com.capy.config.AppConfig;
import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.graphics.BasicTextImage;
import com.googlecode.lanterna.input.DefaultKeyDecodingProfile;
import com.googlecode.lanterna.input.InputDecoder;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;
import org.junit.Assert;
import org.junit.Test;

import java.io.PipedReader;
import java.io.PipedWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class AiPromptInputTest {

    @Test
    public void multilinePastePassesThroughAsOneEventAndLeavesEnterSeparate() throws Exception {
        try (PipedReader input = new PipedReader(); PipedWriter terminal = new PipedWriter(input)) {
            InputDecoder decoder = new InputDecoder(input);
            decoder.addProfile(new DefaultKeyDecodingProfile());
            BracketedPaste.install(decoder);
            List<KeyStroke> events = new ArrayList<KeyStroke>();

            terminal.write("\u001b[200~  \"工作线程\"\r\n\tat demo.Worker.run(Worker.java:42)\u0003\r\n\u001b[20");
            drain(decoder, events);
            Assert.assertTrue(events.isEmpty());

            terminal.write("1~\u001b[D\n");
            drain(decoder, events);
            Assert.assertEquals(3, events.size());
            Assert.assertTrue(events.get(0) instanceof BracketedPaste.Text);
            Assert.assertEquals("  \"工作线程\"\n\tat demo.Worker.run(Worker.java:42)\n",
                    ((BracketedPaste.Text) events.get(0)).getValue());
            Assert.assertEquals(Arrays.asList(new KeyStroke(KeyType.ArrowLeft), new KeyStroke(KeyType.Enter)),
                    events.subList(1, 3));
        }
    }

    @Test
    public void editorKeepsThePreferredColumnAcrossShortLinesAndDeletesWholeCodePoints() {
        AiPromptEditor editor = new AiPromptEditor();
        editor.setText("甲乙丙\nx\n甲乙丙\n线程😀");
        editor.backspace();
        Assert.assertEquals("甲乙丙\nx\n甲乙丙\n线程", editor.getText());
        editor.moveVertically(-1);
        editor.moveVertically(-1);
        editor.moveVertically(-1);
        Assert.assertEquals(2, editor.getCursor());
        editor.delete();
        editor.moveToLineStart();
        editor.insert("前缀 ");
        editor.moveToLineEnd();
        editor.insert("\n补充");
        Assert.assertEquals("前缀 甲乙\n补充\nx\n甲乙丙\n线程", editor.getText());
    }

    @Test
    public void narrowInputShowsFourLinesAndKeepsSendAndNewlineHintsVisible() {
        AppState state = new AppState(AppConfig.defaults());
        state.setActiveModal(AppState.ModalType.AI_CHAT);
        state.setAiInputFocused(true);
        state.setAiInputBuffer("line 1\nline 2\nline 3\nline 4\nline 5");
        BasicTextImage screen = new BasicTextImage(new TerminalSize(60, 18));

        TuiApp.renderToCanvas(new RenderCanvas(screen.newTextGraphics(), 60, 18), state);

        Assert.assertTrue(row(screen, 10).contains("[2-5/5]"));
        Assert.assertTrue(row(screen, 11).contains("line 2"));
        Assert.assertTrue(row(screen, 14).contains("line 5"));
        Assert.assertTrue(row(screen, 15).contains("Ctrl+G"));
        Assert.assertTrue(row(screen, 15).contains("Enter"));
    }

    private static String row(BasicTextImage image, int y) {
        StringBuilder line = new StringBuilder();
        for (int x = 0; x < image.getSize().getColumns(); x++) {
            line.append(image.getCharacterAt(x, y).getCharacterString());
        }
        return line.toString();
    }

    private static void drain(InputDecoder decoder, List<KeyStroke> events) throws Exception {
        KeyStroke key;
        while ((key = decoder.getNextCharacter(false)) != null) {
            if (key instanceof BracketedPaste.Text || key.getKeyType() != KeyType.Unknown) {
                events.add(key);
            }
        }
    }
}
