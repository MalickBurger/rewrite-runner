package io.github.skhokhlov.rewriterunner.apply;

import static io.github.skhokhlov.rewriterunner.apply.ChangeWriterTestSupport.rewriteResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.openrewrite.Result;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

@Tag("worker")
class DiskChangeWriterTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("dcwt-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    @Test
    @DisplayName("applies create modify and delete results to disk")
    void appliesCreateModifyAndDeleteResultsToDisk() throws Exception {
        Files.writeString(projectDir.resolve("modified.txt"), "old\n");
        Files.writeString(projectDir.resolve("deleted.txt"), "gone\n");
        List<Result> results =
                List.of(
                        rewriteResult("created.txt", null, "created\n"),
                        rewriteResult("modified.txt", "old\n", "modified\n"),
                        rewriteResult("deleted.txt", "gone\n", null));

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(results);

        assertEquals("created\n", readText(projectDir.resolve("created.txt")));
        assertEquals("modified\n", readText(projectDir.resolve("modified.txt")));
        assertFalse(Files.exists(projectDir.resolve("deleted.txt")));
        assertEquals(
                List.of(
                        new AppliedChange(ChangeKind.CREATED, "created.txt"),
                        new AppliedChange(ChangeKind.MODIFIED, "modified.txt"),
                        new AppliedChange(ChangeKind.DELETED, "deleted.txt")),
                outcome.successes());
        assertTrue(outcome.failures().isEmpty());
        assertEquals(
                List.of("created.txt", "modified.txt"),
                outcome.successes().stream()
                        .filter(it -> it.kind() != ChangeKind.DELETED)
                        .map(AppliedChange::path)
                        .toList());
    }

    @Test
    @DisplayName("renames publish updated content and remove the original")
    void renamesPublishUpdatedContentAndRemoveTheOriginal() throws Exception {
        Files.writeString(projectDir.resolve("old.txt"), "old\n");
        Result result = rewriteResult("old.txt", "old\n", "new\n", "nested/new.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertFalse(Files.exists(projectDir.resolve("old.txt")));
        assertEquals("new\n", readText(projectDir.resolve("nested/new.txt")));
        assertEquals(
                List.of(
                        new AppliedChange(
                                ChangeKind.MODIFIED, Path.of("nested", "new.txt").toString())),
                outcome.successes());
        assertTrue(outcome.failures().isEmpty());
        try (Stream<Path> listing = Files.list(projectDir.resolve("nested"))) {
            assertEquals(
                    List.of("new.txt"),
                    listing.map(path -> path.getFileName().toString()).toList());
        }
    }

    // NOTE(java-port): Kotest registered this test only when the default file system supports
    // POSIX attribute views; the JUnit test is skipped via an assumption instead.
    @Test
    @DisplayName("renames preserve the original file permissions")
    void renamesPreserveTheOriginalFilePermissions() throws Exception {
        Assumptions.assumeTrue(posixSupported());
        Path original = projectDir.resolve("old.txt");
        Files.writeString(original, "old\n");
        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(original, permissions);
        Result result = rewriteResult("old.txt", "old\n", "new\n", "new.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertTrue(outcome.failures().isEmpty());
        assertEquals(permissions, Files.getPosixFilePermissions(projectDir.resolve("new.txt")));
    }

    // NOTE(java-port): Kotest generated one test per mode in a `for` loop; each mode is an
    // explicit test with the same display name, sharing the body below.
    @Test
    @DisplayName("renames write new content before restoring non-writable permissions r--r--r--")
    void renamesWriteNewContentBeforeRestoringNonWritablePermissionsReadOnly() throws Exception {
        renamesWriteNewContentBeforeRestoringNonWritablePermissions("r--r--r--");
    }

    @Test
    @DisplayName("renames write new content before restoring non-writable permissions r-xr-xr-x")
    void renamesWriteNewContentBeforeRestoringNonWritablePermissionsReadExecute() throws Exception {
        renamesWriteNewContentBeforeRestoringNonWritablePermissions("r-xr-xr-x");
    }

    private void renamesWriteNewContentBeforeRestoringNonWritablePermissions(String mode)
            throws Exception {
        Assumptions.assumeTrue(posixSupported());
        Path original = projectDir.resolve("old.txt");
        Files.writeString(original, "old\n");
        Set<PosixFilePermission> permissions = PosixFilePermissions.fromString(mode);
        Files.setPosixFilePermissions(original, permissions);
        Result result = rewriteResult("old.txt", "old\n", "new\n", "new.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertTrue(outcome.failures().isEmpty());
        assertFalse(Files.exists(original));
        assertEquals("new\n", readText(projectDir.resolve("new.txt")));
        assertEquals(permissions, Files.getPosixFilePermissions(projectDir.resolve("new.txt")));
    }

    @Test
    @DisplayName("DOS read-only sources publish updated content before reporting removal failure")
    void dosReadOnlySourcesPublishUpdatedContentBeforeReportingRemovalFailure() throws Exception {
        Assumptions.assumeTrue(
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows"),
                "Requires Windows DOS read-only file semantics");
        Path original = projectDir.resolve("old.txt");
        Path target = projectDir.resolve("new.txt");
        Files.writeString(original, "old\n");
        DosFileAttributeView originalView =
                Files.getFileAttributeView(original, DosFileAttributeView.class);
        originalView.setReadOnly(true);
        try {
            Result result = rewriteResult("old.txt", "old\n", "new\n", "new.txt");

            WriteOutcome outcome =
                    new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE)
                            .apply(List.of(result));

            assertEquals("new\n", readText(target));
            assertTrue(
                    Files.getFileAttributeView(target, DosFileAttributeView.class)
                            .readAttributes()
                            .isReadOnly());
            assertEquals("old\n", readText(original));
            assertTrue(originalView.readAttributes().isReadOnly());
            assertTrue(outcome.successes().isEmpty());
            assertEquals(1, outcome.failures().size());
            assertEquals("new.txt", single(outcome.failures()).path());
        } finally {
            originalView.setReadOnly(false);
            if (Files.exists(target)) {
                Files.getFileAttributeView(target, DosFileAttributeView.class).setReadOnly(false);
            }
        }
    }

    @Test
    @DisplayName("failed rename destination writes preserve the original and continue")
    void failedRenameDestinationWritesPreserveTheOriginalAndContinue() throws Exception {
        Files.writeString(projectDir.resolve("old.txt"), "old\n");
        Files.writeString(projectDir.resolve("blocked-parent"), "blocker\n");
        List<Result> results =
                List.of(
                        rewriteResult("old.txt", "old\n", "new\n", "blocked-parent/new.txt"),
                        rewriteResult("ok.txt", null, "ok\n"));

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(results);

        assertEquals("old\n", readText(projectDir.resolve("old.txt")));
        assertEquals("blocker\n", readText(projectDir.resolve("blocked-parent")));
        assertEquals(List.of(new AppliedChange(ChangeKind.CREATED, "ok.txt")), outcome.successes());
        assertEquals(1, outcome.failures().size());
        assertEquals(ChangeKind.MODIFIED, single(outcome.failures()).kind());
        assertEquals(
                Path.of("blocked-parent", "new.txt").toString(), single(outcome.failures()).path());
        assertTrue(outcome.failed());
    }

    @Test
    @DisplayName("failed original removal reports failure after publishing the destination")
    void failedOriginalRemovalReportsFailureAfterPublishingTheDestination() throws Exception {
        Files.createDirectories(projectDir.resolve("old"));
        Files.writeString(projectDir.resolve("old/child.txt"), "child\n");
        Result result = rewriteResult("old", "old\n", "new\n", "new.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertEquals("child\n", readText(projectDir.resolve("old/child.txt")));
        assertEquals("new\n", readText(projectDir.resolve("new.txt")));
        assertTrue(outcome.successes().isEmpty());
        assertEquals(1, outcome.failures().size());
        assertEquals("new.txt", single(outcome.failures()).path());
        assertFalse(single(outcome.failures()).cause().isBlank());
    }

    @Test
    @DisplayName("rename collisions preserve both files even when destination content matches")
    void renameCollisionsPreserveBothFilesEvenWhenDestinationContentMatches() throws Exception {
        for (String content : List.of("occupied\n", "new\n")) {
            Files.writeString(projectDir.resolve("old.txt"), "old\n");
            Files.writeString(projectDir.resolve("new.txt"), content);
            Result result = rewriteResult("old.txt", "old\n", "new\n", "new.txt");

            WriteOutcome outcome =
                    new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE)
                            .apply(List.of(result));

            assertEquals("old\n", readText(projectDir.resolve("old.txt")));
            assertEquals(content, readText(projectDir.resolve("new.txt")));
            assertTrue(outcome.successes().isEmpty());
            assertEquals(1, outcome.failures().size());
        }
    }

    @Test
    @DisplayName("an occupied destination directory is never replaced")
    void anOccupiedDestinationDirectoryIsNeverReplaced() throws Exception {
        Files.writeString(projectDir.resolve("old.txt"), "old\n");
        Files.createDirectories(projectDir.resolve("new.txt"));
        Result result = rewriteResult("old.txt", "old\n", "new\n", "new.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertEquals("old\n", readText(projectDir.resolve("old.txt")));
        assertTrue(Files.isDirectory(projectDir.resolve("new.txt")));
        assertTrue(outcome.successes().isEmpty());
        assertEquals(1, outcome.failures().size());
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    @DisplayName("a dangling destination symlink is a collision and is preserved")
    void aDanglingDestinationSymlinkIsACollisionAndIsPreserved() throws Exception {
        Files.writeString(projectDir.resolve("old.txt"), "old\n");
        Files.createSymbolicLink(projectDir.resolve("new.txt"), Path.of("missing.txt"));
        Result result = rewriteResult("old.txt", "old\n", "new\n", "new.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertEquals("old\n", readText(projectDir.resolve("old.txt")));
        assertEquals(Path.of("missing.txt"), Files.readSymbolicLink(projectDir.resolve("new.txt")));
        assertFalse(Files.exists(projectDir.resolve("missing.txt")));
        assertTrue(outcome.successes().isEmpty());
        assertEquals(1, outcome.failures().size());
    }

    @Test
    @DisplayName("case-only moves fail without modifying the original on every filesystem")
    void caseOnlyMovesFailWithoutModifyingTheOriginalOnEveryFilesystem() throws Exception {
        Files.writeString(projectDir.resolve("Old.txt"), "old\n");
        Result result = rewriteResult("Old.txt", "old\n", "new\n", "old.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertEquals("old\n", readText(projectDir.resolve("Old.txt")));
        assertTrue(outcome.successes().isEmpty());
        assertTrue(single(outcome.failures()).cause().contains("Case-only"));
        try (Stream<Path> listing = Files.list(projectDir)) {
            assertEquals(
                    List.of("Old.txt"),
                    listing.map(path -> path.getFileName().toString()).toList());
        }
    }

    @Test
    @DisplayName("equivalent normalized paths modify content without deleting the file")
    void equivalentNormalizedPathsModifyContentWithoutDeletingTheFile() throws Exception {
        Files.writeString(projectDir.resolve("same.txt"), "old\n");
        Result result = rewriteResult("./same.txt", "old\n", "new\n", "same.txt");

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(List.of(result));

        assertEquals("new\n", readText(projectDir.resolve("same.txt")));
        assertEquals(
                List.of(new AppliedChange(ChangeKind.MODIFIED, "same.txt")), outcome.successes());
        assertTrue(outcome.failures().isEmpty());
    }

    @Test
    @DisplayName("collects write and delete failures and continues applying remaining results")
    void collectsWriteAndDeleteFailuresAndContinuesApplyingRemainingResults() throws Exception {
        Files.writeString(projectDir.resolve("blocked-parent"), "not a directory\n");
        Files.createDirectories(projectDir.resolve("non-empty-dir"));
        Files.writeString(projectDir.resolve("non-empty-dir/child.txt"), "child\n");
        List<Result> results =
                List.of(
                        rewriteResult("blocked-parent/new.txt", null, "new\n"),
                        rewriteResult("non-empty-dir", "old\n", null),
                        rewriteResult("ok.txt", null, "ok\n"));

        WriteOutcome outcome =
                new DiskChangeWriter(projectDir, NoOpRunnerLogger.INSTANCE).apply(results);

        assertEquals("ok\n", readText(projectDir.resolve("ok.txt")));
        assertTrue(Files.exists(projectDir.resolve("non-empty-dir")));
        assertEquals(List.of(new AppliedChange(ChangeKind.CREATED, "ok.txt")), outcome.successes());
        assertEquals(2, outcome.failures().size());
        assertEquals(ChangeKind.CREATED, outcome.failures().get(0).kind());
        assertEquals(
                Path.of("blocked-parent", "new.txt").toString(), outcome.failures().get(0).path());
        assertFalse(outcome.failures().get(0).cause().isBlank());
        assertEquals(ChangeKind.DELETED, outcome.failures().get(1).kind());
        assertEquals("non-empty-dir", outcome.failures().get(1).path());
        assertFalse(outcome.failures().get(1).cause().isBlank());
        assertTrue(outcome.failed());
    }

    private static boolean posixSupported() {
        return Path.of("").getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new java.util.NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }

    private static String readText(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            boolean ok = true;
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    ok = false;
                }
            }
            return ok;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
