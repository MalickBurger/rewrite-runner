package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;
import org.openrewrite.ExecutionContext;
import org.openrewrite.Parser;
import org.openrewrite.SourceFile;
import org.openrewrite.text.PlainTextParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** A library-provided parser, intentionally independent of any built-in language's file suffix. */
public class TestLanguageProvider implements ParserProvider {
    public static final List<ParserContext> contexts = new ArrayList<>();
    public static final List<List<Path>> batches = new ArrayList<>();

    @Override
    public ParserFileSelection defaultSelection() {
        return new ParserFileSelection(Set.of(".mylang"));
    }

    @Override
    public Parser create(ParserContext context, Map<String, String> options) {
        contexts.add(context);
        String marker = options.get("marker");
        if (marker != null) {
            try {
                Files.writeString(context.getProjectDir().resolve("provider.log"), marker);
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        }
        return new Parser() {
            @Override
            public boolean accept(Path path) {
                return true;
            }

            @Override
            public Path sourcePathFromSourceText(Path prefix, String sourceCode) {
                return prefix.resolve("source.mylang");
            }

            @Override
            public Stream<SourceFile> parseInputs(
                    Iterable<Parser.Input> sources,
                    @Nullable Path relativeTo,
                    ExecutionContext ctx) {
                List<Parser.Input> inputs = new ArrayList<>();
                sources.forEach(inputs::add);
                batches.add(inputs.stream().map(Parser.Input::getPath).toList());
                String mode = options.get("mode");
                if ("throw".equals(mode)) {
                    throw new IllegalStateException("custom batch failure");
                } else if ("fatal".equals(mode)) {
                    throw new LinkageError("custom fatal error");
                } else if ("drop".equals(mode)) {
                    return Stream.empty();
                }
                return PlainTextParser.builder().build().parseInputs(inputs, relativeTo, ctx);
            }
        };
    }
}
