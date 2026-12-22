// Runs the starter's tests on Spring Boot 3 against the same class files that were compiled for Spring
// Boot 4, which is what an application on Boot 3 would get from the published jar.
val boot3 = "org.springframework.boot:spring-boot-dependencies:3.5.16"

dependencies {
    testImplementation(platform(boot3))
    testImplementation(project(":starter"))
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework:spring-webmvc")
    testImplementation("jakarta.servlet:jakarta.servlet-api")
    testRuntimeOnly("com.h2database:h2")
}

sourceSets.test {
    java.srcDir("../starter/src/test/java")
    java.exclude("io/fetchwise/eager/DataJpaSliceTest.java") // Boot 4 only; DataJpaSliceBoot3Test is its copy
    resources.srcDir("../starter/src/test/resources")
}
