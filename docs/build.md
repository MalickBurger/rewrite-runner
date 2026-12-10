# Build & Dependencies

## buildSrc Convention Plugins

Located in `buildSrc/src/main/kotlin/`. Applied via `plugins { id("...") }` in submodule build files.

| Plugin | Applied to | What it does |
|--------|-----------|--------------|
| `java-convention` | `core`, `cli` | Java 21 toolchain, JUnit Jupiter lane tasks (`test`, `testWorker`) guarded by `validateTestLanes`, `-Xmx2g` for tests, google-java-format tasks (`javaFormatCheck`/`javaFormat`), JaCoCo XML+HTML reports auto-run after test |
| `publishing-convention` | `core`, `cli` | `maven-publish`, optional signing, sources and Javadoc JARs, POM template. In `cli`, the shadow `-all` variant is skipped from the publication so the fat JAR never goes to Maven Central |
| `sbom-convention` | `core`, `cli` | CycloneDX 1.6 JSON generation and schema/content verification. Each Maven publication includes a `cyclonedx` classifier artifact |

`javaFormatCheck` is wired into the standard `check` lifecycle task — `./gradlew check` always enforces style. The root `aggregateJavadoc` task collects the `core` and `cli` Javadoc sites under `build/docs/javadoc/{core,cli}` for GitHub Pages.

## Key Dependency Versions

Chosen for **Gradle 9.x + JDK 25 compatibility**:

| Dependency | Version | Note |
|------------|---------|------|
| JUnit | `6.1.3` | Jupiter engine + platform launcher; lane selection via `@Tag` |
| JSpecify | `1.0.1` | `@Nullable` / `@NullMarked` nullness annotations |
| Shadow plugin | `com.gradleup.shadow:9.4.1` | `com.github.johnrengelman.shadow` incompatible with Gradle 9 |
| Maven Resolver | `2.0.18` | |
| JVM toolchain | `21` | set via `java { toolchain { languageVersion = 21 } }` in `java-convention` |
| OpenRewrite | via `rewrite-recipe-bom:3.31.0`; plugin-first path uses Gradle plugin `7.32.1` and Maven plugin `6.40.0` | |
| Picocli | `4.7.7` | |
| Jackson | `3.1.3` | |
| Apache Maven Model | `3.9.16` | |
| Logback | `1.5.32` | `cli`: `implementation`; `core`: `testImplementation` |
| google-java-format | `2.0.0` | AOSP style (`--aosp`) |
| CycloneDX Gradle plugin | `3.3.0` | Generates and validates CycloneDX 1.6 JSON SBOMs for published modules |

## Build Artifacts

| Artifact | Description |
|----------|-------------|
| `core/build/libs/core-1.0-SNAPSHOT.jar` | Library JAR (no embedded deps) |
| `core/build/libs/core-1.0-SNAPSHOT-sources.jar` | Sources JAR |
| `cli/build/libs/cli-1.0-SNAPSHOT-all.jar` | Fat JAR for CLI use |
| `core/build/reports/cyclonedx/bom.json` | CycloneDX 1.6 SBOM, published as `core-<version>-cyclonedx.json` |
| `cli/build/reports/cyclonedx/bom.json` | CycloneDX 1.6 SBOM, published as `cli-<version>-cyclonedx.json` |

## Useful Build Commands

```bash
./gradlew shadowJar          # Build fat JAR → cli/build/libs/cli-1.0-SNAPSHOT-all.jar
./gradlew test               # Run untagged tests
./gradlew productionCheck    # Run every test lane + lint + release fat JAR
./gradlew check              # Run untagged tests + javaFormatCheck
./gradlew javaFormatCheck    # Format check only
./gradlew javaFormat         # Auto-fix formatting
./gradlew aggregateJavadoc   # Javadoc for core + cli → build/docs/javadoc
./gradlew jacocoTestReport   # Generate coverage report (auto-runs after test)
./gradlew verifyCyclonedxBom # Generate and validate both published-module SBOMs
```

## CI/CD

### Build workflow (`.github/workflows/build.yml`)
Triggers on push/PR to `main`/`master`. The first stage runs untagged tests and lint;
subsequent stages select class tags through dedicated Gradle tasks. No workflow enumerates tests.

**`unit` job** (default checks):
1. Set up JDK 21 (Temurin)
2. `./gradlew check shadowJar` — untagged tests, lint, and the release fat JAR

**`integration` job** (needs `unit`):
1. Set up JDK 21 (Temurin)
2. `./gradlew :cli:testIntegration` — selects the `integration` tag. Includes per-language tests,
   fake-wrapper Stage 0 coverage, and nested-Gradle fallback attribution using the current
   distribution offline.

**`windows-worker` job** (Linux/Windows matrix, needs `unit`):
1. Set up JDK 21 (Temurin)
2. `./gradlew :core:testWorker :cli:testWorker` — selects the `worker` tag on both platforms.

**`plugin-real` job** (needs `integration` and `windows-worker`):
1. Set up JDK 21 (Temurin)
2. Cache `~/.m2/repository` and `cli/build/test-cache/toolchains/` (the cache key includes the wrapper hash)
3. `./gradlew :cli:testRealPlugin --info` — selects `real-plugin` against live OpenRewrite plugins
4. Timeout: 25 minutes (covers first-run downloads)

**`container` job** (needs `plugin-real`):
1. Set up JDK 21 (Temurin)
2. `./gradlew :cli:testContainer --info` — selects `container` and runs the release fat JAR
   under a real 2 GiB Docker cgroup.

`./gradlew productionCheck` runs all lanes on the current platform. External-environment jobs
depend on earlier evidence, so offline regressions stop the expensive plugin and container stages.

### Publish workflow (`.github/workflows/publish.yml`)
Triggers on `v*` tags. Publishes `core` and the `cli` thin JAR (with sources, javadoc, and
CycloneDX JSON SBOM classifier artifacts) to Maven Central, then builds the `cli` `-all` fat JAR and uploads it as a GitHub Release asset
(`rewrite-runner-<version>-all.jar`) — the fat JAR is too large for Central. See
[`adr/0009-cli-fatjar-distribution.md`](adr/0009-cli-fatjar-distribution.md).

## Known Issues

- Stage 2 (`DependencyResolutionStage`) always fails on **this project itself** (Gradle project with no Maven local repo configured) — falls through to Stage 3 as expected
- Recipe JAR scanning logs are verbose at INFO level — expected behavior
