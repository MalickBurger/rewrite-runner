package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.lst.utils.FileCollector;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

class ParserRegistryTest {
    private Path dir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("parser-ownership-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(dir);
    }

    private void seed(String... paths) throws IOException {
        for (String it : paths) {
            Path p = dir.resolve(it);
            Files.createDirectories(p.getParent());
            Files.writeString(p, "content");
        }
    }

    private static ParserRegistration custom(
            String id, ParserFileSelection selection, String... overrides) {
        return new ParserRegistration(
                id,
                "example.Provider",
                selection,
                Map.of(),
                new LinkedHashSet<>(Arrays.asList(overrides)));
    }

    private Map<String, String> ownership(ParserRegistry registry) {
        Map<String, String> result = new LinkedHashMap<>();
        registry.collect(dir, List.of(), List.of())
                .forEach((registration, files) -> {
                    for (Path it : files) {
                        result.put(
                                dir.relativize(it).toString().replace('\\', '/'),
                                registration.id());
                    }
                });
        return result;
    }

    private static <T> List<T> flatten(Collection<List<T>> values) {
        List<T> result = new ArrayList<>();
        values.forEach(result::addAll);
        return result;
    }

    private static <T> List<T> plus(List<T> list, T element) {
        List<T> result = new ArrayList<>(list);
        result.add(element);
        return result;
    }

    @Test
    @DisplayName("default ownership preserves filenames, filtering and plaintext fallback")
    void defaultOwnershipPreservesFilenamesFilteringAndPlaintextFallback() throws Exception {
        seed(
                "a.java",
                "test/A.KT",
                "build.gradle.kts",
                "plain.kts",
                "pom.xml",
                "module/pom.xml",
                "schema.xml",
                "Dockerfile",
                "dockerfile.dev",
                "Dockerfile.json",
                "Containerfile",
                "image.CONTAINERFILE",
                "main.TF",
                "thing.proto",
                "a.yaml",
                "a.yml",
                "package.json",
                "a.properties",
                "a.toml",
                "README.md",
                "build/ignored.java",
                "node_modules/a.json",
                "ignored/a.xml");
        List<String> masks = List.of("**/README.md");
        Map<ParserRegistration, List<Path>> collected =
                new ParserRegistry(BuiltinParserProviders.registrations())
                        .collect(dir, List.of("ignored/**"), masks);
        Set<Path> actual =
                flatten(collected.values()).stream()
                        .map(it -> dir.relativize(it))
                        .collect(Collectors.toSet());
        Map<String, List<Path>> legacy =
                new FileCollector()
                        .collectFiles(
                                dir,
                                FileCollector.DEFAULT_EXTENSIONS,
                                List.of("ignored/**"),
                                masks);
        assertEquals(
                flatten(legacy.values()).stream()
                        .map(it -> dir.relativize(it))
                        .collect(Collectors.toSet()),
                actual);
        Map<String, String> owners = new LinkedHashMap<>();
        collected.forEach((r, fs) -> {
            for (Path it : fs) {
                owners.put(it.getFileName().toString(), r.id());
            }
        });
        assertEquals("maven", owners.get("pom.xml"));
        assertEquals("gradle-kotlin", owners.get("build.gradle.kts"));
        assertEquals("json", owners.get("Dockerfile.json"));
        assertEquals("plain-text", owners.get("README.md"));
    }

