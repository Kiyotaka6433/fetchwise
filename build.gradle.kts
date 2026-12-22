import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    id("org.springframework.boot") version "4.1.2" apply false
}

subprojects {
    apply(plugin = "java")

    group = "io.github.kiyotaka6433"
    version = "0.3.0"

    repositories {
        mavenCentral()
    }

    // The starter runs on Java 17, like Spring Boot itself. The benchmark apps use Java 25.
    val javaRelease = if (name == "starter" || name == "compat-boot3") 17 else 25
    tasks.withType<JavaCompile>().configureEach {
        options.release.set(javaRelease)
        options.encoding = "UTF-8"
        options.compilerArgs.add("-parameters")
    }

    dependencies {
        // The starter and its Boot 3 check choose their own Spring Boot version.
        if (name != "starter" && name != "compat-boot3") {
            "implementation"(platform(SpringBootPlugin.BOM_COORDINATES))
        }
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging {
            events("failed")
            showStandardStreams = false
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}
