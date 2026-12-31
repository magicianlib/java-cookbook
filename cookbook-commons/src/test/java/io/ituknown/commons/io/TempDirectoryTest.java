package io.ituknown.commons.io;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TempDirectoryTest {

    @Test
    public void testCreateMakesDirectoryUnderSystemTemp() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path path = dir.getDir();
            assertTrue(Files.isDirectory(path));
            assertTrue(path.startsWith(System.getProperty("java.io.tmpdir")));
        }
    }

    @Test
    public void testCreateUsesNoPrefixByDefault() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            String name = dir.getDir().getFileName().toString();

            assertFalse(name.startsWith("cookbook-"));
        }
    }

    @Test
    public void testCreateWithCustomPrefix() throws Exception {
        try (TempDirectory dir = TempDirectory.create("report-")) {
            assertTrue(Files.isDirectory(dir.getDir()));
            assertTrue(dir.getDir().getFileName().toString().startsWith("report-"));
        }
    }

    @Test
    public void testCloseRemovesNestedTree() throws Exception {
        TempDirectory dir = TempDirectory.create();
        Path nested = dir.getDir().resolve("a/b");
        Files.createDirectories(nested);
        Files.writeString(nested.resolve("data.txt"), "hello");

        dir.close();

        assertTrue(Files.notExists(dir.getDir()));
    }

    @Test
    public void testCloseIsIdempotent() throws Exception {
        TempDirectory dir = TempDirectory.create();

        dir.close();
        dir.close();

        assertTrue(Files.notExists(dir.getDir()));
    }

    @Test
    public void testNewFileCreatesEmptyFileWithParentDirs() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path file = dir.newFile("a/b/data.txt");

            assertTrue(file.startsWith(dir.getDir()));
            assertTrue(Files.isRegularFile(file));
            assertEquals(0, Files.size(file));
            assertTrue(Files.isDirectory(dir.getDir().resolve("a/b")));
        }
    }

    @Test
    public void testNewDirectoryCreatesNestedDirs() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path sub = dir.newDirectory("out/stage");

            assertTrue(sub.startsWith(dir.getDir()));
            assertTrue(Files.isDirectory(sub));
        }
    }

    @Test
    public void testResolveOnlyCalculatesPathWithoutCreating() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path file = dir.resolve("a/b.txt");

            assertEquals(dir.getDir().resolve("a/b.txt"), file);
            assertTrue(Files.notExists(file));
        }
    }

    @Test
    public void testWriteStringCreatesFileWithContent() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path file = dir.writeString("a/b/hello.txt", "hello");

            assertTrue(file.startsWith(dir.getDir()));
            assertEquals("hello", Files.readString(file));
        }
    }

    @Test
    public void testWriteStringOverwritesExistingFile() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path file = dir.writeString("greeting.txt", "old");

            dir.writeString("greeting.txt", "new-content");

            assertEquals("new-content", Files.readString(file));
        }
    }

    @Test
    public void testWriteBytesCreatesFileWithContent() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            byte[] payload = {1, 2, 3};
            Path file = dir.writeBytes("a/b/data.bin", payload);

            assertTrue(file.startsWith(dir.getDir()));
            assertArrayEquals(payload, Files.readAllBytes(file));
        }
    }

    @Test
    public void testWriteBytesOverwritesExistingFile() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path file = dir.writeBytes("data.bin", new byte[]{1});

            dir.writeBytes("data.bin", new byte[]{9, 8, 7});

            assertArrayEquals(new byte[]{9, 8, 7}, Files.readAllBytes(file));
        }
    }

    @Test
    public void testWriteStreamCreatesFileWithContent() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            byte[] payload = {9, 8, 7};
            try (InputStream in = new ByteArrayInputStream(payload)) {
                Path file = dir.writeStream("a/b/stream.bin", in);

                assertTrue(file.startsWith(dir.getDir()));
                assertArrayEquals(payload, Files.readAllBytes(file));
            }
        }
    }

    @Test
    public void testWriteStreamOverwritesExistingFile() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            dir.writeBytes("payload.bin", new byte[]{1});
            byte[] payload = {9, 8, 7};
            try (InputStream in = new ByteArrayInputStream(payload)) {
                Path file = dir.writeStream("payload.bin", in);

                assertArrayEquals(payload, Files.readAllBytes(file));
            }
        }
    }

    @Test
    public void testCopyInSingleFile() throws Exception {
        Path source = Files.createTempFile("cookbook-src", ".txt");
        Files.writeString(source, "from outside");
        try (TempDirectory dir = TempDirectory.create()) {
            Path copied = dir.copyIn(source, "in/e.txt");

            assertTrue(copied.startsWith(dir.getDir()));
            assertEquals("from outside", Files.readString(copied));
        } finally {
            Files.deleteIfExists(source);
        }
    }

    @Test
    public void testCopyInDirectoryTree() throws Exception {
        try (TempDirectory outer = TempDirectory.create();
             TempDirectory dir = TempDirectory.create()) {
            Path sourceRoot = outer.newDirectory("pack");
            Files.writeString(sourceRoot.resolve("top.txt"), "top");
            outer.writeString("pack/sub/nested.txt", "nested");

            Path copied = dir.copyIn(sourceRoot, "incoming");

            assertEquals("top", Files.readString(copied.resolve("top.txt")));
            assertEquals("nested", Files.readString(copied.resolve("sub/nested.txt")));
        }
    }

    @Test
    public void testRejectsPathEscapingWorkspace() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            Path source = null;
            assertThrows(IllegalArgumentException.class, () -> dir.newFile("../escape.txt"));
            assertThrows(IllegalArgumentException.class, () -> dir.newDirectory("../escape"));
            assertThrows(IllegalArgumentException.class, () -> dir.writeString("../escape.txt", "x"));
            assertThrows(IllegalArgumentException.class, () -> dir.writeBytes("../escape.bin", new byte[]{1}));
            assertThrows(IllegalArgumentException.class, () -> dir.copyIn(source, "../escape"));
            assertThrows(IllegalArgumentException.class, () -> dir.resolve("../escape.txt"));
            assertThrows(IllegalArgumentException.class, () -> dir.writeString("/absolute/escape.txt", "x"));
        }
    }

    @Test
    public void testWriteFailureWrappedAsUncheckedException() throws Exception {
        try (TempDirectory dir = TempDirectory.create()) {
            dir.newFile("blocker.txt");

            assertThrows(UncheckedIOException.class, () -> dir.writeString("blocker.txt/inner.txt", "x"));
        }
    }
}
