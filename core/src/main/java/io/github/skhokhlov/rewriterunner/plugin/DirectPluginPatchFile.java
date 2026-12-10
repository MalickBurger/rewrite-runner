package io.github.skhokhlov.rewriterunner.plugin;

import java.nio.file.Path;

/** Internal API: not part of the supported library surface. */
public record DirectPluginPatchFile(Path file, Path baseDir) {}
