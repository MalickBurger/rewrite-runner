package io.github.skhokhlov.rewriterunner.integration;

import io.github.skhokhlov.rewriterunner.lst.ParserContext;
import io.github.skhokhlov.rewriterunner.lst.ParserFileSelection;
import io.github.skhokhlov.rewriterunner.lst.ParserProvider;

import org.openrewrite.Parser;
import org.openrewrite.text.PlainTextParser;

import java.util.Map;
import java.util.Set;

public class IntegrationLanguageProvider implements ParserProvider {
    public IntegrationLanguageProvider() {}

    @Override
    public ParserFileSelection defaultSelection() {
        return new ParserFileSelection(Set.of(".language"));
    }

    @Override
    public Parser create(ParserContext context, Map<String, String> options) {
        return PlainTextParser.builder().build();
    }
}
