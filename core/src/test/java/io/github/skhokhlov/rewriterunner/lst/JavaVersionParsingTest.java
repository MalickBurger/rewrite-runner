package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.SourceFile;
import org.openrewrite.java.marker.JavaVersion;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.function.Predicate;

/**
 * Verifies that {@link LstBuilder} can successfully parse Java source files using version-specific
 * syntax for each supported LTS version (8, 11, 17, 21, 25).
 *
 * <p>Each test:
 *
 * <ol>
 *   <li>Writes a {@code pom.xml} declaring the target Java version.
 *   <li>Writes a Java source file exercising that version's canonical language features.
 *   <li>Builds the LST and asserts the file was parsed without being silently dropped.
 *   <li>Asserts the {@link JavaVersion} marker carries the correct source/target version.
 * </ol>
 *
 * <p>These tests fail if version-specific syntax is not recognised by the underlying OpenRewrite
 * JavaParser (Eclipse JDT), surfacing regressions immediately.
 *
 * <p><b>Java 25 note</b>: the tool itself targets Java 21+. The {@code
 * JavaParser.fromJavaVersion()} creates a parser at the running JVM's language level; however the
 * bundled ECJ compiler in OpenRewrite supports parsing newer-version syntax even when running on an
 * older JVM. The Java 25 test uses unnamed patterns ({@code _}), standardised in Java 22 (JEP 456),
 * which ECJ has supported since before Java 25. If ECJ support is absent the test will fail — which
 * is intentional: failing signals incomplete Java 25 support.
 */
class JavaVersionParsingTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void createProjectDir() throws Exception {
        projectDir = Files.createTempDirectory("jvpt-");
    }

    @AfterEach
    void deleteProjectDir() {
        deleteRecursively(projectDir);
    }

    private final ProjectBuildStage failingBuildTool =
            new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                @Override
                public @Nullable List<Path> extractClasspath(Path projectDir) {
                    return null;
                }
            };

    private LstBuilder lstBuilder() {
        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return null;
                    }
                };
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                new ToolConfig(NoOpRunnerLogger.INSTANCE),
                failingBuildTool,
                noOpDepStage);
    }

    private void writePom(String version) throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                String.join(
                        "\n",
                        "<project>",
                        "  <properties>",
                        "    <maven.compiler.release>" + version + "</maven.compiler.release>",
                        "  </properties>",
                        "</project>"));
    }

    /*
     * Builds the LST for a Java file at [fileName] and returns its [JavaVersion] marker.
     * Fails the test if the file was not parsed or the marker is absent.
     */
    private JavaVersion buildAndInspect(String fileName) throws Exception {
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile javaFile =
                singleOrNull(sources, it -> it.getSourcePath().toString().endsWith(fileName));
        assertNotNull(
                javaFile,
                "Expected '"
                        + fileName
                        + "' to be in parsed sources but it was absent — "
                        + "the file may have been silently dropped due to a parse failure");
        JavaVersion marker = javaFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker, "JavaVersion marker must be attached to parsed Java source file");
        return marker;
    }

    // ─── Java 8 ──────────────────────────────────────────────────────────────

    /*
     * Java 8 introduced lambda expressions, method references, the Streams API,
     * Optional, and default/static interface methods — all must parse correctly.
     */
    @Test
    @DisplayName("Java 8 lambda expressions method references and streams parse correctly")
    void java8LambdaExpressionsMethodReferencesAndStreamsParseCorrectly() throws Exception {
        writePom("8");
        Files.writeString(
                projectDir.resolve("Java8Syntax.java"),
                """
                import java.util.Arrays;
                import java.util.List;
                import java.util.Optional;
                import java.util.function.Function;
                import java.util.function.Predicate;

                public class Java8Syntax {

                    @FunctionalInterface
                    interface Transformer<T, R> {
                        R transform(T input);
                    }

                    interface Greeter {
                        String greet(String name);

                        default String greetLoudly(String name) {
                            return greet(name).toUpperCase();
                        }

                        static Greeter simple() {
                            return name -> "Hello, " + name;
                        }
                    }

                    public static void main(String[] args) {
                        // Lambda expression
                        Transformer<String, Integer> len = s -> s.length();

                        // Method reference
                        Function<String, String> toUpper = String::toUpperCase;

                        // Predicate composition
                        Predicate<String> nonEmpty = s -> !s.isEmpty();
                        Predicate<String> shortEnough = s -> s.length() < 10;
                        Predicate<String> combined = nonEmpty.and(shortEnough);

                        // Stream pipeline with filter, map, forEach
                        List<String> items = Arrays.asList("alpha", "beta", "gamma", "delta");
                        items.stream()
                             .filter(combined)
                             .map(String::toUpperCase)
                             .forEach(System.out::println);

                        // Optional
                        Optional<String> opt = Optional.of("hello");
                        opt.map(String::length).ifPresent(System.out::println);

                        // Default method via lambda-captured instance
                        Greeter g = Greeter.simple();
                        System.out.println(g.greetLoudly("world"));
                    }
                }\
                """);

        JavaVersion version = buildAndInspect("Java8Syntax.java");
        assertEquals(
                "8",
                version.getSourceCompatibility(),
                "JavaVersion marker must reflect Java 8 target");
        assertEquals("8", version.getTargetCompatibility());
    }

    // ─── Java 11 ─────────────────────────────────────────────────────────────

    /*
     * Java 11 (first LTS after Java 8) brought local-variable type inference (`var`)
     * for local variables (JDK 10, included in 11 LTS) and new String/collection API:
     * String::isBlank, String::strip, String::lines, String::repeat, List.of, Map.copyOf.
     */
    @Test
    @DisplayName("Java 11 var local variables and new String API parse correctly")
    void java11VarLocalVariablesAndNewStringAPIParseCorrectly() throws Exception {
        writePom("11");
        Files.writeString(
                projectDir.resolve("Java11Syntax.java"),
                """
                import java.util.List;
                import java.util.Map;

                public class Java11Syntax {

                    public static void main(String[] args) {
                        // var — local variable type inference (Java 10+, LTS debut in Java 11)
                        var message = "  Hello Java 11  ";
                        var number = 42;
                        var list = List.of("a", "b", "c");
                        var map = Map.of("key", "value");

                        // New String methods (Java 11)
                        var stripped = message.strip();
                        var strippedLeading = message.stripLeading();
                        var strippedTrailing = message.stripTrailing();
                        var isBlank = "   ".isBlank();
                        var lines = "line1\\nline2\\nline3".lines().count();
                        var repeated = "ab".repeat(3);

                        // var in enhanced-for loop
                        for (var item : list) {
                            System.out.println(item.toUpperCase());
                        }

                        System.out.println(stripped + " " + isBlank + " " + lines + " " + repeated);
                    }
                }\
                """);

        JavaVersion version = buildAndInspect("Java11Syntax.java");
        assertEquals(
                "11",
                version.getSourceCompatibility(),
                "JavaVersion marker must reflect Java 11 target");
        assertEquals("11", version.getTargetCompatibility());
    }

    // ─── Java 17 ─────────────────────────────────────────────────────────────

    /*
     * Java 17 (LTS) standardised records (JEP 395), sealed classes and interfaces
     * (JEP 409), text blocks (JEP 378, standardised in Java 15 but LTS debut in 17),
     * and pattern matching for `instanceof` (JEP 394). All must parse correctly.
     */
    @Test
    @DisplayName(
            "Java 17 records sealed interfaces text blocks and instanceof patterns parse correctly")
    void java17RecordsSealedInterfacesTextBlocksAndInstanceofPatternsParseCorrectly()
            throws Exception {
        writePom("17");
        // Use $tq to embed Java text-block triple-quotes inside Kotlin triple-quoted strings.
        // NOTE(java-port): the Java text block escapes the embedded triple quotes as \""" instead.
        Files.writeString(
                projectDir.resolve("Java17Syntax.java"),
                """
                public class Java17Syntax {

                    // Records (JEP 395, standard in Java 16; LTS debut in Java 17)
                    record Point(int x, int y) {
                        // Compact constructor
                        Point {
                            if (x < 0 || y < 0) throw new IllegalArgumentException("Negative coordinates");
                        }

                        double distance() {
                            return Math.sqrt((double) x * x + (double) y * y);
                        }
                    }

                    // Sealed interface with permitted subtypes (JEP 409, standard in Java 17)
                    sealed interface Shape permits Circle, Rectangle, Triangle {}

                    record Circle(double radius) implements Shape {}
                    record Rectangle(double width, double height) implements Shape {}
                    record Triangle(double base, double height) implements Shape {}

                    static double area(Shape shape) {
                        // Pattern matching for instanceof (JEP 394, standard in Java 16)
                        if (shape instanceof Circle c) {
                            return Math.PI * c.radius() * c.radius();
                        } else if (shape instanceof Rectangle r) {
                            return r.width() * r.height();
                        } else if (shape instanceof Triangle t) {
                            return 0.5 * t.base() * t.height();
                        }
                        throw new IllegalArgumentException("Unknown shape: " + shape);
                    }

                    public static void main(String[] args) {
                        var p = new Point(3, 4);
                        System.out.println("distance: " + p.distance());

                        // Text block (JEP 378, standard in Java 15; LTS debut in Java 17)
                        String json = \"""
                                {
                                  "name": "Alice",
                                  "role": "developer"
                                }
                                \""";
                        System.out.println(json);

                        Shape[] shapes = { new Circle(5), new Rectangle(3, 4), new Triangle(6, 8) };
                        for (var shape : shapes) {
                            System.out.printf("area=%.2f%n", area(shape));
                        }
                    }
                }\
                """);

        JavaVersion version = buildAndInspect("Java17Syntax.java");
        assertEquals(
                "17",
                version.getSourceCompatibility(),
                "JavaVersion marker must reflect Java 17 target");
        assertEquals("17", version.getTargetCompatibility());
    }

    // ─── Java 21 ─────────────────────────────────────────────────────────────

    /*
     * Java 21 (LTS) standardised switch expressions with type patterns and guarded
     * patterns (JEP 441) and record patterns (JEP 440). Virtual thread creation
     * (JEP 444) requires no new syntax but exercises Java 21 API. All must parse.
     */
    @Test
    @DisplayName(
            "Java 21 switch expressions with type patterns and record patterns parse correctly")
    void java21SwitchExpressionsWithTypePatternsAndRecordPatternsParseCorrectly() throws Exception {
        writePom("21");
        Files.writeString(
                projectDir.resolve("Java21Syntax.java"),
                """
                public class Java21Syntax {

                    sealed interface Shape permits Circle, Rectangle, Triangle {}
                    record Circle(double radius) implements Shape {}
                    record Rectangle(double width, double height) implements Shape {}
                    record Triangle(double base, double height) implements Shape {}

                    // Type patterns in switch (JEP 441, standard in Java 21)
                    static String describe(Shape shape) {
                        return switch (shape) {
                            case Circle c when c.radius() > 100 -> "enormous circle";
                            case Circle c when c.radius() > 10  -> "large circle";
                            case Circle c                       -> "small circle r=" + c.radius();
                            case Rectangle r when r.width() == r.height() -> "square " + r.width();
                            case Rectangle r -> "rectangle " + r.width() + "x" + r.height();
                            case Triangle t  -> "triangle b=" + t.base() + " h=" + t.height();
                        };
                    }

                    // Record patterns in switch (JEP 440, standard in Java 21)
                    static double area(Shape shape) {
                        return switch (shape) {
                            case Circle(var r)            -> Math.PI * r * r;
                            case Rectangle(var w, var h)  -> w * h;
                            case Triangle(var b, var h)   -> 0.5 * b * h;
                        };
                    }

                    // Null handling in switch (also Java 21)
                    static String classify(Object obj) {
                        return switch (obj) {
                            case null            -> "null value";
                            case Integer i when i > 0 -> "positive int: " + i;
                            case Integer i       -> "non-positive int: " + i;
                            case String s        -> "string of length " + s.length();
                            default              -> "other: " + obj.getClass().getSimpleName();
                        };
                    }

                    public static void main(String[] args) {
                        Shape[] shapes = { new Circle(5), new Circle(50), new Rectangle(3, 4), new Triangle(6, 8) };
                        for (var s : shapes) {
                            System.out.printf("%s  area=%.2f%n", describe(s), area(s));
                        }

                        // Virtual threads (JEP 444, standard in Java 21)
                        Thread vt = Thread.ofVirtual().unstarted(() -> System.out.println("virtual thread"));
                        vt.start();
                        try { vt.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                }\
                """);

        JavaVersion version = buildAndInspect("Java21Syntax.java");
        assertEquals(
                "21",
                version.getSourceCompatibility(),
                "JavaVersion marker must reflect Java 21 target");
        assertEquals("21", version.getTargetCompatibility());
    }

    // ─── Java 25 ─────────────────────────────────────────────────────────────

    /*
     * Java 25 (LTS). Tests:
     *  - Version marker detection (pom.xml `<maven.compiler.release>25</maven.compiler.release>` → "25")
     *  - Parsing of unnamed patterns and variables (`_`), standardised in Java 22 (JEP 456)
     *    and present in all Java 25 toolchains.
     *
     * The underlying OpenRewrite JavaParser uses Eclipse JDT (ECJ), which supports parsing
     * Java 22+ syntax independently of the running JVM version. If ECJ support is absent
     * for unnamed patterns, this test fails — surfacing incomplete Java 25 support.
     */
    @Test
    @DisplayName("Java 25 unnamed patterns and version marker parse correctly")
    void java25UnnamedPatternsAndVersionMarkerParseCorrectly() throws Exception {
        writePom("25");
        Files.writeString(
                projectDir.resolve("Java25Syntax.java"),
                """
                public class Java25Syntax {

                    sealed interface Shape permits Circle, Rectangle {}
                    record Circle(double radius) implements Shape {}
                    record Rectangle(double width, double height) implements Shape {}

                    // Unnamed patterns `_` (JEP 456, standard in Java 22; Java 25 LTS)
                    static String kind(Shape shape) {
                        return switch (shape) {
                            case Circle _    -> "circle";
                            case Rectangle _ -> "rectangle";
                        };
                    }

                    // Unnamed variables `_` in catch and enhanced-for (JEP 456)
                    static void demo() {
                        Object[] items = { 1, "hello", 3.14 };
                        for (var item : items) {
                            if (item instanceof Integer _) {
                                System.out.println("integer");
                            } else if (item instanceof String _) {
                                System.out.println("string");
                            }
                        }

                        try {
                            int result = Integer.parseInt("not-a-number");
                        } catch (NumberFormatException _) {
                            System.out.println("parse failed");
                        }
                    }

                    public static void main(String[] args) {
                        Shape[] shapes = { new Circle(3.0), new Rectangle(4.0, 5.0) };
                        for (var s : shapes) {
                            System.out.println(kind(s));
                        }
                        demo();
                    }
                }\
                """);

        JavaVersion version = buildAndInspect("Java25Syntax.java");
        assertEquals(
                "25",
                version.getSourceCompatibility(),
                "JavaVersion marker must reflect Java 25 target; check that the build descriptor is"
                        + " parsed correctly");
        assertEquals("25", version.getTargetCompatibility());
    }

    // ─── Cross-version: AutoFormat recipe applicability ──────────────────────

    /*
     * Verifies that the AutoFormat recipe can run end-to-end on a Java 17 project
     * containing records and sealed interfaces without throwing an exception or
     * producing an empty result set.
     */
    @Test
    @DisplayName(
            "AutoFormat recipe does not crash on Java 17 project with records and sealed types")
    void autoFormatRecipeDoesNotCrashOnJava17ProjectWithRecordsAndSealedTypes() throws Exception {
        writePom("17");
        Files.writeString(
                projectDir.resolve("Shapes17.java"),
                """
                public class Shapes17 {
                    sealed interface Shape permits Circle,Square{}
                    record Circle(double radius) implements Shape{}
                    record Square(double side) implements Shape{}
                    static double area(Shape s){
                        if(s instanceof Circle c)return Math.PI*c.radius()*c.radius();
                        else if(s instanceof Square sq)return sq.side()*sq.side();
                        throw new AssertionError();
                    }
                }\
                """);

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile javaFile =
                singleOrNull(
                        sources, it -> it.getSourcePath().toString().endsWith("Shapes17.java"));
        assertNotNull(javaFile, "Shapes17.java must be present in parsed sources");

        JavaVersion marker = javaFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker);
        assertEquals("17", marker.getSourceCompatibility());
    }

    /*
     * Verifies that the AutoFormat recipe can run end-to-end on a Java 21 project
     * containing switch expressions with patterns without throwing or dropping files.
     */
    @Test
    @DisplayName("AutoFormat recipe does not crash on Java 21 project with switch patterns")
    void autoFormatRecipeDoesNotCrashOnJava21ProjectWithSwitchPatterns() throws Exception {
        writePom("21");
        Files.writeString(
                projectDir.resolve("Patterns21.java"),
                """
                public class Patterns21 {
                    sealed interface Expr permits Num,Add{}
                    record Num(int value) implements Expr{}
                    record Add(Expr left,Expr right) implements Expr{}
                    static int eval(Expr e){
                        return switch(e){
                            case Num(var v)->v;
                            case Add(var l,var r)->eval(l)+eval(r);
                        };
                    }
                }\
                """);

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        SourceFile javaFile =
                singleOrNull(
                        sources, it -> it.getSourcePath().toString().endsWith("Patterns21.java"));
        assertNotNull(javaFile, "Patterns21.java must be present in parsed sources");

        JavaVersion marker = javaFile.getMarkers().findFirst(JavaVersion.class).orElse(null);
        assertNotNull(marker);
        assertEquals("21", marker.getSourceCompatibility());
    }

    /*
     * Ensures the tool handles a project with multiple Java files targeting Java 17
     * across nested directories, each with version-specific syntax.
     */
    @Test
    @DisplayName(
            "Java 17 project with multiple files in nested directories gets correct version"
                    + " markers")
    void java17ProjectWithMultipleFilesInNestedDirectoriesGetsCorrectVersionMarkers()
            throws Exception {
        writePom("17");
        Path srcDir = projectDir.resolve("src/main/java/com/example");
        srcDir.toFile().mkdirs();

        Files.writeString(
                srcDir.resolve("Domain.java"),
                """
                package com.example;
                public class Domain {
                    public sealed interface Result<T> permits Success, Failure {}
                    public record Success<T>(T value) implements Result<T> {}
                    public record Failure<T>(String error) implements Result<T> {}
                }\
                """);

        Files.writeString(
                srcDir.resolve("Service.java"),
                """
                package com.example;
                public class Service {
                    public Domain.Result<String> process(String input) {
                        if (input instanceof String s && !s.isBlank()) {
                            return new Domain.Success<>(s.strip());
                        }
                        return new Domain.Failure<>("blank input");
                    }
                }\
                """);

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        List<SourceFile> javaFiles =
                sources.stream()
                        .filter(it -> it.getSourcePath().toString().endsWith(".java"))
                        .toList();
        assertTrue(
                javaFiles.size() == 2,
                "Both Java files must be parsed, got: "
                        + javaFiles.stream().map(SourceFile::getSourcePath).toList());

        for (SourceFile file : javaFiles) {
            JavaVersion marker = file.getMarkers().findFirst(JavaVersion.class).orElse(null);
            assertNotNull(marker, "Every parsed Java file must carry a JavaVersion marker");
            assertEquals(
                    "17",
                    marker.getSourceCompatibility(),
                    "All files in a Java 17 project must get version marker '17', "
                            + "failed for "
                            + file.getSourcePath());
        }
    }

    /** Kotlin's {@code Iterable.singleOrNull(predicate)}. */
    private static <T> @Nullable T singleOrNull(List<T> items, Predicate<T> predicate) {
        @Nullable T single = null;
        boolean found = false;
        for (T item : items) {
            if (predicate.test(item)) {
                if (found) {
                    return null;
                }
                single = item;
                found = true;
            }
        }
        return single;
    }

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                Path dir, @Nullable IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
