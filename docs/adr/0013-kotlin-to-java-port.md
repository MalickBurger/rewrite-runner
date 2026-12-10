# ADR 0013: Port the implementation from Kotlin to Java

## Status

Proposed

## Context

rewrite-runner is written in Kotlin: about 10,000 lines of production code in `core` and `cli`,
27,000 lines of Kotest specs, and a small Kotlin `buildSrc`. The toolchain that goes with the
language is Kotlin-specific as well — Kotest for test execution and lane tagging, ktlint for style,
Dokka for API documentation, and `jackson-module-kotlin` for configuration binding.

The maintainers have agreed to move the implementation language to Java. The constraint on the
move is strict: **no functionality or logic changes**. The port is a translation, not a rewrite.
Every behavior a user, a library consumer, or a test can observe today must be observable in the
same way afterwards — the same CLI flags and output, the same generated Gradle init scripts and
Maven command lines, the same JSON report shape, the same worker protocol, the same log and error
text, the same exceptions where the Kotlin code chose them, and the same tests asserting all of it.

This ADR records how the port is done so that it can be reviewed before code lands, and so that the
follow-up changes can be stacked on it and reviewed one layer at a time.

## Decision

**Port every Kotlin source to Java 21 following a fixed, mechanical mapping**, documented in
[`docs/java-port-conventions.md`](../java-port-conventions.md). The conventions pin down the
language-level mapping (data classes to records, `object` to static holders, sealed classes to
sealed interfaces, nullable types to JSpecify `@Nullable`, top-level functions to file-facade
classes) and, more importantly, the places where the Kotlin standard library and the JDK disagree
(`split` dropping trailing empties, `trim` versus `strip`, `lines()`, insertion-ordered
collections, text blocks versus `trimIndent()`, lenient UTF-8 decoding). The mapping is applied
uniformly so that reviewers can check each file against the rule rather than against the
translator's taste.

Toolchain replacements, each chosen to be the closest Java-native equivalent of what exists today:

