plugins { id("erp.service-conventions") }

tasks.register<JavaExec>("privacySelfCheck") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.subhrodip.placementportal.audit.privacy.PrivacyOperationsSelfTest")
    jvmArgs("-ea")
}
