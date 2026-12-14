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
    includeBuild("build-logic")
}

rootProject.name = "placement-portal-backend"

include(
    ":libs:errors",
    ":libs:healthcheck",
    ":infra:migration-runner",
    ":services:platform-runtime",
    ":services:gateway-service",
    ":services:platform-access-service",
    ":services:admissions-student-service",
    ":services:academics-attendance-service",
    ":services:finance-service",
    ":services:assessment-result-service",
    ":services:communication-service",
    ":services:document-service",
    ":services:audit-service",
    ":services:analytics-service",
    ":services:admin-service",
)
