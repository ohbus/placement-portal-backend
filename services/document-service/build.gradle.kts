plugins {
    id("erp.service-conventions")
    application
}

dependencies {
    implementation(platform(libs.micronaut.bom))
    implementation(libs.micronaut.http.server.netty)
    implementation(libs.micronaut.jackson.databind)
    implementation(libs.jackson.databind)
    implementation(libs.micrometer.core)
    implementation(libs.micronaut.runtime)
    implementation(libs.micronaut.security.jwt)
    implementation(libs.micronaut.validation)
    implementation(libs.micronaut.kafka)
    implementation(libs.micronaut.data.jdbc)
    implementation(libs.micronaut.flyway)
    implementation("software.amazon.awssdk:s3:2.54.3")
    annotationProcessor(libs.micronaut.inject.java)
    annotationProcessor(libs.micronaut.data.processor)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.micronaut.test.junit5)
    testAnnotationProcessor(libs.micronaut.inject.java)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.document.Application")
}
