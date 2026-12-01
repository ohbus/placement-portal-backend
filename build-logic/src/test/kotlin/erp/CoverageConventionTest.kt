package erp

import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertTrue
import org.gradle.testkit.runner.GradleRunner

class CoverageConventionTest {
    @Test
    fun executableProjectsExposeCoverageVerificationAndSummaryTasks() {
        val projectDir = Files.createTempDirectory("coverage-convention-test")
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"coverage-test\"\n")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("erp.service-conventions")
                application
            }

            application {
                mainClass.set("example.Main")
            }

            tasks.register("coveragePolicySelfCheck") {
                doLast {
                    val rules = tasks.named<org.gradle.testing.jacoco.tasks.JacocoCoverageVerification>("jacocoTestCoverageVerification").get().violationRules.rules
                    val ruleText = rules.joinToString("|") { rule ->
                        rule.element + ":" + rule.limits.joinToString(",") { limit -> "${'$'}{limit.counter}=${'$'}{limit.minimum}" } + ":" + rule.includes.joinToString(",")
                    }
                    println(ruleText)
                }
            }
            """.trimIndent(),
        )
        projectDir.resolve("src/main/java/example").createDirectories()
        projectDir.resolve("src/main/java/example/Main.java").writeText(
            "package example; public final class Main { public static void main(String[] args) {} }\n",
        )
        projectDir.resolve("src/main/java/example/AuthorizationService.java").writeText(
            "package example; public final class AuthorizationService {}\n",
        )
        projectDir.resolve("src/test/java/example").createDirectories()
        projectDir.resolve("src/test/java/example/MainTest.java").writeText(
            "package example; public final class MainTest {}\n",
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("coveragePolicySelfCheck", "tasks", "--all")
            .forwardOutput()
            .build()

        assertTrue(result.output.contains("jacocoTestCoverageVerification"))
        assertTrue(result.output.contains("coverageSummary"))
        assertTrue(result.output.contains("BUNDLE:LINE=0.95"))
        assertTrue(result.output.contains("BRANCH=0.90"))
        assertTrue(result.output.contains("CLASS:BRANCH=1.00"))
    }

    @Test
    fun criticalClassRulesRejectUncoveredBranches() {
        val projectDir = Files.createTempDirectory("coverage-critical-branch-test")
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"coverage-critical-branch\"\n")
        projectDir.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("erp.service-conventions")
            }

            repositories { mavenCentral() }
            dependencies {
                testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
                testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
            }
            tasks.test { useJUnitPlatform() }
            tasks.register("coveragePolicySelfCheck") {
                doLast {
                    val rules = tasks.named<org.gradle.testing.jacoco.tasks.JacocoCoverageVerification>("jacocoTestCoverageVerification").get().violationRules.rules
                    println(rules.joinToString("|") { rule -> rule.element + ":" + rule.includes.joinToString(",") })
                }
            }
            """.trimIndent(),
        )
        projectDir.resolve("src/main/java/example").createDirectories()
        projectDir.resolve("src/main/java/example/Main.java").writeText(
            "package example; public final class Main { public static void main(String[] args) {} }\n",
        )
        projectDir.resolve("src/main/java/example/AuthorizationService.java").writeText(
            "package example; public final class AuthorizationService { public boolean allowed(boolean privileged) { if (privileged) return true; return false; } }\n",
        )
        projectDir.resolve("src/test/java/example").createDirectories()
        projectDir.resolve("src/test/java/example/AuthorizationServiceTest.java").writeText(
            "package example; import static org.junit.jupiter.api.Assertions.assertTrue; import org.junit.jupiter.api.Test; public final class AuthorizationServiceTest { @Test void privilegedUsersAreAllowed() { assertTrue(new AuthorizationService().allowed(true)); } }\n",
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("jacocoTestCoverageVerification")
            .forwardOutput()
            .buildAndFail()

        assertTrue(result.output.contains("Rule violated for class"))
    }

    @Test
    fun placeholderProjectsDoNotRegisterCoverageSummary() {
        val projectDir = Files.createTempDirectory("coverage-placeholder-test")
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"coverage-placeholder\"\n")
        projectDir.resolve("build.gradle.kts").writeText("plugins { id(\"erp.service-conventions\") }\n")
        projectDir.resolve("src/main/resources").createDirectories()
        projectDir.resolve("src/main/resources/application.yml").writeText("placeholder: true\n")

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("tasks", "--all")
            .forwardOutput()
            .build()

        assertTrue(!result.output.contains("coverageSummary"))
    }

    @Test
    fun sourceOnlyProjectsDoNotRunCoverageSummary() {
        val projectDir = Files.createTempDirectory("coverage-source-only-test")
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"coverage-source-only\"\n")
        projectDir.resolve("build.gradle.kts").writeText("plugins { id(\"erp.service-conventions\") }\n")
        projectDir.resolve("src/main/java/example").createDirectories()
        projectDir.resolve("src/main/java/example/Main.java").writeText(
            "package example; public final class Main {}\n",
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("tasks", "--all")
            .forwardOutput()
            .build()

        assertTrue(!result.output.contains("coverageSummary"))
    }

    @Test
    fun criticalSourceOnlyProjectsKeepAnExplicitEmptySummary() {
        val projectDir = Files.createTempDirectory("coverage-critical-source-only-test")
        projectDir.resolve("settings.gradle.kts").writeText("rootProject.name = \"coverage-critical-source-only\"\n")
        projectDir.resolve("build.gradle.kts").writeText("plugins { id(\"erp.service-conventions\") }\n")
        projectDir.resolve("src/main/java/example").createDirectories()
        projectDir.resolve("src/main/java/example/AuthorizationService.java").writeText(
            "package example; public final class AuthorizationService {}\n",
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("coverageSummary")
            .forwardOutput()
            .buildAndFail()

        assertTrue(result.output.contains("critical coverage requires test sources"))
    }
}
