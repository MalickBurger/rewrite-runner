import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    java
    jacoco
}

group = "io.github.skhokhlov.rewriterunner"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

val sharedTestSources = rootProject.layout.projectDirectory.dir("test-support/src/main/java")
sourceSets["test"].java.srcDir(sharedTestSources)

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}

tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).apply {
        encoding = "UTF-8"
        addStringOption("Xdoclint:none", "-quiet")
        links("https://docs.oracle.com/en/java/javase/21/docs/api/")
    }
}

// Every lane tag a test class may declare. Each module exposes the subset it has a task for
// through `testLanes`, which the lane validator checks before any Test task runs.
val laneTags = listOf("integration", "worker", "real-plugin", "container")
val testLanes: ListProperty<String> = objects.listProperty<String>().convention(listOf("worker"))
extra["testLanes"] = testLanes

// Validate the lane classification of every compiled test class before filtering: unknown tags,
// multiple lane tags, lanes without a task in this module, and untagged integration classes fail
// the build. Runs ahead of each Test task, so `--tests` filters never hide a misclassified class.
val validateTestLanes by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Validates the JUnit lane tag of every compiled test class."
    val testClassesDirs = sourceSets["test"].output.classesDirs
    inputs.files(testClassesDirs)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("io.github.skhokhlov.rewriterunner.testsupport.TestLaneClassification")
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOf(testClassesDirs.asPath, testLanes.get().joinToString(","))
        }
    )
}

tasks.withType<Test>().configureEach {
    dependsOn(validateTestLanes)
    jvmArgs("-Xmx2g")
    testLogging.exceptionFormat = TestExceptionFormat.FULL
    // A lane expression that selects no tests is a configuration error, not a green run.
    failOnNoDiscoveredTests.set(true)
}

// The default lane runs untagged tests. JUnit tag filters own lane selection; each lane task
// declares its own include so aggregate runs stay independent.
tasks.named<Test>("test") {
    useJUnitPlatform {
        excludeTags(*laneTags.toTypedArray())
    }
}

tasks.register<Test>("testWorker") {
    group = "verification"
    description = "Runs tests tagged worker, including cross-platform forked execution."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("worker")
    }
    shouldRunAfter(tasks.named("test"))
}

// Resolve google-java-format locally in each subproject to avoid cross-project configuration
// resolution (required for Gradle 9 project isolation / configuration cache compatibility).
val googleJavaFormat by configurations.creating {
    isCanBeResolved = true
    isCanBeConsumed = false
}

val libs = project.extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    googleJavaFormat(libs.findLibrary("google-java-format").get())
}

val javaSources = fileTree(projectDir) { include("src/**/*.java") } +
    fileTree(sharedTestSources) { include("**/*.java") }

// google-java-format reaches into javac internals; these exports are required on JDK 16+.
val googleJavaFormatJvmArgs = listOf(
    "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
    "--add-exports=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
    "--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
    "--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED",
    "--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
    "--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED"
)

// javaFormatCheck — verifies code style; wired into the standard `check` lifecycle task.
tasks.register<JavaExec>("javaFormatCheck") {
    group = "verification"
    description = "Check Java code style with google-java-format (AOSP style)."
    classpath = googleJavaFormat
    mainClass.set("com.google.googlejavaformat.java.Main")
    jvmArgs(googleJavaFormatJvmArgs)
    inputs.files(javaSources)
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOf("--aosp", "--dry-run", "--set-exit-if-changed") +
                javaSources.files.map { it.absolutePath }.sorted()
        }
    )
    workingDir = projectDir
}

// javaFormat — auto-fixes style violations in-place.
tasks.register<JavaExec>("javaFormat") {
    group = "formatting"
    description = "Auto-fix Java code style issues with google-java-format (AOSP style)."
    classpath = googleJavaFormat
    mainClass.set("com.google.googlejavaformat.java.Main")
    jvmArgs(googleJavaFormatJvmArgs)
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOf("--aosp", "--replace") + javaSources.files.map { it.absolutePath }.sorted()
        }
    )
    workingDir = projectDir
}

// Wire javaFormatCheck into the standard check lifecycle so `./gradlew check` enforces style.
// Configure JaCoCo to emit XML + HTML reports and auto-run after every test task.
afterEvaluate {
    tasks.findByName("check")?.dependsOn("javaFormatCheck")

    tasks.withType<JacocoReport>().configureEach {
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
    }

    tasks.findByName("test")?.finalizedBy(tasks.named("jacocoTestReport"))
}
