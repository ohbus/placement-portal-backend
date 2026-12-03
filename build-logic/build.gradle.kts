plugins {
    `kotlin-dsl`
}

dependencies {
    implementation("org.graalvm.buildtools:native-gradle-plugin:0.11.1")
    testImplementation(gradleTestKit())
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

group = "com.subhrodip.build"
version = "0.1.0-SNAPSHOT"
