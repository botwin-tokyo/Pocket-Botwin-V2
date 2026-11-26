plugins { alias(libs.plugins.android.library); alias(libs.plugins.kotlin.serialization) }
android {
    namespace = "com.pocketbotwin.adapter.govee.ble"
    compileSdk = 37
    defaultConfig { minSdk = 29; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":core:model")); implementation(project(":core:contracts"))
    implementation(libs.coroutines.android); implementation(libs.serialization.json); implementation(libs.core.ktx)
    testImplementation(libs.junit); testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.junit); androidTestImplementation(libs.androidx.test.runner); androidTestImplementation(libs.androidx.test.core)
}
