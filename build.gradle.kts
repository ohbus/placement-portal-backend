plugins {
    id("erp.service-conventions") apply false
    id("org.cyclonedx.bom") version "2.3.0" apply false
    id("org.sonarqube") version "6.2.0.5505"
}

allprojects {
    group = "com.subhrodip"
    version = "0.1.0-SNAPSHOT"
}

subprojects {
    apply(plugin = "erp.service-conventions")
}

sonar {
    properties {
        property("sonar.projectKey", "ohbus_placement-portal-backend")
        property("sonar.organization", "ohbus")
        property("sonar.host.url", "https://sonarcloud.io")
        property(
            "sonar.coverage.jacoco.xmlReportPaths",
            subprojects.joinToString(",") {
                "${it.projectDir}/build/reports/jacoco/test/jacocoTestReport.xml"
            },
        )
        property(
            "sonar.exclusions",
            listOf(
                "**/generated/**",
                "**/*_Factory*",
                "**/Application.kt",
                "**/Application.class",
                "**/*\$Generated*",
                "**/dto/**",
                "services/admin-service/frontend/dist/**",
                "services/admin-service/frontend/node_modules/**",
            ).joinToString(","),
        )
        property(
            "sonar.coverage.exclusions",
            listOf(
                "**/generated/**",
                "**/*_Factory*",
                "**/Application.kt",
                "**/*Dto.kt",
                "**/*DTO.kt",
                "**/*Request.kt",
                "**/*Response.kt",
                "**/*Event.kt",
                "**/*Record.kt",
            ).joinToString(","),
        )
    }
}

tasks.register<Exec>("architectureCheck") {
    // Compatibility task: Make owns the workflow and this target avoids calling Gradle back from Make.
    commandLine("make", "architecture")
}

tasks.register("test") {
    dependsOn(subprojects.map { "${it.path}:test" })
}

tasks.register("clean") {
    dependsOn(subprojects.map { "${it.path}:clean" })
}
