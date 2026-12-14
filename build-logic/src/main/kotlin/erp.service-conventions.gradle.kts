import java.math.BigDecimal
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.graalvm.buildtools.gradle.dsl.GraalVMExtension
import org.jetbrains.kotlin.allopen.gradle.AllOpenExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.xml.sax.InputSource

import org.cyclonedx.gradle.CyclonedxDirectTask

plugins {
    `java-library`
    id("jacoco")
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.allopen")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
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
    maven {
        name = "GoogleMavenCentral"
        url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        allowInsecureContinueWhenDisabled.set(true)
    }
    mavenCentral()
}

extensions.configure<JacocoPluginExtension> {
    toolVersion = "0.8.15"
}

val sourceSets = extensions.getByType<SourceSetContainer>()
val mainSources = sourceSets.named("main").get().allSource.files.filter {
    it.isFile && it.extension in setOf("java", "kt")
}
val testSources = sourceSets.named("test").get().allSource.files.filter {
    it.isFile && it.extension in setOf("java", "kt")
}
val hasMainSources = mainSources.isNotEmpty()
val hasTestSources = testSources.isNotEmpty()
val hasKotlinSources = (mainSources + testSources).any { it.extension == "kt" }
val criticalSourceNamePattern = Regex(
    "Authorization|Mfa|MFA|Tenant|Privacy|Error|Problem|Idempotency|Retry|Mutation|Replay",
)
val criticalSourceRoots = sourceSets.named("main").get().allSource.srcDirs
val criticalClassPatterns = mainSources
    .filter { criticalSourceNamePattern.containsMatchIn(it.nameWithoutExtension) }
    .mapNotNull { source ->
        val sourceRoot = criticalSourceRoots.firstOrNull { root ->
            source.toPath().startsWith(root.toPath())
        } ?: return@mapNotNull null
        source.relativeTo(sourceRoot).path
            .substringBeforeLast('.')
            .replace(File.separatorChar, '.') + "*"
    }
    .ifEmpty {
        // Keep the rule fail-closed if a plugin supplies sources outside the
        // conventional source roots and no concrete class path can be derived.
        listOf(
            "*Authorization*",
            "*Mfa*",
            "*MFA*",
            "*Tenant*",
            "*Privacy*",
            "*Error*",
            "*Problem*",
            "*Idempotency*",
            "*Retry*",
            "*Mutation*",
            "*Replay*",
        )
    }
val hasCriticalSources = mainSources.any { criticalSourceNamePattern.containsMatchIn(it.nameWithoutExtension) }
var coverageConfigured = false

extensions.configure<AllOpenExtension> {
    annotation("jakarta.inject.Singleton")
    annotation("jakarta.inject.Named")
    annotation("io.micronaut.http.annotation.Controller")
    annotation("io.micronaut.http.client.annotation.Client")
    annotation("io.micronaut.context.annotation.Factory")
    annotation("io.micronaut.aop.Around")
}

sourceSets.named("main") {
    java.srcDir(layout.buildDirectory.dir("generated/ksp/main/kotlin"))
}
sourceSets.named("test") {
    java.srcDir(layout.buildDirectory.dir("generated/ksp/test/kotlin"))
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions.jvmTarget.set(JvmTarget.fromTarget("25"))
    compilerOptions.freeCompilerArgs.addAll(
        "-Xjsr305=strict",
        "-Xemit-jvm-type-annotations",
        "-java-parameters",
    )
}

fun FileCollection.withCoverageExclusions() = map { classes ->
    fileTree(classes) {
        exclude(
            "**/Application.class",
            "**/*_Factory.class",
            "**/*\$Generated*.class",
            "**/generated/**",
        )
    }
}

