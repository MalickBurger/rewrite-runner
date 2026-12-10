package io.github.skhokhlov.rewriterunner.lst.utils;

import java.nio.file.Path;

/**
 * A directory to invoke a build tool in, with the tool to use there.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record BuildUnit(Path dir, BuildToolKind tool) {}
