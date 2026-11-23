plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all"))
}

repositories {
    mavenCentral()
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgs("-Duser.timezone=UTC")
    systemProperty("file.encoding", "UTF-8")
}

tasks.withType<Jar>().configureEach {
    manifest.attributes["Implementation-Version"] = project.version
}

configurations.configureEach {
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}
