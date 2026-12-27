plugins { id("com.android.application") version "8.13.0"; id("org.jetbrains.kotlin.android") version "2.2.20" }
android {
    namespace = "app.cratehop.signin"; compileSdk = 36
    defaultConfig { applicationId = "app.cratehop.signin"; minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.isIncludeAndroidResources = true
        unitTests.all { t -> System.getenv("ROBOLECTRIC_DIR")?.let { t.systemProperty("robolectric.offline", "true"); t.systemProperty("robolectric.usePreinstrumentedJars", "false"); t.maxHeapSize = "3g"; t.systemProperty("robolectric.dependency.dir", it) } } }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation("androidx.webkit:webkit:1.14.0")
    testImplementation("junit:junit:4.13.2"); testImplementation("org.robolectric:robolectric:4.15.1")
}
// The page scripts are the same files the browser version uses.
val scripts by tasks.registering(Copy::class) { from("../../src") { include("spotify-reader.js", "ytm.js") }; into("src/main/assets") }
tasks.named("preBuild") { dependsOn(scripts) }
