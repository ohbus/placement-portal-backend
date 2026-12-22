plugins {
    `kotlin-dsl`
}

repositories {
    maven {
        name = "GoogleMavenCentral"
        url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        allowInsecureContinueWhenDisabled.set(true)
    }
    gradlePluginPortal()
    mavenCentral()
}

dependencies {
    constraints {
        implementation("org.bouncycastle:bcprov-jdk18on") {
            version {
                strictly("1.85")
            }
            because("Keep the SonarQube scanner transitive provider past its critical and high advisories")
        }
    }
    implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.21")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    implementation("org.jetbrains.kotlin:kotlin-allopen:2.4.21")
    implementation("org.jetbrains.kotlin:kotlin-serialization:2.4.21")
    implementation("com.google.devtools.ksp:com.google.devtools.ksp.gradle.plugin:2.3.15")
    implementation("org.cyclonedx:cyclonedx-gradle-plugin:3.6.1")
    testImplementation(gradleTestKit())
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

group = "com.subhrodip.build"
version = "0.1.0-SNAPSHOT"
