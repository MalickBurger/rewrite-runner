package io.github.skhokhlov.rewriterunner.apply;

import org.openrewrite.Result;
import org.openrewrite.SourceFile;

import java.util.List;

/**
 * Applies OpenRewrite results to a target.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public interface ChangeWriter {
    WriteOutcome apply(List<Result> results);

    /** The project-relative path a {@link Result} refers to, or {@code "(unknown)"}. */
    static String changePath(Result result) {
        SourceFile source = result.getAfter() != null ? result.getAfter() : result.getBefore();
        if (source == null || source.getSourcePath() == null) {
            return "(unknown)";
        }
        return source.getSourcePath().toString();
    }
}
