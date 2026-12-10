package io.github.skhokhlov.rewriterunner.execution;

import static io.github.skhokhlov.rewriterunner.execution.WorkerProtocol.resolveWorkerClasspath;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

@Tag("worker")
class WorkerClasspathTest {
    private final Path coordinator =
            Path.of("").toAbsolutePath().resolve("coordinator with spaces");

    @Test
    @DisplayName("mixed relative JARs and class directories preserve entry order and duplicates")
    void mixedRelativeJarsAndClassDirectoriesPreserveEntryOrderAndDuplicates() {
        String absoluteJar = coordinator.resolve("absolute library.jar").toString();
        List<String> entries =
                List.of("cli.jar", absoluteJar, "build/classes with spaces", "cli.jar");
        assertEquals(
                String.join(
                        File.pathSeparator,
                        List.of(
                                coordinator.resolve("cli.jar").toString(),
                                absoluteJar,
                                coordinator.resolve("build/classes with spaces").toString(),
                                coordinator.resolve("cli.jar").toString())),
                resolveWorkerClasspath(String.join(File.pathSeparator, entries), coordinator));
    }

    @Test
    @DisplayName("leading trailing and consecutive empty entries retain the coordinator directory")
    void leadingTrailingAndConsecutiveEmptyEntriesRetainTheCoordinatorDirectory() {
        assertEquals(
                String.join(
                        File.pathSeparator,
                        List.of(
                                coordinator.toString(),
                                coordinator.resolve("classes").toString(),
                                coordinator.toString(),
                                coordinator.toString())),
                resolveWorkerClasspath(
                        String.join(File.pathSeparator, List.of("", "classes", "", "")),
                        coordinator));
        assertEquals(coordinator.toString(), resolveWorkerClasspath("", coordinator));
    }

    @Test
    @DisplayName(
            "relative and bare wildcards stay wildcards and absolute wildcard entries stay intact")
    void relativeAndBareWildcardsStayWildcardsAndAbsoluteWildcardEntriesStayIntact() {
        String absoluteWildcard = coordinator.resolve("absolute libs") + File.separator + "*";
        assertEquals(
                String.join(
                        File.pathSeparator,
                        List.of(
                                coordinator.resolve("relative libs") + File.separator + "*",
                                coordinator + File.separator + "*",
                                absoluteWildcard)),
                resolveWorkerClasspath(
                        String.join(
                                File.pathSeparator,
                                List.of("relative libs/*", "*", absoluteWildcard)),
                        coordinator));
        assertEquals(
                coordinator.resolve("native libs") + File.separator + "*",
                resolveWorkerClasspath("native libs" + File.separator + "*", coordinator));
    }

    @Test
    @DisplayName("dot and parent components retain filesystem resolution semantics")
    void dotAndParentComponentsRetainFilesystemResolutionSemantics() {
        List<String> entries = List.of(".", "linked/classes/../library.jar", "../libs/*");
        assertEquals(
                String.join(
                        File.pathSeparator,
                        List.of(
                                coordinator.resolve(".").toString(),
                                coordinator.resolve("linked/classes/../library.jar").toString(),
                                coordinator.resolve("../libs") + File.separator + "*")),
                resolveWorkerClasspath(String.join(File.pathSeparator, entries), coordinator));
    }

    @Test
    @DisplayName("absolute classpaths remain unchanged using the platform separator")
    void absoluteClasspathsRemainUnchangedUsingThePlatformSeparator() {
        String classpath =
                String.join(
                        File.pathSeparator,
                        List.of(
                                coordinator.resolve("classes").toString(),
                                coordinator.resolve("library with spaces.jar").toString()));
        assertEquals(classpath, resolveWorkerClasspath(classpath, coordinator));
    }
}
