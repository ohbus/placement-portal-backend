import org.gradle.language.jvm.tasks.ProcessResources

plugins {
    id("erp.service-conventions")
    application
}

dependencies {
    implementation(project(":libs:errors"))
    implementation(platform(libs.micronaut.bom))
    implementation(libs.micronaut.http.server.netty)
    implementation(libs.micronaut.jackson.databind)
    implementation(libs.jackson.databind)
    implementation(libs.micronaut.runtime)
    implementation(libs.micronaut.security.jwt)
    implementation(libs.micronaut.validation)
    annotationProcessor(libs.micronaut.inject.java)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.micronaut.flyway)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.jackson.databind)
    testImplementation(libs.micronaut.test.junit5)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.admin.Application")
}

val includeAdminUi = providers.gradleProperty("includeAdminUi")
    .map(String::toBoolean)
    .orElse(false)
val frontendDir = layout.projectDirectory.dir("frontend")
val frontendInstall = tasks.register<Exec>("frontendNpmCi") {
    onlyIf { includeAdminUi.get() }
    workingDir(frontendDir)
    commandLine("npm", "ci", "--ignore-scripts", "--legacy-peer-deps")
}
val frontendBuild = tasks.register<Exec>("frontendBuild") {
    onlyIf { includeAdminUi.get() }
    dependsOn(frontendInstall)
    workingDir(frontendDir)
    commandLine("npm", "run", "build")
}
tasks.named<ProcessResources>("processResources") {
    dependsOn(frontendBuild)
    if (includeAdminUi.get()) {
        exclude("static/index.html", "static/admin.js", "static/admin.css")
    }
    if (includeAdminUi.get()) {
        from(frontendDir.dir("dist/placement-portal-admin/browser")) {
            into("static")
        }
    }
}
