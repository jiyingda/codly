package com.jiyingda.codly.desktop;

import com.jiyingda.codly.core.ChangeJournal;
import org.junit.Test;
import java.awt.Component;
import java.awt.Container;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

public class ChangesViewTest {
    private Component find(Container parent, String name) {
        for (Component child : parent.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) {
                Component match = find(nested, name);
                if (match != null) return match;
            }
        }
        return null;
    }

    @Test public void selectionDisplaysMatchingFileAndNewSessionClearsDetails() throws Exception {
        var journal = new ChangeJournal();
        journal.begin();
        journal.record("first", "A", null, "hello\n");
        journal.record("second", "B", "old\n", "world\n");
        var report = journal.report(1, null);
        SwingUtilities.invokeAndWait(() -> {
            ChangesView view = new ChangesView();
            view.display(report);
            var list = (JList<?>) find(view, "changes.files");
            var text = (JTextArea) find(view, "changes.detail");
            assertTrue(text.getText().contains("2 个文件"));
            list.setSelectedIndex(2);
            assertTrue(text.getText().contains("+world"));
            assertFalse(text.getText().contains("hello"));
            list.setSelectedIndex(1);
            assertTrue(text.getText().contains("+hello"));
            view.clear();
            assertFalse(text.getText().contains("hello"));
        });
    }
}