| Today | After the port | Why this one |
|---|---|---|
| Kotlin 2.x, `kotlin("jvm")`, `jvmToolchain(21)` | Java 21 toolchain, `java-library` | Same bytecode level the Kotlin build already targets, so the library's JDK requirement does not change. |
| Kotest `FunSpec` + `kotlin.test` assertions | JUnit Jupiter 6 (already in the version catalog) with `Assertions` | Only mainstream Java test framework with equivalent lifecycle hooks, display names, and tag filtering. |
| Kotest `@Tags` + `kotest.tags` system property | JUnit `@Tag` + Gradle `includeTags`/`excludeTags` per lane task | Lane names and Gradle task names are unchanged (`test`, `testWorker`, `testIntegration`, `testRealPlugin`, `testContainer`). |
| Kotest `ProjectConfig` lane validation (`io.kotest.provided`) | `TestLaneClassification` in `test-support`, run by a Gradle `validateTestLanes` JavaExec before every `Test` task | JUnit listeners cannot fail a build from discovery; a pre-step keeps the "validate every compiled class before filtering" guarantee. Gradle's `failOnNoDiscoveredTests` replaces Kotest's empty-suite failure. |
| ktlint (Google Android style, 4-space indent) | google-java-format in AOSP mode (`javaFormatCheck` / `javaFormat`), same JavaExec pattern | Zero-configuration formatter, same role, same 4-space indentation, no extra Gradle plugin. |
| Dokka HTML + Dokka javadoc JAR | Standard `javadoc` task; root `aggregateJavadoc` for GitHub Pages | The conventional Java library documentation artifact. |
| `jackson-module-kotlin` | Jackson 3 record support | Records serialize with component names; Kotlin default values become compact-constructor defaults. |
| Kotlin `internal` | `public` with an "Internal API" Javadoc marker | Java has no module-internal visibility; Kotlin's `internal` was already public in bytecode. |
| Gradle Kotlin DSL build scripts and precompiled convention plugins | Unchanged (Kotlin DSL is Gradle's default DSL for Java projects) | Only the one real Kotlin class in `buildSrc` (`VerifyCyclonedxBom`) becomes Java. |
| Generated `BuildPluginVersions.kt` | Generated `BuildPluginVersions.java` | Same `generatePluginVersions` task, same catalog source of truth. |
| Entry point `io.github.skhokhlov.rewriterunner.MainKt` | `io.github.skhokhlov.rewriterunner.Main` | Kotlin file-facade naming has no Java equivalent; the manifest `Main-Class` is updated, so `java -jar` and jbang are unaffected. |

**Out of scope.** No refactoring, no API redesign, no dependency upgrades, no new features, and no
"while we are here" cleanups. Anything that would change behavior is a separate ADR and PR after
the port lands.

## Migration plan

The work is a stack of commits (and, if preferred, stacked PRs) on top of this ADR, each
reviewable on its own. Only the complete stack is green: removing the Kotlin plugin leaves the
Kotlin sources uncompiled until their Java counterparts exist.

1. This ADR and the conventions document.
2. Build scaffolding: `java-convention` replaces `kotlin-convention`; JUnit lane tasks; the lane
   validator and its test in `test-support`; google-java-format; javadoc; version catalog
   cleanup; `VerifyCyclonedxBom` in Java.
3. `core` production code.
4. `cli` production code.
5. `core` tests.
6. `cli` tests.
7. Documentation (`README`, `CONTRIBUTING`, `CLAUDE.md`, `docs/`), CI workflows, removal of the
   Kotlin sources and of any remaining Kotlin tooling references.

Shared, cross-cutting types (the root package records and enums, `config`, `apply`, the
`lst/utils` data types, `ProcessRunner`, the parser-provider SPI, `PluginRunResult`) are translated
first because every other package depends on their exact Java shape; the remaining packages follow.

## Verification

- Every existing test is translated one-to-one: same class, same test display name, same
  assertions and messages. A test that cannot be expressed identically is a finding to record, not
  a test to drop.
- All five lanes must pass on the ported code: `check` (default lane + format check),
  `:core:testWorker`, `:cli:testWorker`, `:cli:testIntegration`, `:cli:testRealPlugin`,
  `:cli:testContainer` — i.e. `./gradlew productionCheck`.
- Byte-level spot checks beyond the tests: the JSON report, the generated Gradle init script and
  Maven command line for a sample project, `--help` output, and the worker handshake/response JSON.
- Observable differences that are unavoidable are listed in the conventions document under
  "Known differences" and reviewed explicitly.

## Consequences

- **Library API shape changes for Java consumers.** Kotlin data classes compiled to `getX()`
  getters plus `copy`/`componentN`; Java records expose `x()` accessors and no `copy`. Source
  compatibility with the Kotlin-built artifact is therefore not preserved for data types
  (`RunResult`, `ExecutionDiagnostics`, `ToolConfig` and its nested configs, `ParserRegistration`,
  `WorkerCommand`, ...). Behavior is unchanged; the next release is a major version bump.
  Reviewers should confirm this trade-off; the alternative is listed below.
- The published `core` artifact no longer depends on `kotlin-stdlib`, and contributors need only a
  JDK.
- Kotlin's unchecked exception model has no Java equivalent. A private method whose caller
  catches the exception declares `throws`; everywhere else the checked exception is rethrown
  unchanged through `Unchecked.rethrow`, so callers observe the same exception types as before and
  no public signature gains a `throws` clause. (An earlier draft wrapped in
  `UncheckedIOException`; that would have changed the observable exception type.)
- `./gradlew test --tests "Class.method"` selects JUnit method names rather than Kotest free-text
  names; display names keep the original text for reports.
- `java -cp ... io.github.skhokhlov.rewriterunner.MainKt` invocations must switch to `...Main`.
- `internal` becomes `public`, so the javadoc JAR documents more types than Dokka did. The Javadoc
  marker is the only signal that a type is not part of the supported surface.

## Alternatives considered

- **Incremental, mixed-language migration** with both compilers active and each package ported in
  its own green PR. Rejected: it needs two test frameworks running in every lane, interop shims at
  every package boundary, and a Kotlin toolchain kept alive throughout; the port is mechanical
  enough to review as a stack instead.
- **Classes with `getX()` getters instead of records** for public data types, preserving Java
  source compatibility. Viable if compatibility matters more than idiomatic Java; it costs
  hand-written `equals`/`hashCode`/`toString` for 48 types. Not chosen by default — to be confirmed
  in review.
- **Checkstyle or Spotless** instead of google-java-format. Checkstyle enforces but does not fix;
  Spotless brings a plugin whose configuration-cache behavior the build has avoided elsewhere.
- **Keep Dokka** (it documents Java too). Rejected in favor of the tool every Java consumer expects.
- **Java Platform Module System** to express `internal` as non-exported packages. Rejected: it
  interacts badly with the shadow fat JAR and OpenRewrite's automatic modules, for a visibility
  nicety.
