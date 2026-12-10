package io.github.skhokhlov.rewriterunner;

import java.nio.file.Path;
import java.util.List;

/**
 * Structured inputs for {@link WorkerCommandFactory}.
 *
 * @param classpath Coordinator classpath with relative and empty entries resolved before the
 *     directory change.
 */
public record WorkerCommandRequest(
        Path javaExecutable,
        String classpath,
        String mainClass,
        Path requestDirectory,
        Path requestFile,
        Path responseFile,
        List<String> jvmArgs) {}
