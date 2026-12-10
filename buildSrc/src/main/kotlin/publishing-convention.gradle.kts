import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import org.cyclonedx.gradle.CyclonedxDirectTask

plugins {
    id("com.vanniktech.maven.publish")
    java
}

mavenPublishing {
    // Plain Java library: javadoc JAR from the standard `javadoc` task plus a sources JAR.
    configure(JavaLibrary(JavadocJar.Javadoc(), true))

    publishToMavenCentral()

    signAllPublications()

    pom {
        name.set(project.name)
        description.set(project.description)
        url.set("https://github.com/skhokhlov/rewrite-runner")

        licenses {
            license {
                name.set("Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0")
            }
        }

        developers {
            developer {
                id.set("skhokhlov")
                name.set("Sergey Khokhlov")
                url.set("https://github.com/skhokhlov")
            }
        }

        scm {
            connection.set("scm:git:git://github.com/skhokhlov/rewrite-runner.git")
            developerConnection.set("scm:git:ssh://github.com/skhokhlov/rewrite-runner.git")
            url.set("https://github.com/skhokhlov/rewrite-runner")
        }
    }
}

pluginManager.withPlugin("org.cyclonedx.bom") {
    val cyclonedxDirectBom = tasks.named<CyclonedxDirectTask>("cyclonedxDirectBom")

    publishing {
        publications.withType<MavenPublication>().configureEach {
            artifact(cyclonedxDirectBom.flatMap { it.jsonOutput }) {
                extension = "json"
                classifier = "cyclonedx"
                builtBy(cyclonedxDirectBom)
            }
        }
    }
}
