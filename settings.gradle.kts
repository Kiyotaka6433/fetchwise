pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "fetchwise"

include("starter", "conduit", "petclinic", "bench")
