plugins {
    `java-library`
}

// Vendored Spring PetClinic, the second benchmark app. See petclinic/README.md.
dependencies {
    api("org.springframework.boot:spring-boot-starter-webmvc")
    api("org.springframework.boot:spring-boot-starter-thymeleaf")
    api("org.springframework.boot:spring-boot-starter-validation")
    api("org.springframework.boot:spring-boot-starter-data-jpa")
    api("org.springframework.boot:spring-boot-starter-cache")
    api("javax.cache:cache-api")
    api("jakarta.xml.bind:jakarta.xml.bind-api")
    runtimeOnly("com.github.ben-manes.caffeine:caffeine")
    runtimeOnly("com.h2database:h2")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("org.webjars:webjars-locator-lite")
    runtimeOnly("org.webjars.npm:bootstrap:5.3.9")
    runtimeOnly("org.webjars.npm:font-awesome:4.7.0")
}
