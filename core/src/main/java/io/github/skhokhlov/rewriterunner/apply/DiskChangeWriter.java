package io.github.skhokhlov.rewriterunner.apply;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.openrewrite.Result;
import org.openrewrite.SourceFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes OpenRewrite results to the project directory.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class DiskChangeWriter implements ChangeWriter {
    private final Path projectDir;
    private final RunnerLogger logger;

    public DiskChangeWriter(Path projectDir, RunnerLogger logger) {
        this.projectDir = projectDir;
        this.logger = logger;
    }

    @Override
    public WriteOutcome apply(List<Result> results) {
        logger.lifecycle("[6/7] Writing changes to disk");
        List<AppliedChange> successes = new ArrayList<>();
        List<ApplyFailure> failures = new ArrayList<>();

        for (Result result : results) {
            ChangeKind kind = ChangeKind.from(result);
            String path = ChangeWriter.changePath(result);
            try {
                applyOne(result, kind, path);
                successes.add(new AppliedChange(kind, path));
            } catch (Exception e) {
                String cause = e.getMessage();
                if (cause == null) {
                    cause = e.getClass().getSimpleName();
                    if (cause.isEmpty()) {
                        cause = "unknown error";
                    }
                }
                failures.add(new ApplyFailure(kind, path, cause));
                logger.warn("Failed to apply change to " + path + ": " + cause);
            }
        }

        if (results.isEmpty()) {
            logger.lifecycle("      No changes — nothing to write");
        } else if (failures.isEmpty()) {
            logger.lifecycle("      Done: " + successes.size() + " change(s) applied");
        } else {
            logger.lifecycle(
                    "      Done: "
                            + successes.size()
                            + " change(s) applied, "
                            + failures.size()
                            + " failed");
        }

        return new WriteOutcome(successes, failures);
    }

    private void applyOne(Result result, ChangeKind kind, String path) throws IOException {
        switch (kind) {
            case DELETED -> {
                Files.deleteIfExists(projectDir.resolve(path));
                logger.info("      Deleted " + path);
            }
            case CREATED, MODIFIED -> {
                SourceFile after = result.getAfter();
                if (after == null) {
                    throw new IllegalStateException(
                            "Result after source is missing for " + kind + " change");
                }
                Path target =
                        projectDir.resolve(after.getSourcePath()).toAbsolutePath().normalize();
                SourceFile before = result.getBefore();
                Path original =
                        before != null && before.getSourcePath() != null
                                ? projectDir
                                        .resolve(before.getSourcePath())
                                        .toAbsolutePath()
                                        .normalize()
                                : null;
                // Windows Path.equals ignores case; compare spelling to detect case-only moves.
                if (original != null && !original.toString().equals(target.toString())) {
                    applyRename(original, target, after.printAll());
                } else {
                    Path parent = target.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    Files.writeString(target, after.printAll(), StandardCharsets.UTF_8);
                }
                logger.info("      Wrote " + after.getSourcePath());
            }
        }
    }

    private void applyRename(Path original, Path target, String content) throws IOException {
        if (original.toString().equalsIgnoreCase(target.toString())) {
            throw new IllegalArgumentException(
                    "Case-only renames are not supported: " + original + " -> " + target);
        }
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        Files.createDirectories(target.getParent());
        Path staged = Files.createTempFile(target.getParent(), ".rewrite-runner-", ".tmp");
        try {
            Files.writeString(staged, content, StandardCharsets.UTF_8);
            if (Files.isRegularFile(original)) {
                restorePermissions(original, staged);
            }
            // No REPLACE_EXISTING: a collision must preserve both files, including symlinks.
            Files.move(staged, target);
        } finally {
            if (Files.exists(staged, NOFOLLOW_LINKS)) {
                // A failed publication may leave a read-only staged file on Windows.
                if (Files.getFileAttributeView(staged, PosixFileAttributeView.class) == null) {
                    DosFileAttributeView dosView =
                            Files.getFileAttributeView(staged, DosFileAttributeView.class);
                    if (dosView != null) {
                        dosView.setReadOnly(false);
                    }
                }
                Files.delete(staged);
            }
        }
        // A removal failure leaves the published destination in place and is an ApplyFailure.
        Files.delete(original);
    }

    private void restorePermissions(Path original, Path staged) throws IOException {
        DosFileAttributeView originalDosView =
                Files.getFileAttributeView(original, DosFileAttributeView.class);
        if (originalDosView != null) {
            DosFileAttributes attributes = originalDosView.readAttributes();
            DosFileAttributeView stagedView =
                    Files.getFileAttributeView(staged, DosFileAttributeView.class);
            if (stagedView == null) {
                throw new IllegalStateException("Required value was null.");
            }
            stagedView.setArchive(attributes.isArchive());
            stagedView.setHidden(attributes.isHidden());
            stagedView.setSystem(attributes.isSystem());
            stagedView.setReadOnly(attributes.isReadOnly());
        }
        // Restore POSIX permissions last: DOS flags may use writable user attributes on Unix.
        PosixFileAttributeView posixView =
                Files.getFileAttributeView(original, PosixFileAttributeView.class);
        if (posixView != null) {
            Files.setPosixFilePermissions(staged, posixView.readAttributes().permissions());
        }
    }
}
