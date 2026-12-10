package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.lst.utils.FileCollector;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

/**
 * One ownership resolver shared by Stage 0 exclusions, specialized selection and full fallback.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class ParserRegistry {
    private final List<ParserRegistration> registrations;
    private final Map<String, ParserRegistration> defaults;
    private final boolean customized;
    private final Map<ParserRegistration, Selection> selections;

    public ParserRegistry(List<ParserRegistration> registrations) {
        List<ParserRegistration> snapshots = new ArrayList<>(registrations.size());
        for (ParserRegistration registration : registrations) {
            snapshots.add(registration.snapshot());
        }
        this.registrations = snapshots;
        Map<String, ParserRegistration> builtins = new LinkedHashMap<>();
        for (ParserRegistration registration : BuiltinParserProviders.registrations()) {
            builtins.put(registration.id(), registration);
        }
        this.defaults = builtins;
        this.customized = !this.registrations.equals(new ArrayList<>(defaults.values()));
        Map<ParserRegistration, Selection> selectionsByRegistration = new LinkedHashMap<>();
        for (ParserRegistration registration : this.registrations) {
            selectionsByRegistration.put(registration, new Selection(registration.selection()));
        }
        this.selections = selectionsByRegistration;

        Set<String> distinctIds = new LinkedHashSet<>();
        for (ParserRegistration registration : this.registrations) {
            distinctIds.add(registration.id());
        }
        if (distinctIds.size() != this.registrations.size()) {
            throw new IllegalArgumentException("Parser registration IDs must be unique");
        }
        for (ParserRegistration registration : this.registrations) {
            if (registration.id().isBlank()) {
                throw new IllegalArgumentException("Parser registration ID must not be blank");
            }
            if (registration.providerClassName().isBlank()) {
                throw new IllegalArgumentException(
                        "Parser provider class must not be blank: " + registration.id());
            }
            if (registration.overrides().contains(registration.id())) {
                throw new IllegalArgumentException(
                        "Parser '" + registration.id() + "' cannot override itself");
            }
            boolean leadingDots = true;
            for (String extension : registration.selection().extensions()) {
                if (!(extension.startsWith(".") && extension.length() > 1)) {
                    leadingDots = false;
                    break;
                }
            }
            if (!leadingDots) {
                throw new IllegalArgumentException(
                        "Parser '" + registration.id() + "' extensions must include a leading dot");
            }
        }
        // Precedence must be acyclic even if the corresponding files aren't present in this run.
        Map<String, ParserRegistration> byId = new LinkedHashMap<>();
        for (ParserRegistration registration : this.registrations) {
            byId.put(registration.id(), registration);
        }
        Set<String> visited = new LinkedHashSet<>();
        LinkedHashSet<String> visiting = new LinkedHashSet<>();
        for (ParserRegistration registration : this.registrations) {
            visit(registration.id(), byId, visited, visiting);
        }
    }

    // NOTE(java-port): the local `fun visit(id)` of the Kotlin init block.
    private static void visit(
            String id,
            Map<String, ParserRegistration> byId,
            Set<String> visited,
            LinkedHashSet<String> visiting) {
        if (visited.contains(id)) {
            return;
        }
        if (!visiting.add(id)) {
            throw new IllegalArgumentException(
                    "Cyclic parser overrides: " + visiting + " -> " + id);
        }
        ParserRegistration registration = byId.get(id);
        if (registration != null) {
            for (String override : registration.overrides()) {
                visit(override, byId, visited, visiting);
            }
        }
        visiting.remove(id);
        visited.add(id);
    }

    public List<ParserRegistration> getRegistrations() {
        return registrations;
    }

    public boolean getCustomized() {
        return customized;
    }

    public boolean isSpecialized(ParserRegistration registration) {
        return Set.of("hcl", "protobuf", "docker").contains(registration.id())
                || isCustomized(registration);
    }

    public boolean isCustomized(ParserRegistration registration) {
        return !Objects.equals(defaults.get(registration.id()), registration);
    }

    public ParserProvider loadProvider(ParserRegistration registration) {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            if (loader == null) {
                loader = ParserProvider.class.getClassLoader();
            }
            ParserProvider provider =
                    Class.forName(registration.providerClassName(), true, loader)
                            .asSubclass(ParserProvider.class)
                            .getConstructor()
                            .newInstance();
            return provider;
        } catch (Exception failure) {
            Throwable cause = failure;
            if (failure instanceof InvocationTargetException invocation
                    && invocation.getTargetException() != null) {
                cause = invocation.getTargetException();
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                    "Cannot load parser '"
                            + registration.id()
                            + "' "
                            + "provider '"
                            + registration.providerClassName()
                            + "'. It must implement ParserProvider, have a public no-argument"
                            + " constructor, and be on the execution runtime classpath.",
                    cause);
        }
    }

    public Map<ParserRegistration, List<Path>> collect(
            Path projectDir, List<String> excludePaths, List<String> plainTextMasks) {
        return collect(projectDir, excludePaths, plainTextMasks, Set.of(), false);
    }

    public Map<ParserRegistration, List<Path>> collect(
            Path projectDir,
            List<String> excludePaths,
            List<String> plainTextMasks,
            Set<String> restrictToExtensions) {
        return collect(projectDir, excludePaths, plainTextMasks, restrictToExtensions, false);
    }

    public Map<ParserRegistration, List<Path>> collect(
            Path projectDir,
            List<String> excludePaths,
            List<String> plainTextMasks,
            boolean specializedOnly) {
        return collect(projectDir, excludePaths, plainTextMasks, Set.of(), specializedOnly);
    }

    public Map<ParserRegistration, List<Path>> collect(
            Path projectDir,
            List<String> excludePaths,
            List<String> plainTextMasks,
            Set<String> restrictToExtensions,
            boolean specializedOnly) {
        List<PathMatcher> exclusions = new ArrayList<>(excludePaths.size());
        for (String excludePath : excludePaths) {
            exclusions.add(FileSystems.getDefault().getPathMatcher("glob:" + excludePath));
        }
        Selection masks =
                new Selection(new ParserFileSelection(Set.of(), Set.of(), plainTextMasks));
        Map<ParserRegistration, List<Path>> result = new LinkedHashMap<>();
        try {
            Files.walkFileTree(
                    projectDir,
                    new SimpleFileVisitor<Path>() {
                        @Override
                        public FileVisitResult preVisitDirectory(
                                Path dir, BasicFileAttributes attrs) {
                            if (dir.equals(projectDir)) {
                                return FileVisitResult.CONTINUE;
                            }
                            Path relative = projectDir.relativize(dir);
                            boolean inExcludedDir = false;
                            for (Path part : relative) {
                                if (FileCollector.DEFAULT_EXCLUDED_DIRS.contains(part.toString())) {
                                    inExcludedDir = true;
                                    break;
                                }
                            }
                            if (inExcludedDir || matchesAny(exclusions, relative)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            } else {
                                return FileVisitResult.CONTINUE;
                            }
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (!Files.isRegularFile(file)) {
                                return FileVisitResult.CONTINUE;
                            }
                            Path relative = projectDir.relativize(file);
                            if (matchesAny(exclusions, relative)) {
                                return FileVisitResult.CONTINUE;
                            }
                            List<ParserRegistration> candidates = new ArrayList<>();
                            for (ParserRegistration registration : registrations) {
                                if (selection(registration).matches(relative)) {
                                    candidates.add(registration);
                                }
                            }
                            List<ParserRegistration> winners = new ArrayList<>();
                            for (ParserRegistration candidate : candidates) {
                                boolean overridden = false;
                                for (ParserRegistration other : candidates) {
                                    if (other.overrides().contains(candidate.id())) {
                                        overridden = true;
                                        break;
                                    }
                                }
                                if (!overridden) {
                                    winners.add(candidate);
                                }
                            }
                            if (winners.size() > 1) {
                                List<String> ids = new ArrayList<>(winners.size());
                                for (ParserRegistration winner : winners) {
                                    ids.add(winner.id());
                                }
                                throw new IllegalArgumentException(
                                        "Ambiguous parser ownership for '"
                                                + relative
                                                + "': "
                                                + String.join(", ", ids)
                                                + ". "
                                                + "Declare an explicit override.");
                            }
                            @Nullable ParserRegistration owner;
                            if (winners.size() == 1) {
                                owner = winners.get(0);
                            } else if (candidates.isEmpty()
                                    && restrictToExtensions.isEmpty()
                                    && masks.matches(relative)
                                    && withinPlainTextLimit(file)) {
                                owner = null;
                                for (ParserRegistration registration : registrations) {
                                    if (registration.id().equals("plain-text")) {
                                        owner = registration;
                                        break;
                                    }
                                }
                            } else {
                                owner = null;
                            }
                            boolean dockerName = false;
                            for (String prefix : List.of("dockerfile", "containerfile")) {
                                String fileName = file.getFileName().toString();
                                if (fileName.regionMatches(true, 0, prefix, 0, prefix.length())) {
                                    dockerName = true;
                                    break;
                                }
                            }
                            // The legacy restricted pass recognizes Dockerfile names even when
                            // their
                            // suffix belongs to a non-specialized built-in (e.g. Dockerfile.json).
                            // Keep that fallback unless an explicit registration changed ownership.
                            if (dockerName
                                    && owner != null
                                    && !isSpecialized(owner)
                                    && (specializedOnly
                                            || restrictToExtensions.contains(".dockerfile"))) {
                                @Nullable ParserRegistration legacyDocker = null;
                                for (ParserRegistration registration : registrations) {
                                    if (registration.id().equals("docker")
                                            && registration.equals(defaults.get("docker"))) {
                                        legacyDocker = registration;
                                        break;
                                    }
                                }
                                if (legacyDocker != null) {
                                    owner = legacyDocker;
                                }
                            }
                            boolean dockerFallback =
                                    owner != null
                                            && owner.id().equals("docker")
                                            && dockerName
                                            && restrictToExtensions.contains(".dockerfile");
                            boolean extensionInScope =
                                    restrictToExtensions.isEmpty()
                                            || restrictToExtensions.contains(
                                                    ("." + extension(file))
                                                            .toLowerCase(Locale.ROOT))
                                            || dockerFallback;
                            if (owner != null
                                    && extensionInScope
                                    && (!specializedOnly || isSpecialized(owner))) {
                                result.computeIfAbsent(owner, key -> new ArrayList<>()).add(file);
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        Map<ParserRegistration, List<Path>> collected = new LinkedHashMap<>();
        for (ParserRegistration registration : registrations) {
            List<Path> files = result.get(registration);
            if (files != null) {
                collected.put(registration, List.copyOf(files));
            }
        }
        return collected;
    }

    // NOTE(java-port): Kotlin `selections.getValue(registration)`.
    private Selection selection(ParserRegistration registration) {
        Selection selection = selections.get(registration);
        if (selection == null) {
            throw new NoSuchElementException("Key " + registration + " is missing in the map.");
        }
        return selection;
    }

    private static boolean matchesAny(List<PathMatcher> matchers, Path relative) {
        for (PathMatcher matcher : matchers) {
            if (matcher.matches(relative)) {
                return true;
            }
        }
        return false;
    }

    private boolean withinPlainTextLimit(Path file) {
        try {
            return Files.size(file) <= FileCollector.PLAIN_TEXT_SIZE_THRESHOLD_MB * 1024L * 1024L;
        } catch (Exception ignored) {
            return false;
        }
    }

    // NOTE(java-port): Kotlin `Path.extension` — "" when the file name has no dot.
    private static String extension(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            return "";
        }
        String name = fileName.toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    private static final class Selection {
        private final Set<String> extensions;
        private final Set<String> names;
        private final List<String> prefixes;
        private final Set<String> excluded;
        private final List<PathMatcher> globs;

        Selection(ParserFileSelection selection) {
            Set<String> lowerExtensions = new LinkedHashSet<>();
            for (String extension : selection.extensions()) {
                lowerExtensions.add(extension.toLowerCase(Locale.ROOT));
            }
            this.extensions = lowerExtensions;
            this.names = selection.fileNames();
            List<String> lowerPrefixes = new ArrayList<>();
            for (String prefix : selection.fileNamePrefixes()) {
                lowerPrefixes.add(prefix.toLowerCase(Locale.ROOT));
            }
            this.prefixes = lowerPrefixes;
            Set<String> lowerExcluded = new LinkedHashSet<>();
            for (String extension : selection.prefixExcludedExtensions()) {
                lowerExcluded.add(extension.toLowerCase(Locale.ROOT));
            }
            this.excluded = lowerExcluded;
            List<PathMatcher> matchers = new ArrayList<>();
            for (String glob : selection.pathGlobs()) {
                List<String> patterns;
                if (glob.startsWith("**/")) {
                    patterns = List.of(glob, glob.substring("**/".length()));
                } else {
                    patterns = List.of(glob);
                }
                for (String pattern : patterns) {
                    matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + pattern));
                }
            }
            this.globs = matchers;
        }

        boolean matches(Path relative) {
            String extension = ("." + extension(relative)).toLowerCase(Locale.ROOT);
            String name = relative.getFileName().toString();
            if (extensions.contains(extension)
                    || names.contains(name)
                    || matchesAny(globs, relative)) {
                return true;
            }
            if (excluded.contains(extension)) {
                return false;
            }
            String lowerName = name.toLowerCase(Locale.ROOT);
            for (String prefix : prefixes) {
                if (lowerName.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Escape a literal project-relative path for the build plugins' glob exclusions.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public static String literalExclusion(Path path) {
        List<String> parts = new ArrayList<>();
        for (Path part : path) {
            StringBuilder escaped = new StringBuilder();
            for (char ch : part.toString().toCharArray()) {
                if ("\\*?[]{}".indexOf(ch) >= 0) {
                    escaped.append('\\');
                }
                escaped.append(ch);
            }
            parts.add(escaped.toString());
        }
        return String.join("/", parts);
    }
}
