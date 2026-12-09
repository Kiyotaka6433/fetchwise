plugins {
    application
}

// Runs the vendored Conduit app in-process under each fetch policy and records what it costs.
// ./gradlew :bench:run --args="--db h2"   (see bench/README.md)
dependencies {
    implementation(project(":starter"))
    implementation(project(":conduit"))
    implementation(project(":petclinic"))
    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

application {
    mainClass = "io.fetchwise.bench.Bench"
    applicationDefaultJvmArgs = listOf("-Xmx2g")
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

// Extra JVM flags for one run, e.g. BENCH_JVM_ARGS="-XX:StartFlightRecording=filename=build/bench.jfr"
tasks.named<JavaExec>("run") {
    providers.environmentVariable("BENCH_JVM_ARGS").orNull?.let { jvmArgs(it.split(" ")) }
}
