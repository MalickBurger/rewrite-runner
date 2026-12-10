package io.github.skhokhlov.rewriterunner.lst;

import org.openrewrite.Parser;
import org.openrewrite.text.PlainTextParser;

import java.util.Map;

public class ClasspathLanguageProvider implements ParserProvider {
    @Override
    public boolean requiresClasspath() {
        return true;
    }

    @Override
    public Parser create(ParserContext context, Map<String, String> options) {
        TestLanguageProvider.contexts.add(context);
        return PlainTextParser.builder().build();
    }
}
