package io.github.skhokhlov.rewriterunner.apply;

import org.openrewrite.Result;

/** The kind of file change represented by an OpenRewrite {@link Result}. */
public enum ChangeKind {
    CREATED,
    MODIFIED,
    DELETED;

    public static ChangeKind from(Result result) {
        if (result.getBefore() == null) {
            return CREATED;
        }
        if (result.getAfter() == null) {
            return DELETED;
        }
        return MODIFIED;
    }
}
