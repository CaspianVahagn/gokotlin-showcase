pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google { content { includeGroupAndSubgroups("androidx") } } // sqlite-bundled
    }
}

rootProject.name = "realworld-kmp"
