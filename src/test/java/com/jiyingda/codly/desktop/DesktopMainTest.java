package com.jiyingda.codly.desktop;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class DesktopMainTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void desktopCreatesAndReusesDedicatedWorkspace() throws Exception {
        Path home = folder.getRoot().toPath();
        Path workspace = DesktopMain.resolveWorkspace(new String[0], home);
        assertEquals(home.resolve(".codly/workspace").toRealPath(), workspace);
        Files.writeString(workspace.resolve("existing"), "keep");
        assertEquals("keep", Files.readString(DesktopMain.resolveWorkspace(new String[0], home).resolve("existing")));
    }

    @Test public void explicitDirectoryTakesPriorityAndIsNeverCreated() throws Exception {
        Path home = folder.getRoot().toPath();
        assertEquals(Path.of(".").toRealPath(), DesktopMain.resolveWorkspace(new String[] { "." }, home));
        assertEquals(home.toRealPath(), DesktopMain.resolveWorkspace(new String[] { home.toString() }, home));
        Path missing = home.resolve("missing");
        assertThrows(IOException.class, () -> DesktopMain.resolveWorkspace(new String[] { missing.toString() }, home));
        assertFalse(Files.exists(missing));
        assertFalse(Files.exists(home.resolve(".codly")));
    }

    @Test public void workspaceFileIsNeverOverwritten() throws Exception {
        Path home = folder.getRoot().toPath();
        Path file = Files.createDirectories(home.resolve(".codly")).resolve("workspace");
        Files.writeString(file, "keep");
        assertThrows(IOException.class, () -> DesktopMain.resolveWorkspace(new String[0], home));
        assertThrows(IOException.class, () -> DesktopMain.resolveWorkspace(new String[] { file.toString() }, home));
        assertEquals("keep", Files.readString(file));
    }
}
