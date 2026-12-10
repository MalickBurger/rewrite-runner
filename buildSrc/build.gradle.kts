plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
    gradlePluginPortal()
}

dependencies {
    implementation(libs.com.vanniktech.maven.publish.gradle.plugin)
    implementation(libs.org.cyclonedx.bom.gradle.plugin)
}
