pluginManagement {
    repositories {
        maven {
            name = "GoogleMavenCentral"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            allowInsecureContinueWhenDisabled.set(true)
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        maven {
            name = "GoogleMavenCentral"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            allowInsecureContinueWhenDisabled.set(true)
        }
        mavenCentral()
    }
}

rootProject.name = "placement-portal-build-logic"
