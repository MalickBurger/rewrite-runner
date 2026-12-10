package io.github.skhokhlov.rewriterunner;

/**
 * A non-fatal parse failure recorded during LST building. Surfaced via {@link
 * ExecutionDiagnostics#parseFailures()} so callers can see which files the parsers could not handle
 * without having to scrape the logs.
 *
 * <p>The same file path may appear in more than one {@link ParseFailure} when several parsers have
 * tried and failed on it — for example a {@code pom.xml} that trips {@code MavenParser} and also
 * {@code XmlParser} produces one entry per parser.
 *
 * @param path Project-relative source path, or — for non-file failures recorded by the
 *     classpath-resolution stages — the malformed Maven coordinate string itself.
 * @param reason Short, human-readable cause — typically the exception message from the parser, the
 *     {@code ParseExceptionResult} marker attached to a {@link org.openrewrite.tree.ParseError},
 *     the literal text {@code "silently dropped by <parser>"} when a parser returned fewer files
 *     than it was given, or {@code "illegal Maven coordinate"} for coordinate-string failures from
 *     the classpath-resolution stages.
 * @param parser The producer that gave up on this entry. Either a canonical parser name (e.g.
 *     {@code "JavaParser"}, {@code "MavenParser"}, {@code "XmlParser"}) or — for malformed Maven
 *     coordinate strings encountered while assembling the LST classpath — the stage name ({@code
 *     "DependencyResolutionStage"}, {@code "BuildFileParseStage"}).
 */
public record ParseFailure(String path, String reason, String parser) {}
