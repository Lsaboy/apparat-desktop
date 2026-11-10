// Desktop (Linux / Windows) build of Apparat. The Android app is a git submodule (android/),
// pinned to the Android version this build is known to work with. Run:  ./gradlew run
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        google()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}
rootProject.name = "ApparatDesktop"

val androidRoot = file(providers.gradleProperty("androidRoot").get())
check(androidRoot.resolve("app/src/main/java").isDirectory) {
    "No Android app at $androidRoot. Run: git submodule update --init"
}
include(":engine", ":app")
