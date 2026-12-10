# Kotlin → Java Port Conventions

Rules applied while porting rewrite-runner from Kotlin to Java 21 (see
[ADR 0013](adr/0013-kotlin-to-java-port.md)). The goal is a faithful translation: same class
names, packages and method names; same log, error and output text; same exception types where the
Kotlin code chose them; same JSON/YAML field names; same bytes on disk. Every comment and doc
comment is carried over (KDoc becomes Javadoc). Where Java cannot express something identically,
behavior stays identical and a `// NOTE(java-port): ...` comment explains the construction.

During the migration the Kotlin sources stay in `src/{main,test}/kotlin` and the Java sources
grow in `src/{main,test}/java` with the same package layout; the Kotlin tree is removed in the
final step once every lane is green.

## Toolchain

- Java 21: records, sealed interfaces, pattern-matching `switch`, text blocks.
- Nullability: `org.jspecify.annotations.Nullable` wherever Kotlin had `T?`; every package has a
  `package-info.java` with `@NullMarked`, so unannotated means non-null, exactly as in Kotlin.
- Tests: JUnit Jupiter 6 (`org.junit.jupiter.api.*`); no Kotest, no `kotlin.test`.
- Formatting: google-java-format, AOSP style (`./gradlew javaFormat`).
- Jackson 3 (`tools.jackson.*`; annotations stay in `com.fasterxml.jackson.annotation`). Records
  bind natively, so `jackson-module-kotlin` is gone.

## Type mapping

| Kotlin | Java |
|---|---|
| `data class Foo(val a: A, val b: B? = null)` | `public record Foo(A a, @Nullable B b)` — same component names and order; accessors `a()`, `b()`. |
| `copy(x = ...)` | `withX(X x)` on the record for every component that any `.copy(` call (main or test) changes. A no-argument `copy()` becomes an explicit new record. |
| Default parameter values | Overloaded constructors / static factories for every arity used at a call site; the canonical constructor is always the full one. |
| `data object X`, `object X : Iface` | `public final class X implements Iface { public static final X INSTANCE = new X(); private X() {} }`, `toString()` returns `"X"`. |
| `object X { fun f(); val y }` (namespace) | `public final class X { private X() {} public static ... f(); public static final ... Y; }`; `val` constants become `UPPER_SNAKE_CASE`, `const val` keep their names. |
| `companion object` | `static` members on the enclosing class. |
| `enum class` | `enum`. |
| `sealed class S` with `data class`/`data object` subtypes | `public sealed interface S permits ...` with nested records and a nested singleton class; `when (s) { is A -> }` becomes `switch (s) { case S.A a -> ... }`. |
| `class Foo(private val x: X) { val y: Y }` (final by default) | `public final class Foo { private final X x; public Y getY() }`; boolean `isReady` → `isReady()`. `open class`/`open fun` → non-final class/method; everything else `final`. |
| `interface` with default-argument methods | `default` overloads. |
| `fun interface` / `typealias F = (A) -> B` | `@FunctionalInterface interface`. |
| Function-typed parameters | `java.util.function.Function` / `Supplier` / `BiFunction` / `Consumer` / `Runnable`; a nested `@FunctionalInterface` for three or more parameters or checked exceptions. |
| Top-level functions and values in `Foo.kt` | `public static` members of `public final class Foo` (file-facade class) in the same package. |
| Extension function `fun T.f(x)` | `static ... f(T receiver, x)` on the facade class. |
| `internal` | `public` plus the Javadoc line `<p>Internal API: not part of the supported library surface.` Exception: `RewriteRunner.Builder`'s `internal var` fields are package-private (read only by `RunCoordinator`). |
| `lateinit var x: T` | `@Nullable` field plus an accessor throwing `IllegalStateException("x has not been initialized")`. |
| `val x by lazy { }` | Memoized private method with a `@Nullable` cache field (double-checked locking only if the Kotlin code was shared across threads). |
| `@JvmOverloads` / `@JvmStatic` / `vararg` | Explicit overloads / `static` / `T...`. |
| `Int?`, `Long?`, `Boolean?` | `@Nullable Integer`, `Long`, `Boolean`. |
| `List`/`MutableList`/`Set`/`Map` | `List` (read-only by convention) / `List` (`ArrayList`) / `Set` / `Map`. |
| `Pair`, `Triple` | A small private `record` in the using class. |
| `Sequence` | `Stream` — `Files.walk`/`Files.list` streams are closed with try-with-resources, as Kotlin's `.use {}` did. |
| `Regex(...)` | `Pattern` compiled once (`private static final`). `find` → `matcher.find()`, `matchEntire`/`matches` → `matcher.matches()`, `replace(regex, r)` → `replaceAll(r)` (same `$1` syntax), `Regex.escape` → `Pattern.quote`. Kotlin `groupValues[i]` is `""` for a non-participating group; Java `group(i)` is `null`. |

