pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "fetchwise"

include("starter", "conduit", "petclinic", "bench")

// The starter's tests on Spring Boot 3, off by default because it downloads a second Spring Boot:
// ./gradlew -Pboot3 :compat-boot3:test
if (providers.gradleProperty("boot3").isPresent) {
    include("compat-boot3")
}
