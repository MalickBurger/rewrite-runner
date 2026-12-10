package io.github.skhokhlov.rewriterunner.lst.utils;

import java.util.List;
import java.util.Map;

/**
 * Per-Gradle-project configuration data extracted from {@code gradle dependencies} output.
 *
 * @param configurationsByName Map from configuration name to its dependency data.
 * @param repositoryUrls Repository URLs parsed from the build file.
 */
public record GradleProjectData(
        Map<String, GradleConfigData> configurationsByName, List<String> repositoryUrls) {}
