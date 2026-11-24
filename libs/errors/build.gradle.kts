plugins { id("erp.service-conventions") }

dependencies {
    testImplementation(platform(libs.micronaut.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
