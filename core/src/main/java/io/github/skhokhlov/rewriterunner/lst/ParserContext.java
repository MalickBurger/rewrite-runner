package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.RunnerLogger;

import org.jspecify.annotations.Nullable;
import org.openrewrite.java.internal.JavaTypeCache;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

/** Project facilities shared by the parsers participating in one LST build. */
public final class ParserContext {
    private final Path projectDir;
    private final List<Path> classpath;
    private final JavaTypeCache typeCache;
    private final RunnerLogger logger;
    private final Supplier<List<Path>> gradleClasspath;
    private @Nullable List<Path> gradleDslClasspath;

    /**
     * Internal API: not part of the supported library surface. Contexts are created by the LST
     * builder.
     */
    public ParserContext(
            Path projectDir,
            List<Path> classpath,
            JavaTypeCache typeCache,
            RunnerLogger logger,
            Supplier<List<Path>> gradleClasspath) {
        this.projectDir = projectDir;
        this.classpath = classpath;
        this.typeCache = typeCache;
        this.logger = logger;
        this.gradleClasspath = gradleClasspath;
    }

    public Path getProjectDir() {
        return projectDir;
    }

    public List<Path> getClasspath() {
        return classpath;
    }

    public JavaTypeCache getTypeCache() {
        return typeCache;
    }

    public RunnerLogger getLogger() {
        return logger;
    }

    /** Gradle installation libraries, resolved lazily only when requested. */
    public synchronized List<Path> getGradleDslClasspath() {
        if (gradleDslClasspath == null) {
            gradleDslClasspath = gradleClasspath.get();
        }
        return gradleDslClasspath;
    }
}
