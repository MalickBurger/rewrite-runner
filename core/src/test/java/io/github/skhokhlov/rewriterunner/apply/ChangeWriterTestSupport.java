package io.github.skhokhlov.rewriterunner.apply;

import org.jspecify.annotations.Nullable;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.Result;
import org.openrewrite.SourceFile;
import org.openrewrite.text.PlainText;
import org.openrewrite.text.PlainTextParser;

import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;

public final class ChangeWriterTestSupport {
    private static final InMemoryExecutionContext PLAIN_TEXT_CONTEXT =
            new InMemoryExecutionContext(throwable -> {});

    private ChangeWriterTestSupport() {}

    public static SourceFile plainText(String path, String text) {
        List<SourceFile> parsed =
                new PlainTextParser()
                        .parse(PLAIN_TEXT_CONTEXT, text)
                        .map(it -> (SourceFile) ((PlainText) it).withSourcePath(Path.of(path)))
                        .toList();
        if (parsed.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (parsed.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return parsed.get(0);
    }

    public static Result rewriteResult(
            String path, @Nullable String before, @Nullable String after) {
        return rewriteResult(path, before, after, path);
    }

    public static Result rewriteResult(
            String path, @Nullable String before, @Nullable String after, String afterPath) {
        return new Result(
                before != null ? plainText(path, before) : null,
                after != null ? plainText(afterPath, after) : null,
                List.of());
    }
}
