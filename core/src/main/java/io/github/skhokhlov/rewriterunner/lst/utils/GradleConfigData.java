package io.github.skhokhlov.rewriterunner.lst.utils;

import java.util.List;

/**
 * Dependency data for a single Gradle configuration.
 *
 * @param requested {@code "group:artifact:version"} strings as declared in the build file.
 * @param resolved {@code "group:artifact:version"} strings after conflict resolution.
 */
public record GradleConfigData(List<String> requested, List<String> resolved) {}
