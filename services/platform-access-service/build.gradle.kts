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
    implementation(libs.jackson.databind)
    implementation("io.micronaut.cache:micronaut-cache-caffeine")
    implementation(libs.micronaut.runtime)
    implementation(libs.micronaut.security.jwt)
    implementation(libs.micronaut.validation)
    implementation(libs.micronaut.data.jdbc)
    implementation(libs.micronaut.flyway)
    implementation(libs.micronaut.kafka)
    implementation(libs.micrometer.prometheus)
    annotationProcessor(libs.micronaut.inject.java)
    annotationProcessor(libs.micronaut.data.processor)
    ksp(libs.micronaut.inject.kotlin)
    ksp(libs.micronaut.data.processor)
    ksp(libs.micronaut.serde.processor)
    runtimeOnly(libs.micronaut.jdbc.hikari)
    runtimeOnly(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    runtimeOnly(libs.logback.classic)
    compileOnly(libs.logback.classic)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.micronaut.test.junit5)
    testCompileOnly(libs.logback.classic)
    testImplementation(libs.postgresql)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.kafka)
    testAnnotationProcessor(libs.micronaut.inject.java)
    kspTest(libs.micronaut.inject.kotlin)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.access.Application")
}
