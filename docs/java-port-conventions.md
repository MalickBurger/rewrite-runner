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
| `trim()` / `trimStart()` / `trimEnd()` / `isBlank()` | `strip()` / `stripLeading()` / `stripTrailing()` / `isBlank()`. Both use `Character.isWhitespace`; Kotlin additionally treats `Character.isSpaceChar` code points (U+00A0, U+2007, U+202F) as whitespace — see "Known differences". |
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
| `file.walkTopDown()` | `Files.walk` (same unsorted order) in try-with-resources. Exception: `LocalRepositoryStage` walks with `File.listFiles()` in pre-order, because `walkTopDown` follows a symlinked start directory and skips unreadable directories silently, and `Files.walk` does neither. |
| `file.deleteRecursively()` | A private best-effort recursive delete returning `boolean`, never throwing. (`PluginTempFiles.deleteRecursively(Path)` is *not* that: it is the Kotlin original's `void` helper and lets I/O errors propagate.) |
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
| Checked exceptions | Kotlin let them propagate silently. A private method whose caller catches the exception declares `throws` so the same exception reaches the same catch block. Everywhere else the exception is rethrown unchanged with `throw Unchecked.rethrow(e);` (`io.github.skhokhlov.rewriterunner.Unchecked`), so the caller observes the same exception type as before and no signature gains a `throws` clause. This covers `InterruptedException` from process waits, `IOException` at public entry points, and reflective failures in the SPI. Never wrap in `UncheckedIOException`/`IllegalStateException`. |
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
- Tests that Kotest generated in a loop (`for (mode in ...) test("... $mode")`) →
  `@ParameterizedTest` with a `name` pattern that reproduces the generated names
  (`quoteTextArguments = false` keeps string arguments unquoted), or one `@Test` per case where the
  cases come from a fixture list (`PluginScenarios`). The parameterized container itself reports
  under its method name.
- Tests that Kotest registered conditionally (`if (posixSupported) test(...)`) always exist in JUnit
  and start with an assumption, so they are reported as skipped instead of being absent.
- Kotlin standard-library calls whose failure mode matters (`single()`, `first()`, `getValue()`)
  → small private helpers in the test class that throw the same exception type.

## Java API shapes

Kotlin features without a Java equivalent (default arguments, top-level functions, `internal`,
function types) were mapped as listed here. Callers and tests rely on these exact shapes.

- `RunnerLogger` has a `default void error(String)` overload; the singleton is
  `NoOpRunnerLogger.INSTANCE`.
- `Unchecked.rethrow(Throwable)` returns a `RuntimeException` so `throw Unchecked.rethrow(e);`
  compiles as a terminating statement.
- Root enums/records: `ExecutionMode.parse`, `LogicalExecutor`, `ExecutorPhase`,
  `ExecutorOutcome`, `UsedExecutionStage`, `ParseFailure`, `ExecutorAttempt` (canonical 11-arg
  constructor only; pass `"."`/`null` for the Kotlin defaults), `ExecutionDiagnostics`
  (`new ExecutionDiagnostics(stageUsed, resolvedJarCount)`, `PLUGIN`, `EMPTY`, `withX` for every
  component), `RunResult` (4- and 5-arg constructors, `hasChanges()`, `changeCount()`,
  `withExecutionDiagnostics`), `WorkerCommandRequest`, `WorkerCommand` (`withEnvironment`),
  `WorkerCommandFactory`, `MavenCoordinates.tryParse`, `RepositoryIdentity.repositoryId`,
  `MavenTransferListener`, `AetherContext.build(Path, RunnerLogger)` or the full 8-argument
  `build(localRepoDir, extraRepositories, connectTimeout, requestTimeout, downloadThreads,
  excludeScopesFromGraph, includeMavenCentral, logger)`; accessors `getSystem()`, `getSession()`,
  `getRemoteRepos()`.
- `config`: `ToolConfigDefaults` constants keep their Kotlin names; `DurationParser.parse(value[,
  fieldName])`, `requirePositive`, `toMillisInt`; `ToolConfig` has `new ToolConfig()`,
  `new ToolConfig(logger)`, a `withX` per component, `load`, `resolvedCacheDir`,
  `resolvedArtifactRepositories`, `resolvedPlainTextMasks([override])`. `RepositoryConfig(url)`,
  `(url, username, password)`; `ParseConfig(excludePaths, plainTextMasks)`;
  `ExecutionConfig`/`PluginExecutionConfig`/`LstWorkerExecutionConfig` with no-arg constructors and
  `withX`.
- `apply`: `ChangeKind.from(Result)`, `AppliedChange`, `ApplyFailure`, `WriteOutcome` (`EMPTY`,
  `failed()`), `ChangeWriter` interface with the static `ChangeWriter.changePath(Result)` (was the
  `Result.changePath()` extension), `DiskChangeWriter`.
- `lst.utils`: `ClasspathResolutionResult(classpath[, gradleProjectData, stageUsed])` with
  `withClasspath`; `GradleProjectData`, `GradleConfigData`, `BuildToolKind`, `BuildUnit`,
  `BuildUnitDiscoveryResult`; `ProcessRunner` is the functional seam **and** hosts the former
  top-level functions as statics: `ProcessRunner.runProcess(workDir, command, captureStdout,
  captureOutput, timeout, timeoutName, env, logger)` (always the full 8 arguments),
  `findBuildFile`, `findSettingsFile`, `hasBuildGradle`, `detectBuildTool`,
  `discoverBuildUnits(dir[, maxUnits], logger)`, `discoverBuildUnitResult`,
  `resolveMavenCommand(projectDir[, rootDir])`, `resolveGradleCommand(projectDir[, rootDir])`.
- `lst`: `ClasspathStage.resolve(Path, List<ParseFailure>)`, `SpecializedOwnership.EXTENSIONS` /
  `STAGE0_EXCLUDE_GLOBS`, `ParserProvider`, `ParserContext` (public 5-arg constructor taking a
  `Supplier<List<Path>>`; `getProjectDir()`, `getClasspath()`, `getTypeCache()`, `getLogger()`,
  `getGradleDslClasspath()`), `ParserFileSelection` (leading-argument overloads 0–5, `withX`),
  `ParserRegistration` (3/4/5-arg constructors, `snapshot()`, `withX`), `RunnerConfiguration`
  (`getParsers()`, `registerParser` overloads).
- `plugin`: `PluginProcessAttempt` (6/7-arg), `PluginRunResult` sealed interface with
  `Success`, `NoChanges.INSTANCE`, `Failed`, `Skipped`, `Partial` — match with
  `switch (result) { case PluginRunResult.Success s -> ...; case PluginRunResult.NoChanges n -> ... }`.
- `execution`: `JvmConfigurationSource`, `EffectiveJvmArguments` (3/4-arg), `WorkerScope`,
  `ResolvedExecutionRequest` (18/19/20-arg), `LstExecutionOutcome`, `PostPluginExecutor`,
  `PostPluginExecutionOutcome`, `InProcessLstExecutor(logger)`,
  `ForkedPostPluginExecutor(logger, jvm, timeout[, commandFactory])`,
  `ForkedLstExecutor(logger[, commandFactory])`, `ForkedWorkerException.getAttempt()`,
  `JvmArgumentPolicy.forWorker` (2/3/4-arg) and `forPlugin` (4/6-arg),
  `AutomaticHeapSizer.formatBytes(long)`. `WorkerProtocol.kt` became one file per wire record plus
  `WorkerJson`, `WorkerMain` (same fully qualified name) and the `WorkerProtocol` facade
  (`WORKER_PROTOCOL_VERSION`, `WORKER_EVENT_PREFIX`, `resolveWorkerClasspath`, `phaseFor`,
  `elapsedMillis`).
- `lst.utils` helpers: `VersionDetector.VersionPair(source, target)` replaces `Pair`;
  `ProjectClassDirs.projectClassDirs(Path)` is static; `MarkerFactory` has
  `(logger, staticParser, versionDetector, Duration)`,
  `(logger, staticParser, versionDetector, ProcessRunner)` and the full 5-argument constructor;
  `FileCollector()` / `(defaultExtensions, excludedDirNames)` and `collectFiles` with 3 or 4 arguments.
- `lst` stages and builder: `ProjectBuildStage` (1/2/3-arg) and `DependencyResolutionStage`
  (2/3-arg) expose `protected final RunnerLogger logger`; `LocalRepositoryStage(Path,
  RunnerLogger[, Path userHome])`. `LstBuilder` has the leading-argument overloads (3–8 arguments,
  `aetherContext` fourth) plus `(logger, cacheDir, toolConfig, ProjectBuildStage[,
  DependencyResolutionStage[, BuildFileParseStage[, Function<Path, LocalRepositoryStage>]]])` for
  the Kotlin named-argument calls; `build(Path[, excludePaths[, plainTextMasks[, restrictTo[,
  …]]]])` and `build(Path, Set<String> restrictToExtensions)`. `ParserRegistry` exposes
  `getRegistrations()`, `getCustomized()`, `isCustomized(reg)`, the static
  `literalExclusion(Path)` and `collect` overloads; `BuiltinParserProviders.registrations()`.
- `plugin`: `DirectPluginExecutor.CommandExecutor` is the functional interface for the former
  `(Path, List<String>, StringBuilder?) -> Int?` parameter; `DirectPluginInvocation` components
  are `Supplier`/`Function` types; `PluginRecipeRunner` has `(gradleStrategy, mavenStrategy)`,
  `(logger, timeout, gradleVersion, mavenVersion, pluginJvmArgs, Consumer<PluginProcessAttempt>)`
  and the canonical 8-argument constructor, with `run` taking 8, 9 or 10 arguments; the strategies
  have 3/4/5-argument constructors; `PluginTempFiles` and `PluginExclusionEncoding` host the former
  top-level functions; `MavenRepositoryIntegration.getArguments()` / `getReady()`.
- `recipe` / `output`: `RecipeLoader.load(jars, name, (Path) null)` — a bare `null` is ambiguous
  between the `Path` and `String` overloads; `ResultFormatter()`, `(OutputMode)`, `(OutputMode, PrintStream)`,
  `(OutputMode, PrintWriter)`; `format(List)`, `format(List, Path)`, `format(RunResult)`.
- `RewriteRunner.Builder` keeps the Kotlin method names; its former `internal var` properties are
  package-private fields read by `RunCoordinator` and same-package tests. `RunCoordinator` is
  public with the internal-API marker. `RunCommand` exposes `getX()` accessors for its picocli
  fields and the static `RunCommand.exitCodeFor(RunResult)`.

## Known differences

Observable differences that the port cannot avoid; each is reviewed explicitly.

- Entry point class `io.github.skhokhlov.rewriterunner.MainKt` → `...Main` (manifest updated).
- Java data-type API: record accessors `x()` instead of `getX()`; no `copy()`/`componentN()`.
- `./gradlew test --tests` matches JUnit method names, not Kotest display names.
- Named-argument construction has no Java form: records expose the full canonical constructor, the
  `@JvmOverloads`-style leading-argument overloads where Kotlin had them, and `withX` methods.
- Whitespace: Kotlin's `trim*()`/`isBlank()` also strip or ignore the three non-breaking spaces
  (U+00A0, U+2007, U+202F); Java's `strip*()`/`isBlank()` do not. No input in this project is
  expected to contain them.
- YAML binding: an explicit `key: null` for a non-nullable Kotlin property used to fail the load;
  the Java records apply the default instead (absent keys behave exactly as before).
- Jackson failure details: a malformed config file, worker request or worker response still fails
  at the same point with the same message prefix, but the Jackson-generated detail after the prefix
  differs (record binding instead of `jackson-module-kotlin`).
- Collections returned by a few helpers are unmodifiable (`Stream.toList()`) where Kotlin returned
  a read-only view of an `ArrayList`. Kotlin callers could not mutate them either.
- `RunCommand`: reading a picocli-injected field before picocli has set it throws
  `IllegalStateException` instead of `UninitializedPropertyAccessException`. Picocli always sets the
  fields before `call()`.
- Failure messages that print a value type show the record form (`RunResult[...]`) instead of the
  data-class form (`RunResult(...)`).

## Verification

The port was checked against the Kotlin original before the Kotlin sources were removed:

- Every lane passes on JDK 21: `check`, `testWorker`, `testIntegration`, `testRealPlugin` and
  `testContainer` (`./gradlew productionCheck`).
- The JUnit suite runs 907 ported tests, the number the Kotest specs define once their
  loop-generated tests are counted individually. All 872 literal Kotest test names appear verbatim
  as `@DisplayName` values.
- `javap` disassembly before and after formatting is identical, so `javaFormat` changed no
  behaviour.
- Regexes, generated init scripts, log and error strings were compared with the Kotlin sources, and
  the worker wire JSON was compared with output from the Kotlin implementation.
