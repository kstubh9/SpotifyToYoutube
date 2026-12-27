plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0"
}
android {
    namespace = "app.cratehop"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { applicationId = "app.cratehop"; minSdk = 26; targetSdk = 36; versionCode = 3; versionName = "2.0.2"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    // The release key is never in the repo. Without it, release builds are left unsigned.
    val keyFile = System.getenv("CRATEHOP_KEYSTORE")
    if (keyFile != null) signingConfigs.create("release") { storeFile = file(keyFile); storePassword = System.getenv("CRATEHOP_KEY_PASSWORD"); keyAlias = "cratehop"; keyPassword = System.getenv("CRATEHOP_KEY_PASSWORD") }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"); signingConfig = signingConfigs.findByName("release") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isIncludeAndroidResources = true
        unitTests.all { t -> t.maxHeapSize = "3g"
            System.getenv("ROBOLECTRIC_DIR")?.let { t.systemProperty("robolectric.offline", "true"); t.systemProperty("robolectric.usePreinstrumentedJars", "false"); t.systemProperty("robolectric.dependency.dir", it) } } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3"); implementation("androidx.compose.material:material-icons-extended"); implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.1"); implementation("androidx.navigation:navigation-compose:2.10.2"); implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0"); implementation("androidx.webkit:webkit:1.18.0")
    implementation("io.github.dokar3:quickjs-kt-android:1.1.4"); implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("junit:junit:4.13.2"); testImplementation("org.robolectric:robolectric:4.18.1"); testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("io.github.dokar3:quickjs-kt-jvm:1.1.4"); testImplementation("androidx.compose.ui:ui-test-junit4"); debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.84.0"); testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.84.0")
    androidTestImplementation("androidx.test:runner:1.7.0"); androidTestImplementation("junit:junit:4.13.2")
}
// The same script files the browser version uses, plus the app's own entry point.
val coreScripts = tasks.register<Copy>("coreScripts") { from("../../src") { include("*.js"); exclude("app.js") }; into("src/main/assets/js") }
tasks.named("preBuild") { dependsOn(coreScripts) }
