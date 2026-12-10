package io.github.skhokhlov.rewriterunner.lst.utils;

import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * File facade for the former top-level {@code projectClassDirs} function of {@code
 * ProjectClassDirs.kt}.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class ProjectClassDirs {
    private ProjectClassDirs() {}

    /**
     * Finds directories where the project's own compiled classes might live, including subprojects.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public static List<Path> projectClassDirs(Path projectDir) {
        List<String> classDirSuffixes =
                List.of(
                        "target/classes",
                        "target/test-classes",
                        "build/classes/java/main",
                        "build/classes/java/test",
                        "build/classes/kotlin/main",
                        "build/classes/kotlin/test");
        Set<Path> discovered = new LinkedHashSet<>();

        for (String suffix : classDirSuffixes) {
            maybeAdd(projectDir, discovered, projectDir.resolve(suffix));
        }

        try {
            Files.walkFileTree(
                    projectDir,
                    EnumSet.noneOf(FileVisitOption.class),
                    10,
                    new SimpleFileVisitor<Path>() {
                        @Override
                        public FileVisitResult preVisitDirectory(
                                Path dir, BasicFileAttributes attrs) {
                            Path relative = projectDir.relativize(dir);
                            if (isHiddenRelativePath(relative)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            String relativeText = relative.toString().replace('\\', '/');
                            boolean matchesSuffix = false;
                            for (String suffix : classDirSuffixes) {
                                if (relativeText.endsWith(suffix)) {
                                    matchesSuffix = true;
                                    break;
                                }
                            }
                            if (matchesSuffix) {
                                discovered.add(dir);
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (Exception ignored) {
            // Ignore errors while walking subdirectories.
        }

        return new ArrayList<>(discovered);
    }

    private static boolean isHiddenRelativePath(Path path) {
        for (Path segment : path) {
            if (segment.toString().startsWith(".")) {
                return true;
            }
        }
        return false;
    }

    private static void maybeAdd(Path projectDir, Set<Path> discovered, Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        Path relative = projectDir.relativize(dir);
        if (isHiddenRelativePath(relative)) {
            return;
        }
        discovered.add(dir);
    }
}
