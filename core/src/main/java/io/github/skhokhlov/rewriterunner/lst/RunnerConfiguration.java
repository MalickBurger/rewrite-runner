package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Mutable configuration exposed by RewriteRunner.Builder.configure; changes are snapshotted. */
public final class RunnerConfiguration {
    private final List<ParserRegistration> parsers;

    /** Internal API: not part of the supported library surface. */
    public RunnerConfiguration(List<ParserRegistration> registrations) {
        this.parsers = new ArrayList<>(registrations);
    }

    public List<ParserRegistration> getParsers() {
        return parsers;
    }

    /** Register a provider explicitly, using its defaults. */
    public void registerParser(String id, Class<? extends ParserProvider> provider) {
        registerParser(id, provider, null, Map.of(), Set.of());
    }

    /** Register a provider explicitly, using its defaults unless {@code selection} is supplied. */
    public void registerParser(
            String id,
            Class<? extends ParserProvider> provider,
            @Nullable ParserFileSelection selection) {
        registerParser(id, provider, selection, Map.of(), Set.of());
    }

    public void registerParser(
            String id,
            Class<? extends ParserProvider> provider,
            @Nullable ParserFileSelection selection,
            Map<String, String> options) {
        registerParser(id, provider, selection, options, Set.of());
    }

    public void registerParser(
            String id,
            Class<? extends ParserProvider> provider,
            @Nullable ParserFileSelection selection,
            Map<String, String> options,
            Set<String> overrides) {
        parsers.add(
                new ParserRegistration(
                        id,
                        provider.getName(),
                        selection != null ? selection : defaultSelection(provider),
                        options,
                        overrides));
    }

    private static ParserFileSelection defaultSelection(Class<? extends ParserProvider> provider) {
        try {
            return provider.getConstructor().newInstance().defaultSelection();
        } catch (NoSuchMethodException
                | InstantiationException
                | IllegalAccessException
                | InvocationTargetException e) {
            throw Unchecked.rethrow(e);
        }
    }
}
