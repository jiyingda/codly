/**
 * @(#)WorkbenchTest.java, Jan 01, 2027.
 *
 * Copyright 2027 yuanfudao.com. All rights reserved.
 * FENBI.COM PROPRIETARY/CONFIDENTIAL. Use is subject to license terms.
 */
package com.jiyingda.codly.desktop;

import org.junit.Test;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Container;
import java.awt.Dimension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** @author jiyingda */
public class WorkbenchTest {
    @Test public void dockAndDrawerPreserveComposerAndLeaveRoomForStop() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var chat = new JPanel();
            var task = new JPanel();
            var changes = new JPanel();
            var trace = new JPanel();
            var input = new JTextArea("保留草稿");
            input.setPreferredSize(new Dimension(500, 140));
            var view = new Workbench(new JButton(), new JLabel(), chat, input, changes, task, trace);
            view.setSize(1180 - 212, 812);
            view.startTurn(false);
            layout(view);
            assertTrue(task.isVisible());
            assertTrue(chat.getWidth() >= 640);
            assertTrue(chat.getWidth() < view.getWidth());
            assertEquals(chat.getWidth(), input.getWidth());

            view.setSize(900 - 212, 632);
            view.select(Workbench.View.TRACE);
            layout(view);
            assertTrue(trace.isVisible());
            assertFalse(task.isVisible());
            assertEquals(view.getWidth(), chat.getWidth());
            assertTrue(SwingUtilities.convertPoint(trace, 0, trace.getHeight(), view).y
                    <= SwingUtilities.convertPoint(input, 0, 0, view).y);
            view.select(Workbench.View.CHANGES);
            layout(view);
            assertFalse(chat.isVisible());
            assertEquals(view.getWidth(), changes.getWidth());
            assertEquals("保留草稿", input.getText());
            view.startTurn(true);
            layout(view);
            assertTrue(chat.isVisible());
            assertTrue(task.isVisible());
        });
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (var component : parent.getComponents()) {
            if (component instanceof Container child) layout(child);
        }
    }
}
