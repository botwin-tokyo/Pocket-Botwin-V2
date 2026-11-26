buildscript { dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20") } }
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.ksp) apply false
}
tasks.register<Exec>("checkBoundaries") { commandLine("python3", "scripts/check_boundaries.py") }
tasks.register<Exec>("checkSecurity") { commandLine("python3", "scripts/check_security.py") }
