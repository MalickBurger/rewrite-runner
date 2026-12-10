package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.lst.utils.FileCollector;

import org.openrewrite.Parser;
import org.openrewrite.docker.DockerParser;
import org.openrewrite.gradle.GradleParser;
import org.openrewrite.groovy.GroovyParser;
import org.openrewrite.hcl.HclParser;
import org.openrewrite.java.JavaParser;
import org.openrewrite.json.JsonParser;
import org.openrewrite.kotlin.KotlinParser;
import org.openrewrite.maven.MavenParser;
import org.openrewrite.properties.PropertiesParser;
import org.openrewrite.protobuf.ProtoParser;
import org.openrewrite.text.PlainTextParser;
import org.openrewrite.toml.TomlParser;
import org.openrewrite.xml.XmlParser;
import org.openrewrite.yaml.YamlParser;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Built-ins use the same provider contract as application-supplied parsers.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class BuiltinParserProviders {
    private BuiltinParserProviders() {}

    public static final class Java implements ParserProvider {
        @Override
        public boolean requiresClasspath() {
            return true;
        }

        // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
        // deprecation warning.
        @SuppressWarnings("deprecation")
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return JavaParser.fromJavaVersion()
                    .classpath(context.getClasspath())
                    .typeCache(context.getTypeCache())
                    .build();
        }
    }

    public static final class Kotlin implements ParserProvider {
        @Override
        public boolean requiresClasspath() {
            return true;
        }

        // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
        // deprecation warning.
        @SuppressWarnings("deprecation")
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return KotlinParser.builder()
                    .classpath(context.getClasspath())
                    .typeCache(context.getTypeCache())
                    .build();
        }
    }

    public static final class KotlinScript implements ParserProvider {
        @Override
        public boolean requiresClasspath() {
            return true;
        }

        // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
        // deprecation warning.
        @SuppressWarnings("deprecation")
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return KotlinParser.builder()
                    .classpath(context.getClasspath())
                    .typeCache(context.getTypeCache())
                    .build();
        }
    }

    public static final class Groovy implements ParserProvider {
        @Override
        public boolean requiresClasspath() {
            return true;
        }

        // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
        // deprecation warning.
        @SuppressWarnings("deprecation")
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return GroovyParser.builder()
                    .classpath(context.getClasspath())
                    .typeCache(context.getTypeCache())
                    .build();
        }
    }

    public static final class GradleKotlin implements ParserProvider {
        @Override
        public boolean requiresClasspath() {
            return true;
        }

        // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
        // deprecation warning.
        @SuppressWarnings("deprecation")
        @Override
        public GradleParser create(ParserContext context, Map<String, String> options) {
            return GradleParser.builder()
                    .kotlinParser(
                            KotlinParser.builder()
                                    .classpath(
                                            plus(
                                                    context.getClasspath(),
                                                    context.getGradleDslClasspath()))
                                    .typeCache(context.getTypeCache()))
                    .buildscriptClasspath(context.getGradleDslClasspath())
                    .build();
        }
    }

    public static final class GradleGroovy implements ParserProvider {
        @Override
        public boolean requiresClasspath() {
            return true;
        }

        // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
        // deprecation warning.
        @SuppressWarnings("deprecation")
        @Override
        public GradleParser create(ParserContext context, Map<String, String> options) {
            return GradleParser.builder()
                    .groovyParser(
                            GroovyParser.builder()
                                    .classpath(
                                            plus(
                                                    context.getClasspath(),
                                                    context.getGradleDslClasspath()))
                                    .typeCache(context.getTypeCache()))
                    .buildscriptClasspath(context.getGradleDslClasspath())
                    .build();
        }
    }

    public static final class Maven implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return MavenParser.builder().build();
        }
    }

    public static final class Xml implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return new XmlParser();
        }
    }

    public static final class Yaml implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return new YamlParser();
        }
    }

    public static final class Json implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return new JsonParser();
        }
    }

    public static final class Properties implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return new PropertiesParser();
        }
    }

    public static final class Toml implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return TomlParser.builder().build();
        }
    }

    public static final class Hcl implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return HclParser.builder().build();
        }
    }

    public static final class Protobuf implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return ProtoParser.builder().build();
        }
    }

    public static final class Docker implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return DockerParser.builder().build();
        }
    }

    public static final class PlainText implements ParserProvider {
        @Override
        public Parser create(ParserContext context, Map<String, String> options) {
            return PlainTextParser.builder().build();
        }
    }

    public static List<ParserRegistration> registrations() {
        return List.of(
                registration("java", Java.class, ".java"),
                registration("kotlin", Kotlin.class, ".kt"),
                registration("kotlin-script", KotlinScript.class, ".kts"),
                new ParserRegistration(
                        "gradle-kotlin",
                        GradleKotlin.class.getName(),
                        new ParserFileSelection(Set.of(), Set.of(), List.of("**/*.gradle.kts")),
                        Map.of(),
                        orderedSet("kotlin-script")),
                registration("groovy", Groovy.class, ".groovy"),
                registration("gradle", GradleGroovy.class, ".gradle"),
                registration("yaml", Yaml.class, ".yaml", ".yml"),
                registration("json", Json.class, ".json"),
                new ParserRegistration(
                        "maven",
                        Maven.class.getName(),
                        new ParserFileSelection(Set.of(), orderedSet("pom.xml")),
                        Map.of(),
                        orderedSet("xml")),
                registration("xml", Xml.class, ".xml"),
                registration("properties", Properties.class, ".properties"),
                registration("toml", Toml.class, ".toml"),
                registration("hcl", Hcl.class, ".hcl", ".tf", ".tfvars"),
                registration("protobuf", Protobuf.class, ".proto"),
                new ParserRegistration(
                        "docker",
                        Docker.class.getName(),
                        new ParserFileSelection(
                                orderedSet(".dockerfile", ".containerfile"),
                                Set.of(),
                                List.of(),
                                orderedSet("Dockerfile", "Containerfile"),
                                FileCollector.DEFAULT_EXTENSIONS)),
                registration("plain-text", PlainText.class));
    }

    // NOTE(java-port): the local `fun registration(...)` inside `registrations()` in Kotlin.
    private static ParserRegistration registration(
            String id, Class<? extends ParserProvider> provider, String... extensions) {
        return new ParserRegistration(
                id, provider.getName(), new ParserFileSelection(orderedSet(extensions)));
    }

    // NOTE(java-port): Kotlin `setOf(...)` / `toSet()` keep insertion order.
    private static Set<String> orderedSet(String... values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(values)));
    }

    // NOTE(java-port): Kotlin `List<Path> + List<Path>`.
    private static List<Path> plus(List<Path> first, List<Path> second) {
        List<Path> combined = new ArrayList<>(first.size() + second.size());
        combined.addAll(first);
        combined.addAll(second);
        return combined;
    }
}
