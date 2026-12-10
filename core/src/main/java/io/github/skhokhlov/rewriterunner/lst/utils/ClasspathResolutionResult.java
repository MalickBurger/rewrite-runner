package io.github.skhokhlov.rewriterunner.lst.utils;

import io.github.skhokhlov.rewriterunner.UsedExecutionStage;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Result of classpath resolution from {@link
 * io.github.skhokhlov.rewriterunner.lst.DependencyResolutionStage#resolve}.
 *
 * @param classpath The resolved JAR paths for JVM parsers.
 * @param gradleProjectData Per-Gradle-project configuration data keyed by Gradle project path (e.g.
 *     {@code ":"} for root, {@code ":api"} for a subproject). {@code null} for Maven projects, or
 *     when the {@code gradle dependencies} task could not be run.
 * @param stageUsed Which pipeline stage produced the classpath, or {@code null} when every stage
 *     produced an empty result.
 */
public record ClasspathResolutionResult(
        List<Path> classpath,
        @Nullable Map<String, GradleProjectData> gradleProjectData,
        @Nullable UsedExecutionStage stageUsed) {
    public ClasspathResolutionResult(List<Path> classpath) {
        this(classpath, null, null);
    }

    public ClasspathResolutionResult withClasspath(List<Path> classpath) {
        return new ClasspathResolutionResult(classpath, gradleProjectData, stageUsed);
    }
}
