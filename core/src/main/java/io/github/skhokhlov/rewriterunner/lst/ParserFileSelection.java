package io.github.skhokhlov.rewriterunner.lst;

import java.util.List;
import java.util.Set;

/**
 * Alternative file selectors (a match of any selector is sufficient). Extensions include the
 * leading dot and match without case sensitivity. Names are exact; prefixes ignore case. Globs are
 * project-relative; recursive directory prefixes also match the project root.
 *
 * @param prefixExcludedExtensions Extensions excluded from prefix matching, preserving Dockerfile
 *     name fallback semantics.
 */
public record ParserFileSelection(
        Set<String> extensions,
        Set<String> fileNames,
        List<String> pathGlobs,
        Set<String> fileNamePrefixes,
        Set<String> prefixExcludedExtensions) {
    public ParserFileSelection() {
        this(Set.of(), Set.of(), List.of(), Set.of(), Set.of());
    }

    public ParserFileSelection(Set<String> extensions) {
        this(extensions, Set.of(), List.of(), Set.of(), Set.of());
    }

    public ParserFileSelection(Set<String> extensions, Set<String> fileNames) {
        this(extensions, fileNames, List.of(), Set.of(), Set.of());
    }

    public ParserFileSelection(
            Set<String> extensions, Set<String> fileNames, List<String> pathGlobs) {
        this(extensions, fileNames, pathGlobs, Set.of(), Set.of());
    }

    public ParserFileSelection(
            Set<String> extensions,
            Set<String> fileNames,
            List<String> pathGlobs,
            Set<String> fileNamePrefixes) {
        this(extensions, fileNames, pathGlobs, fileNamePrefixes, Set.of());
    }

    public ParserFileSelection withExtensions(Set<String> extensions) {
        return new ParserFileSelection(
                extensions, fileNames, pathGlobs, fileNamePrefixes, prefixExcludedExtensions);
    }

    public ParserFileSelection withFileNames(Set<String> fileNames) {
        return new ParserFileSelection(
                extensions, fileNames, pathGlobs, fileNamePrefixes, prefixExcludedExtensions);
    }

    public ParserFileSelection withPathGlobs(List<String> pathGlobs) {
        return new ParserFileSelection(
                extensions, fileNames, pathGlobs, fileNamePrefixes, prefixExcludedExtensions);
    }

    public ParserFileSelection withFileNamePrefixes(Set<String> fileNamePrefixes) {
        return new ParserFileSelection(
                extensions, fileNames, pathGlobs, fileNamePrefixes, prefixExcludedExtensions);
    }

    public ParserFileSelection withPrefixExcludedExtensions(Set<String> prefixExcludedExtensions) {
        return new ParserFileSelection(
                extensions, fileNames, pathGlobs, fileNamePrefixes, prefixExcludedExtensions);
    }
}
