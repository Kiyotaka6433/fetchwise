import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    `java-library`
    `maven-publish`
    signing
}

java {
    withSourcesJar()
    withJavadocJar()
}

// Everything here is compileOnly, so the published POM has no dependencies: an application that has
// Spring Data JPA keeps its own versions, and adding fetchwise can't move it to another Spring Boot.
dependencies {
    compileOnly(platform(SpringBootPlugin.BOM_COORDINATES))
    compileOnly("org.springframework.boot:spring-boot-starter-data-jpa")
    compileOnly("org.springframework:spring-webmvc")
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    compileOnly("org.springframework:spring-test") // for @FailOnNPlusOne, which only tests load

    testImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework:spring-webmvc")
    testImplementation("jakarta.servlet:jakarta.servlet-api")
    testImplementation("org.springframework.boot:spring-boot-data-jpa-test") // @DataJpaTest
    testRuntimeOnly("com.h2database:h2")
}

tasks.javadoc {
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

publishing {
    publications {
        create<MavenPublication>("starter") {
            from(components["java"])
            artifactId = "fetchwise-spring-boot-starter"
            pom {
                name = "fetchwise"
                description = "Finds N+1 queries in Spring Data JPA applications and prefetches the associations each endpoint uses"
                url = "https://github.com/Kiyotaka6433/fetchwise"
                licenses {
                    license {
                        name = "MIT License"
                        url = "https://opensource.org/license/mit"
                    }
                }
                developers {
                    developer {
                        id = "Kiyotaka6433"
                        name = "Aryan Mori"
                        url = "https://github.com/Kiyotaka6433"
                    }
                }
                scm {
                    url = "https://github.com/Kiyotaka6433/fetchwise"
                    connection = "scm:git:https://github.com/Kiyotaka6433/fetchwise.git"
                    developerConnection = "scm:git:ssh://git@github.com/Kiyotaka6433/fetchwise.git"
                }
            }
        }
    }
    repositories {
        maven {
            name = "bundle"
            url = uri(layout.buildDirectory.dir("central"))
        }
    }
}

// Signs with the machine's own gpg, and only for a release: ./gradlew -Prelease centralBundle
signing {
    isRequired = providers.gradleProperty("release").isPresent
    if (isRequired) {
        useGpgCmd()
        sign(publishing.publications["starter"])
    }
}

val cleanBundle = tasks.register<Delete>("cleanBundle") {
    delete(layout.buildDirectory.dir("central"))
}
tasks.named("publishStarterPublicationToBundleRepository") { dependsOn(cleanBundle) }

/** The zip that central.sonatype.com takes under "Publish Component". */
tasks.register<Zip>("centralBundle") {
    dependsOn("publishStarterPublicationToBundleRepository")
    from(layout.buildDirectory.dir("central")) { exclude("**/maven-metadata*") }
    archiveFileName = "fetchwise-$version-central.zip"
    destinationDirectory = layout.buildDirectory
}
