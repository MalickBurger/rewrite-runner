package io.github.skhokhlov.rewriterunner.lst;

import org.openrewrite.Parser;

import java.util.Map;

public class FailingLanguageProvider implements ParserProvider {
    @Override
    public Parser create(ParserContext context, Map<String, String> options) {
        throw new IllegalStateException("bad provider settings");
    }
}
