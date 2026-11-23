plugins {
    id("erp.service-conventions") apply false
}

allprojects {
    group = "com.subhrodip"
    version = "0.1.0-SNAPSHOT"
}

subprojects {
    apply(plugin = "erp.service-conventions")
}

tasks.register<Exec>("architectureCheck") {
	// Compatibility task: Make owns the workflow and this target avoids calling Gradle back from Make.
	commandLine("make", "architecture")
}

tasks.register("test") {
    dependsOn(subprojects.map { "${it.path}:test" })
}

tasks.register("clean") {
    dependsOn(subprojects.map { "${it.path}:clean" })
}