    @Test
    @DisplayName(
            "Maven and XML overrides require an explicit winner for overlapping custom assignments")
    void mavenAndXmlOverridesRequireAnExplicitWinnerForOverlappingCustomAssignments()
            throws Exception {
        seed("schemas/pom.xml", "schemas/types.xml", "normal.xml", "pom.xml");
        List<ParserRegistration> defaults = BuiltinParserProviders.registrations();
        ParserRegistration schema =
                custom(
                        "schema",
                        new ParserFileSelection(Set.of(), Set.of(), List.of("schemas/**")),
                        "xml");
        IllegalArgumentException error =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ownership(new ParserRegistry(plus(defaults, schema))));
        assertTrue(error.getMessage().contains("schemas"));
        assertTrue(error.getMessage().contains("maven"));
        assertTrue(error.getMessage().contains("schema"));
        Map<String, String> expected =
                Map.of(
                        "schemas/pom.xml", "schema",
                        "schemas/types.xml", "schema",
                        "normal.xml", "xml",
                        "pom.xml", "maven");
        assertEquals(
                expected,
                ownership(
                        new ParserRegistry(
                                plus(defaults, schema.withOverrides(Set.of("xml", "maven"))))));
        List<ParserRegistration> schemaFirst = new ArrayList<>();
        schemaFirst.add(schema.withOverrides(Set.of("xml", "maven")));
        schemaFirst.addAll(defaults);
        assertEquals(expected, ownership(new ParserRegistry(schemaFirst)));
    }

    @Test
    @DisplayName("custom extensions and root-level globs participate in specialized ownership")
    void customExtensionsAndRootLevelGlobsParticipateInSpecializedOwnership() throws Exception {
        seed(
                "entry.MYLANG",
                "module/other.mylang",
                "config.json",
                "untouched.properties",
                "build/skip.mylang");
        ParserRegistration extension =
                custom("language", new ParserFileSelection(Set.of(".mylang")));
        ParserRegistration json =
                custom(
                        "custom-json",
                        new ParserFileSelection(Set.of(), Set.of(), List.of("**/config.json")),
                        "json");
        ParserRegistry registry =
                new ParserRegistry(
                        plus(plus(BuiltinParserProviders.registrations(), extension), json));
        List<Path> owned = flatten(registry.collect(dir, List.of(), List.of(), true).values());
        assertEquals(
                Set.of("entry.MYLANG", "other.mylang", "config.json"),
                owned.stream().map(it -> it.getFileName().toString()).collect(Collectors.toSet()));
    }

    @Test
    @DisplayName("replacing the plain-text provider retains fallback ownership")
    void replacingThePlainTextProviderRetainsFallbackOwnership() throws Exception {
        seed("README.md", "app.properties");
        List<ParserRegistration> defaults =
                BuiltinParserProviders.registrations().stream()
                        .map(it -> {
                            if (it.id().equals("plain-text")) {
                                return it.withProviderClassName("example.Provider");
                            } else {
                                return it;
                            }
                        })
                        .toList();
        Map<ParserRegistration, List<Path>> owned =
                new ParserRegistry(defaults).collect(dir, List.of(), List.of("**/README.md"), true);
        assertEquals(
                Set.of("README.md"),
                flatten(owned.values()).stream()
                        .map(it -> it.getFileName().toString())
                        .collect(Collectors.toSet()));
    }

    @Test
    @DisplayName("extension restrictions preserve Docker filename fallback semantics")
    void extensionRestrictionsPreserveDockerFilenameFallbackSemantics() throws Exception {
        seed(
                "Dockerfile",
                "Dockerfile.dev",
                "Dockerfile.json",
                "image.dockerfile",
                "image.containerfile");
        Set<String> restricted = Set.of(".dockerfile");
        Set<String> actual =
                flatten(
                                new ParserRegistry(BuiltinParserProviders.registrations())
                                        .collect(dir, List.of(), List.of(), restricted)
                                        .values())
                        .stream()
                        .map(it -> it.getFileName().toString())
                        .collect(Collectors.toSet());
        Set<String> legacy =
                flatten(new FileCollector().collectFiles(dir, restricted, List.of()).values())
                        .stream()
                        .map(it -> it.getFileName().toString())
                        .collect(Collectors.toSet());
        assertEquals(legacy, actual);
    }

    @Test
    @DisplayName("invalid precedence and duplicate IDs fail before collecting any files")
    void invalidPrecedenceAndDuplicateIdsFailBeforeCollectingAnyFiles() {
        ParserRegistration a = custom("a", new ParserFileSelection(), "b");
        ParserRegistration b = custom("b", new ParserFileSelection(), "a");
        assertThrows(IllegalArgumentException.class, () -> new ParserRegistry(List.of(a, b)));
        assertThrows(IllegalArgumentException.class, () -> new ParserRegistry(List.of(a, a)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ParserRegistry(List.of(a.withOverrides(Set.of("a")))));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ParserRegistry(
                                List.of(a.withSelection(new ParserFileSelection(Set.of("java"))))));
    }

    @Test
    @DisplayName("literal Stage 0 exclusions do not broaden filenames containing glob characters")
    void literalStage0ExclusionsDoNotBroadenFilenamesContainingGlobCharacters() {
        Path file = Path.of("schemas", "a[1]{x}.lang");
        PathMatcher matcher =
                FileSystems.getDefault()
                        .getPathMatcher("glob:" + ParserRegistry.literalExclusion(file));
        assertTrue(matcher.matches(file));
        assertTrue(!matcher.matches(Path.of("schemas", "a1x-other.lang")));
    }

    /** Best-effort recursive delete, as Kotlin's {@code File.deleteRecursively()}. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            ok[0] = false;
                        }
                    });
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return ok[0];
    }
}
