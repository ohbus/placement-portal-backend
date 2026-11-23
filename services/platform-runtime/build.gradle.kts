plugins { id("erp.service-conventions") }

tasks.register<JavaExec>("foundationSelfCheck") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.subhrodip.placementportal.runtime.FoundationSelfTest")
    jvmArgs("-ea")
}
