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
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation(libs.micronaut.runtime)
    implementation(libs.micronaut.security.jwt)
    implementation(libs.micronaut.validation)
    implementation(libs.micronaut.data.jdbc)
    implementation(libs.micronaut.flyway)
    implementation(libs.micronaut.kafka)
    implementation(libs.micrometer.prometheus)
    annotationProcessor(libs.micronaut.inject.java)
    ksp(libs.micronaut.inject.kotlin)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.micronaut.test.junit5)
    testImplementation(libs.postgresql)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.kafka)
    testAnnotationProcessor(libs.micronaut.inject.java)
    kspTest(libs.micronaut.inject.kotlin)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.academics.Application")
}
