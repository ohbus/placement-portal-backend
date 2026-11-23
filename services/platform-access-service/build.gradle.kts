plugins {
    id("erp.service-conventions")
    application
}

dependencies {
    implementation(platform(libs.micronaut.bom))
    implementation(libs.micronaut.http.server.netty)
    implementation(libs.micronaut.http.client)
    implementation(libs.micronaut.jackson.databind)
    implementation(libs.jackson.databind)
    implementation(libs.micronaut.runtime)
    implementation(libs.micronaut.security.jwt)
    implementation(libs.micronaut.validation)
    implementation(libs.micronaut.data.jdbc)
    implementation(libs.micronaut.flyway)
    implementation(libs.micronaut.kafka)
    implementation(libs.micrometer.prometheus)
    annotationProcessor(libs.micronaut.inject.java)
    annotationProcessor(libs.micronaut.data.processor)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.postgresql)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.micronaut.test.junit5)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.kafka)
    testAnnotationProcessor(libs.micronaut.inject.java)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.access.Application")
}