fun configureCoverage(enforceGeneralThresholds: Boolean) {
    if (coverageConfigured || !hasMainSources || (!hasTestSources && !hasCriticalSources)) return
    coverageConfigured = true

    val report = tasks.named<JacocoReport>("jacocoTestReport") {
        dependsOn(tasks.named<Test>("test"))
        reports {
            html.required.set(true)
            xml.required.set(true)
            csv.required.set(false)
        }
        classDirectories.setFrom(classDirectories.withCoverageExclusions())
    }
    val verification = tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
        dependsOn(tasks.named<Test>("test"))
        classDirectories.setFrom(classDirectories.withCoverageExclusions())
        violationRules {
            if (enforceGeneralThresholds && hasTestSources) {
                rule {
                    element = "BUNDLE"
                    limit {
                        counter = "LINE"
                        value = "COVEREDRATIO"
                        minimum = BigDecimal("0.95")
                    }
                    limit {
                        counter = "BRANCH"
                        value = "COVEREDRATIO"
                        minimum = BigDecimal("0.90")
                    }
                }
            }
            if (hasCriticalSources) {
                rule {
                    element = "CLASS"
                    includes = criticalClassPatterns
                    limit {
                        counter = "BRANCH"
                        value = "COVEREDRATIO"
                        minimum = BigDecimal("1.00")
                    }
                }
            }
        }
    }

    val summary = tasks.register("coverageSummary") {
        group = "verification"
        description = "Print the JaCoCo line and branch threshold summary."
        dependsOn(report)
        doLast {
            val reportFile = layout.buildDirectory.file("reports/jacoco/test/jacocoTestReport.xml").get().asFile
            if (!reportFile.isFile) {
                if (hasCriticalSources) {
                    error("critical coverage requires test sources and execution data")
                }
                val summaryText = "coverage summary: no test execution data (thresholds remain enforced)"
                val summaryFile = layout.buildDirectory.file("reports/jacoco/coverage-summary.txt").get().asFile
                summaryFile.parentFile.mkdirs()
                summaryFile.writeText(summaryText + System.lineSeparator())
                logger.lifecycle(summaryText)
                return@doLast
            }
            val parserFactory = DocumentBuilderFactory.newInstance()
            parserFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            parserFactory.setFeature("http://xml.org/sax/features/external-general-entities", false)
            parserFactory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            parserFactory.isXIncludeAware = false
            parserFactory.isExpandEntityReferences = false
            val parser = parserFactory.newDocumentBuilder()
            parser.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            val document = parser.parse(reportFile)
            val counters = document.getElementsByTagName("counter")
            var lineMissed = 0L
            var lineCovered = 0L
            var branchMissed = 0L
            var branchCovered = 0L
            for (index in 0 until counters.length) {
                val counter = counters.item(index)
                if (counter.parentNode != document.documentElement) continue
                when (counter.attributes.getNamedItem("type")?.nodeValue) {
                    "LINE" -> {
                        lineMissed = counter.attributes.getNamedItem("missed").nodeValue.toLong()
                        lineCovered = counter.attributes.getNamedItem("covered").nodeValue.toLong()
                    }
                    "BRANCH" -> {
                        branchMissed = counter.attributes.getNamedItem("missed").nodeValue.toLong()
                        branchCovered = counter.attributes.getNamedItem("covered").nodeValue.toLong()
                    }
                }
            }
            fun ratio(covered: Long, missed: Long) =
                if (covered + missed == 0L) 1.0 else covered.toDouble() / (covered + missed)
            val summaryText = "coverage summary: line=%.2f%% branch=%.2f%% (reports in %s)".format(
                ratio(lineCovered, lineMissed) * 100,
                ratio(branchCovered, branchMissed) * 100,
                reportFile.parentFile,
            )
            val summaryFile = layout.buildDirectory.file("reports/jacoco/coverage-summary.txt").get().asFile
            summaryFile.parentFile.mkdirs()
            summaryFile.writeText(summaryText + System.lineSeparator())
            logger.lifecycle(
                summaryText,
            )
        }
    }
    tasks.named("check") {
        dependsOn(verification, summary)
    }
    tasks.named<Test>("test") {
        finalizedBy(verification, summary)
    }
}

// Executable modules receive the blocking 95/90 bundle thresholds. Source-bearing
// library modules still receive the 100% critical-branch rule below.
plugins.withId("application") {
    pluginManager.apply("org.graalvm.buildtools.native")
    extensions.configure<GraalVMExtension> {
        toolchainDetection.set(false)
        binaries.named("main") {
            sharedLibrary.set(false)
            fallback.set(false)
            // Keep glibc dynamic for Distroless while statically linking zlib and other runtime libraries.
            buildArgs.add("--static-nolibc")
            // Include service-owned reachability metadata; Graal does not scan the
            // application's own META-INF/native-image directory automatically.
            buildArgs.add(
                "-H:ConfigurationFileDirectories=" +
                    layout.buildDirectory.dir("resources/main/META-INF/native-image").get().asFile.absolutePath,
            )
        }
    }
    configureCoverage(enforceGeneralThresholds = true)
}
fun addCatalogDependency(configuration: String, alias: String) {
    val targetConfigs = when (configuration) {
        "ksp" -> setOf("ksp", "kspKotlinProcessorClasspath")
        "kspTest" -> setOf("kspTest", "kspTestKotlinProcessorClasspath")
        else -> setOf(configuration)
    }
    configurations.matching { it.name in targetConfigs }.configureEach {
        withDependencies {
            val catalog = extensions.findByType<VersionCatalogsExtension>()?.find("libs")?.orElse(null)
            catalog?.findLibrary(alias)?.ifPresent { provider ->
                add(project.dependencies.create(provider.get()))
            }
        }
    }
}
addCatalogDependency("implementation", "coroutines-core")
addCatalogDependency("testImplementation", "coroutines-test")
if (hasKotlinSources) {
    addCatalogDependency("implementation", "micronaut-serde-jackson")
    addCatalogDependency("ksp", "micronaut-inject-kotlin")
    addCatalogDependency("ksp", "micronaut-data-processor")
    addCatalogDependency("ksp", "micronaut-serde-processor")
    addCatalogDependency("kspTest", "micronaut-inject-kotlin")
    addCatalogDependency("kspTest", "micronaut-data-processor")
    addCatalogDependency("kspTest", "micronaut-serde-processor")
}
afterEvaluate {
    val catalog = extensions.findByType<VersionCatalogsExtension>()?.find("libs")?.orElse(null)
    if (plugins.hasPlugin("application")) {
        catalog?.findLibrary("snakeyaml")
            ?.ifPresent { dependency -> dependencies.add("runtimeOnly", dependency) }
        if (project.path.startsWith(":services:")) {
            dependencies.add("implementation", project(":libs:healthcheck"))
        }
    }
    if (!plugins.hasPlugin("application") && hasMainSources) {
        configureCoverage(enforceGeneralThresholds = false)
    }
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

// CycloneDX SBOM generation for every subproject
apply(plugin = "org.cyclonedx.bom")
tasks.withType<CyclonedxDirectTask>().configureEach {
    includeConfigs.set(listOf("runtimeClasspath"))
    xmlOutput.set(layout.buildDirectory.file("reports/cyclonedx/bom.xml"))
    jsonOutput.set(layout.buildDirectory.file("reports/cyclonedx/bom.json"))
    includeLicenseText.set(false)
}
