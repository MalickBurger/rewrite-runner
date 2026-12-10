package io.github.skhokhlov.rewriterunner.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * File parsing configuration for the LST-building stage.
 *
 * <p>Controls which file paths are skipped via glob patterns and which otherwise-unhandled files
 * are parsed as plain text. Matches the upstream OpenRewrite Gradle/Maven plugins so Stage 0 plugin
 * runs and the LST fallback apply identical filtering.
 *
 * @param excludePaths Glob patterns (relative to project root) for paths to skip entirely.
 * @param plainTextMasks Glob patterns (relative to project root) for files to parse with {@code
 *     PlainTextParser} when no specialized parser claims them. Non-empty values replace the
 *     built-in upstream defaults.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ParseConfig(List<String> excludePaths, List<String> plainTextMasks) {
    public ParseConfig {
        // NOTE(java-port): Jackson passes null for an absent YAML key; the Kotlin defaults apply.
        if (excludePaths == null) {
            excludePaths = List.of();
        }
        if (plainTextMasks == null) {
            plainTextMasks = List.of();
        }
    }

    public ParseConfig() {
        this(List.of(), List.of());
    }

    public ParseConfig withExcludePaths(List<String> excludePaths) {
        return new ParseConfig(excludePaths, plainTextMasks);
    }

    public ParseConfig withPlainTextMasks(List<String> plainTextMasks) {
        return new ParseConfig(excludePaths, plainTextMasks);
    }
}
