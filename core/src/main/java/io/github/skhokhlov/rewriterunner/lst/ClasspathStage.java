package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;

/** One stage in the ordered LST classpath-resolution fall-through chain. */
public interface ClasspathStage {
    /** Returns null to fall through to the next stage; non-null terminates resolution. */
    @Nullable ClasspathResolutionResult resolve(Path projectDir, List<ParseFailure> parseFailures);
}
