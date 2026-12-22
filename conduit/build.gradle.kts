plugins {
    `java-library`
}

// Vendored RealWorld ("Conduit") backend, used as the benchmark app. See conduit/README.md.
dependencies {
    api("org.springframework.boot:spring-boot-starter-web")
    api("org.springframework.boot:spring-boot-starter-security")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("org.springframework.boot:spring-boot-starter-data-jpa")
    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-security-test")
}

/** Starts the API on port 8080. A page on http://localhost:3000 may call it. */
tasks.register<JavaExec>("run") {
    group = "application"
    mainClass = "io.github.raeperd.realworld.RealWorldApplication"
    classpath = sourceSets.main.get().runtimeClasspath
}
