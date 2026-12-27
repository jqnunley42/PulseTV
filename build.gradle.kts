import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.protobuf) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
}

val ktlintEngineVersion = libs.versions.ktlintEngine.get()

subprojects {
    pluginManager.withPlugin("io.gitlab.arturbosch.detekt") {
        extensions.configure<DetektExtension> {
            buildUponDefaultConfig = true
            config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            parallel = true
        }
        tasks.withType<Detekt>().configureEach {
            jvmTarget = "17"
            exclude("**/build/generated/**")
            exclude { entry ->
                entry.file.invariantSeparatorsPath.contains("/build/generated/")
            }
            reports {
                html.required.set(true)
                xml.required.set(true)
                txt.required.set(false)
                sarif.required.set(false)
            }
        }
    }

    pluginManager.withPlugin("org.jlleitschuh.gradle.ktlint") {
        extensions.configure<KtlintExtension> {
            version.set(ktlintEngineVersion)
            android.set(project.path == ":app" || project.path == ":core:data" || project.path == ":core:network")
            ignoreFailures.set(false)
            filter {
                exclude("**/generated/**")
                exclude { entry ->
                    entry.file.invariantSeparatorsPath.contains("/build/generated/")
                }
            }
        }
    }
}
