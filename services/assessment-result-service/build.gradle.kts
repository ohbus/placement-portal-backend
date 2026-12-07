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
    implementation(libs.micronaut.kafka)
    implementation(libs.micronaut.flyway)
    implementation(libs.micrometer.prometheus)
    ksp(platform(libs.micronaut.bom))
    ksp(libs.micronaut.inject.kotlin)
    ksp(libs.micronaut.serde.processor)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.micronaut.test.junit5)
    testImplementation(libs.postgresql)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.assessment.Application")
}
