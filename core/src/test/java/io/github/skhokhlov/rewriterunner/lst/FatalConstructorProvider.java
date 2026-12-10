package io.github.skhokhlov.rewriterunner.lst;

import org.openrewrite.Parser;

import java.util.Map;

public class FatalConstructorProvider implements ParserProvider {
    public FatalConstructorProvider() {
        throw new AssertionError("fatal constructor failure");
    }

    @Override
    public Parser create(ParserContext context, Map<String, String> options) {
        throw new IllegalStateException("Unreachable");
    }
}
