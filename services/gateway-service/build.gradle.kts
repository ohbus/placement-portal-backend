plugins {
    id("erp.service-conventions")
    application
}

dependencies {
    implementation(project(":libs:errors"))
    implementation(platform(libs.micronaut.bom))
    implementation(libs.micronaut.http.server.netty)
    implementation(libs.micronaut.http.client)
    implementation(libs.micronaut.jackson.databind)
    implementation("io.micronaut.cache:micronaut-cache-caffeine")
    implementation(libs.micronaut.runtime)
    implementation(libs.micronaut.security.jwt)
    implementation(libs.micronaut.validation)
    implementation(libs.micronaut.kafka)
    implementation(libs.micrometer.prometheus)
    implementation(libs.opentelemetry.sdk)
    implementation(libs.opentelemetry.exporter.otlp)
    annotationProcessor(libs.micronaut.inject.java)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback.classic)
    compileOnly(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.jackson.databind)
    testImplementation(libs.micronaut.test.junit5)
    testCompileOnly(libs.logback.classic)
    testAnnotationProcessor(libs.micronaut.inject.java)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.gateway.Application")
}
