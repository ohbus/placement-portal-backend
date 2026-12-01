plugins { id("erp.service-conventions") }

dependencies {
    implementation(project(":libs:errors"))
    testImplementation(platform(libs.micronaut.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.register<JavaExec>("foundationSelfCheck") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.subhrodip.placementportal.runtime.FoundationSelfTest")
    jvmArgs("-ea")
}
