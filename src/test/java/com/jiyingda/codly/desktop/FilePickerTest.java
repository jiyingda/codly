package com.jiyingda.codly.desktop;

import com.jiyingda.codly.context.ProjectContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class FilePickerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void previewMatchesSubmittedRangeIncludingSpacesAndUnicode() throws Exception {
        Path root = temp.newFolder().toPath();
        var project = new ProjectContext(root, root);
        Files.writeString(root.resolve("示例 file.txt"), "不要发送\n第二行\n第三行\n结束");
        var ref = FilePicker.reference(project, "示例 file.txt", "2-3");
        String text = project.attachmentText(ref);
        assertEquals("第二行\n第三行\n", text);
        var prepared = project.prepare("解释一下\n" + ref.token());
        assertEquals(List.of("示例 file.txt#2-3"), prepared.attachments());
        assertTrue(prepared.message().endsWith("<file_content>\n" + text + "\n</file_content>"));
    }

    @Test public void droppedPathsMustPassProjectChecks() throws Exception {
        Path root = temp.newFolder().toPath();
        var project = new ProjectContext(root, root);
        Files.writeString(root.resolve(".gitignore"), "hidden.txt\n");
        Files.writeString(root.resolve("hidden.txt"), "excluded");
        Files.writeString(root.resolve("binary"), "abc\0");
        Files.createSymbolicLink(root.resolve("link"), root.resolve("hidden.txt"));
        for (String file : List.of("hidden.txt","binary","link","../other")) {
            assertThrows(IllegalArgumentException.class,
                    () -> project.attachmentText(FilePicker.reference(project, file, "")));
        }
    }

    @Test public void largeFilesNeedRangesAndAmbiguousReferencesAreRejected() throws Exception {
        Path root = temp.newFolder().toPath();
        var project = new ProjectContext(root, root);
        Files.writeString(root.resolve("large"), "ok\n" + "x".repeat(70000));
        assertThrows(ProjectContext.LargeFile.class,
                () -> project.attachmentText(FilePicker.reference(project, "large", "")));
        assertEquals("ok\n", project.attachmentText(FilePicker.reference(project, "large", "1")));
        for (String range : List.of("0", "2-1", "1-2001", "x")) {
            assertThrows(IllegalArgumentException.class, () -> FilePicker.reference(project, "large", range));
        }
        assertThrows(IllegalArgumentException.class, () -> FilePicker.reference(project, "large#1", ""));
    }
}
