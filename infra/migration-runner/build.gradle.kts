plugins {
    id("erp.service-conventions")
    application
}

dependencies {
    implementation(platform(libs.micronaut.bom))
    implementation(libs.micronaut.flyway)
    implementation(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass.set("com.subhrodip.placementportal.migration.MigrationRunner")
}
