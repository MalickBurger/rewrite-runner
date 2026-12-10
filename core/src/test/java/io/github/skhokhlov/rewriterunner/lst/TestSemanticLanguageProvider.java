package io.github.skhokhlov.rewriterunner.lst;

import org.openrewrite.Parser;
import org.openrewrite.json.JsonParser;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

public class TestSemanticLanguageProvider implements ParserProvider {
    @Override
    public ParserFileSelection defaultSelection() {
        return new ParserFileSelection(Set.of(".semantic"));
    }

    @Override
    public Parser create(ParserContext context, Map<String, String> options) {
        return new JsonParser() {
            @Override
            public boolean accept(Path path) {
                return true;
            }
        };
    }
}
