plugins {
    base
    alias(libs.plugins.shadow) apply false
}

// Derive version from git tag (CI) or git describe (local); fall back to SNAPSHOT.
val tagVersion = System.getenv("GITHUB_REF")
    ?.takeIf { it.startsWith("refs/tags/") }
    ?.removePrefix("refs/tags/v")
val gitDescribe = runCatching {
    providers.exec { commandLine("git", "describe", "--tags", "--exact-match") }
        .standardOutput.asText.get().trim().removePrefix("v")
}.getOrNull()
val projectVersion = tagVersion ?: gitDescribe ?: "1.0-SNAPSHOT"

allprojects {
    version = projectVersion
}

// Aggregates the per-module Javadoc sites under one root for GitHub Pages.
val aggregateJavadoc by tasks.registering(Sync::class) {
    group = "documentation"
    description = "Collects the core and cli Javadoc sites under build/docs/javadoc."
    dependsOn(":core:javadoc", ":cli:javadoc")
    into(layout.buildDirectory.dir("docs/javadoc"))
    from(layout.projectDirectory.dir("core/build/docs/javadoc")) { into("core") }
    from(layout.projectDirectory.dir("cli/build/docs/javadoc")) { into("cli") }
    doLast {
        destinationDir.resolve("index.html").writeText(
            """
            <!DOCTYPE html>
            <html lang="en">
            <head><meta charset="utf-8"><title>rewrite-runner API documentation</title></head>
            <body>
            <h1>rewrite-runner API documentation</h1>
            <ul>
              <li><a href="core/index.html">core</a> — library API (<code>RewriteRunner</code>, <code>RunResult</code>, <code>ToolConfig</code>, parser extensibility)</li>
              <li><a href="cli/index.html">cli</a> — command-line entry point</li>
            </ul>
            </body>
            </html>
            """.trimIndent() + "\n"
        )
    }
}

// `check` is the default untagged lane. The production gate explicitly adds every
// tagged lane so release verification covers the entire suite.
// A dependency on root `check` does not implicitly select the subprojects' checks.
tasks.named("check") {
    dependsOn(":core:check", ":cli:check")
}

tasks.register("productionCheck") {
    group = "verification"
    description = "Runs every configured production verification lane and builds the release fat JAR."
    dependsOn(
        "check", ":core:testWorker", ":cli:testWorker", ":cli:testIntegration",
        ":cli:testRealPlugin", ":cli:testContainer", ":cli:shadowJar"
    )
}
