package io.github.skhokhlov.rewriterunner.lst;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A transportable parser configuration. {@code id} is unique within the runner; {@code overrides}
 * names the registrations this one explicitly takes precedence over when both select the same file.
 * Unresolved overlaps are errors. Order never supplies precedence.
 */
public record ParserRegistration(
        String id,
        String providerClassName,
        ParserFileSelection selection,
        Map<String, String> options,
        Set<String> overrides) {
    public ParserRegistration(String id, String providerClassName, ParserFileSelection selection) {
        this(id, providerClassName, selection, Map.of(), Set.of());
    }

    public ParserRegistration(
            String id,
            String providerClassName,
            ParserFileSelection selection,
            Map<String, String> options) {
        this(id, providerClassName, selection, options, Set.of());
    }

    /** Internal API: not part of the supported library surface. */
    public ParserRegistration snapshot() {
        return new ParserRegistration(
                id,
                providerClassName,
                new ParserFileSelection(
                        copySet(selection.extensions()),
                        copySet(selection.fileNames()),
                        List.copyOf(selection.pathGlobs()),
                        copySet(selection.fileNamePrefixes()),
                        copySet(selection.prefixExcludedExtensions())),
                Collections.unmodifiableMap(new LinkedHashMap<>(options)),
                copySet(overrides));
    }

    private static Set<String> copySet(Set<String> source) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(source));
    }

    public ParserRegistration withId(String id) {
        return new ParserRegistration(id, providerClassName, selection, options, overrides);
    }

    public ParserRegistration withProviderClassName(String providerClassName) {
        return new ParserRegistration(id, providerClassName, selection, options, overrides);
    }

    public ParserRegistration withSelection(ParserFileSelection selection) {
        return new ParserRegistration(id, providerClassName, selection, options, overrides);
    }

    public ParserRegistration withOptions(Map<String, String> options) {
        return new ParserRegistration(id, providerClassName, selection, options, overrides);
    }

    public ParserRegistration withOverrides(Set<String> overrides) {
        return new ParserRegistration(id, providerClassName, selection, options, overrides);
    }
}
