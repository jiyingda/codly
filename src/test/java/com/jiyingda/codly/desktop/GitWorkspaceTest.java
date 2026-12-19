package com.jiyingda.codly.desktop;

import com.jiyingda.codly.core.ChangeJournal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class GitWorkspaceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void reportsStagedLocalAndNewFilesWithoutChangingIndex() throws Exception {
        Path root = temp.getRoot().toPath();
        Path sub = Files.createDirectory(root.resolve("sub"));
        Path file = sub.resolve("例 [a].txt");
        Files.writeString(file, "staged\n");
        Files.writeString(root.resolve("outside"), "outside");
        assertEquals(0, new ProcessBuilder("git","init","-q").directory(root.toFile()).start().waitFor());
        assertEquals(0, new ProcessBuilder("git","add",".").directory(root.toFile()).start().waitFor());
        byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        var git = new GitWorkspace(sub);
        git.capture();
        Files.writeString(file, "local\n");
        Files.writeString(sub.resolve("extra"),"new\n");
        Files.writeString(root.resolve("outside"), "external");
        var items = git.list(List.of(new ChangeJournal.Edit(1,"tool","例 [a].txt","staged\n","local\n")));
        assertEquals(3, items.size());
        assertTrue(items.get(0).title().contains("已有改动 + 工具写入"));
        assertTrue(git.patch(items.get(0)).contains("+staged"));
        assertTrue(git.patch(items.get(1)).contains("-staged\n+local"));
        assertEquals("来源待确认", items.get(2).source());
        assertTrue(git.patch(items.get(2)).contains("+new"));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
    }

    @Test public void nonGitAndUntrackedSymlinksCannotExposeExternalFiles() throws Exception {
        Path root = temp.newFolder().toPath();
        var git = new GitWorkspace(root);
        assertThrows(IOException.class, () -> git.list(List.of()));
        Files.createSymbolicLink(root.resolve("link"), temp.newFile().toPath());
        assertThrows(IOException.class, () -> git.patch(new GitWorkspace.Entry(GitWorkspace.Area.NEW,"link","")));
    }
}