## Standard-library semantics that differ

| Kotlin | Java that preserves the behavior |
|---|---|
| `s.split(d)` | `s.split(Pattern.quote(d), -1)` — the `-1` keeps trailing empty strings. |
| `s.lines()`, `lineSequence()` | `s.split("\r\n|\n|\r", -1)` — keeps the trailing empty element after a final newline (`String.lines()` drops it). |
| `trim()` / `trimStart()` / `trimEnd()` | `strip()` / `stripLeading()` / `stripTrailing()` (Unicode whitespace, as Kotlin). `isBlank()` is identical. |
| `substringAfter(d)`, `substringBefore(d)`, `...Last` | Manual `indexOf`; when the delimiter is absent Kotlin returns the whole string. |
| `removePrefix(p)` / `removeSuffix(p)` | `startsWith(p) ? substring(p.length()) : s`. |
| `toInt()` / `toIntOrNull()` | `Integer.parseInt` / try-catch returning `null`. |
| `lowercase()` / `uppercase()` | `toLowerCase(Locale.ROOT)` / `toUpperCase(Locale.ROOT)`. |
| `"$a ${b.c}"` | Concatenation, never `String.format` (a `%` in data would break it). `null` prints as `null` in both. |
| `"""raw""".trimIndent()` | Text block, with care: text blocks interpret `\` escapes (raw strings do not); `trimIndent()` yields no trailing newline, while a closing `"""` on its own line adds one — end the last content line with `"""` or `\`. When in doubt, `String.join("\n", ...)`. |
| `toByteArray()`, `Charsets.UTF_8` | `getBytes(StandardCharsets.UTF_8)`, `StandardCharsets.UTF_8`. |
| `path.readText()` | `new String(Files.readAllBytes(path), UTF_8)` — not `Files.readString`, which throws on malformed UTF-8 where Kotlin substitutes. |
| `path.writeText(s)` | `Files.writeString(path, s)` (identical create-and-truncate semantics). |
| `path.exists()` etc. (`kotlin.io.path`) | `Files.exists`, `Files.isDirectory`, `Files.isRegularFile`, `Files.createDirectories`, `Files.list` (closed). `Path.extension` is `""` without a dot; `nameWithoutExtension` is then the whole name. |
| `file.walkTopDown()` | `Files.walk` (same unsorted order) in try-with-resources. |
| `file.deleteRecursively()` | Best-effort recursive delete returning `boolean`, never throwing (`PluginTempFiles.deleteRecursively` where its semantics match). |
| `listOf(a, b)` / `emptyList()` | `List.of(...)` only when elements cannot be `null`; otherwise `Collections.unmodifiableList(Arrays.asList(...))`. |
| `setOf`, `toSet()`, `distinct()` | `LinkedHashSet` / `stream().distinct()` — Kotlin sets keep insertion order; `Set.of` randomizes iteration. `Set.of` only for constant membership tables that are never iterated or printed. |
| `mapOf`, `toMap()`, `associate`, `groupBy`, `mutableMapOf()` | `LinkedHashMap`. Never `Map.of` or `HashMap` for anything iterated, serialized or printed. |
| `map.getValue(k)` / `getOrPut` | `get` + `NoSuchElementException("Key k is missing in the map.")` / `computeIfAbsent`. |
| `sortedBy`, `sorted()` | `stream().sorted(...)` or `List.sort` (both stable). |
| `first()`, `single()`, `firstOrNull()` | `get(0)` with `NoSuchElementException`, explicit size check, `isEmpty() ? null : get(0)`. |
| `==` / `===` | `Objects.equals` / `==`. |
| `require` / `check` / `error` / `requireNotNull` / `checkNotNull` / `!!` | `IllegalArgumentException` / `IllegalStateException` / `IllegalStateException` / IAE / ISE / `Objects.requireNonNull`, same messages. |
| `runCatching { }` | try/catch `Exception` (or `Throwable` where the Kotlin code could observe an `Error`, e.g. `LinkageError`). |
| `catch (e: Exception)` | `catch (Exception e)` — never widened to `Throwable`. |
| Checked exceptions | Kotlin let them propagate silently. Internal and private methods declare `throws` so the same exception reaches the same catch block. Public API methods do not gain checked exceptions: an `IOException` that could escape there is wrapped in `UncheckedIOException` at that boundary (see "Known differences"). |
| `synchronized(lock) { }` | `synchronized (lock) { }`. |
| `x ?: d`, `x?.y`, `let`, `also`, `apply`, `takeIf` | Explicit null checks and locals; evaluation order and side effects unchanged. |
| `when` | `switch` (expression form when exhaustive) or an if/else chain in the same order. |
| `e.message` / `stackTraceToString()` | `getMessage()` (`@Nullable`) / `StringWriter` + `printStackTrace`. |

## Records and Jackson

- Serialized records keep the Kotlin property names (component names). Nulls serialize as `null`;
  field order follows component order, as the Kotlin constructor order did.
- Records bound from user YAML (the `ToolConfig` family) apply Kotlin default values in their
  compact canonical constructor when Jackson passes `null` for an absent property. The
  `@JsonIgnoreProperties(ignoreUnknown = true)` annotations stay.
- Worker-protocol records are written and read by the same Java code; nothing extra is needed.

## `toString` fidelity

Kotlin data classes print as `Name(a=1, b=x)`; Java records print as `Name[a=1, b=x]`. Any record
whose instances are string-interpolated, logged, placed in an exception message or asserted via
`toString()` overrides `toString()` to emit the Kotlin format. Other records keep the default.

## Javadoc

`[Foo]` → `{@link Foo}`, `[text][Foo]` → `{@link Foo text}`, `` `code` `` → `{@code code}`,
`**bold**` → `<b>bold</b>`, `@property x` → `@param x` on the record. Paragraphs, lists, tables and
every sentence are kept; line comments are copied verbatim. Doclint is disabled (`-Xdoclint:none`).

## Tests: Kotest `FunSpec` → JUnit Jupiter

- One spec class → one JUnit class with the same name and package. Non-spec Kotlin test files
  (fixtures, helpers) → Java classes of the same name; top-level helper functions become
  `public static` methods on the facade class (`BaseIntegrationTest.runCli(...)`,
  `BaseIntegrationTest.writeFakeGradlew(Path, ...)`).
- `test("free text") { }` → `@Test @DisplayName("free text") void camelCaseName()`; the display
  name is byte-identical to the Kotest name.
- `.config(enabled = !isWindows)` → `@DisabledOnOs(OS.WINDOWS)`; other `enabled = <expr>` →
  `Assumptions.assumeTrue(<expr>)` first, or `@EnabledIf`.
- `beforeEach`/`afterEach` → `@BeforeEach`/`@AfterEach`; spec-level `var`/`val` → instance fields.
  JUnit instantiates per test; Kotest's single-instance default makes no observable difference to
  these tests (any deliberately shared state would use `@TestInstance(PER_CLASS)` and be noted).
- `context("name") { }` → `@Nested @DisplayName("name") class`.
- `@Tags("x")` → `@Tag("x")` with the same lane names: `integration`, `worker`, `real-plugin`,
  `container`.
- `kotlin.test` → `org.junit.jupiter.api.Assertions`: `assertEquals(expected, actual[, msg])`,
  `assertTrue(actual[, msg])`, `assertFalse`, `assertNull`, `assertNotNull` (void — assign first
  when the value is used), `assertIs<T>` → `assertInstanceOf(T.class, x)`, `assertFailsWith<T>` →
  `assertThrows(T.class, () -> ...)`, `assertSame`, `assertNotEquals`. Messages are kept.
- Temporary directories keep `Files.createTempDirectory` + recursive delete in `try/finally`, as
  the Kotlin tests did; `@TempDir` is not introduced because it changes cleanup timing.
- `private class X : RunnerLogger by NoOpRunnerLogger` → a private static nested class
  overriding the same methods and delegating the rest to `NoOpRunnerLogger.INSTANCE`.

## Known differences

Observable differences that the port cannot avoid; each is reviewed explicitly.

- Entry point class `io.github.skhokhlov.rewriterunner.MainKt` → `...Main` (manifest updated).
- Java data-type API: record accessors `x()` instead of `getX()`; no `copy()`/`componentN()`.
- `./gradlew test --tests` matches JUnit method names, not Kotest display names.
- `UncheckedIOException` at public API boundaries where an `IOException` previously escaped
  undeclared (list completed during the port).
