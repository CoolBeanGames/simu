import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keys = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

/** Settings the Firebase console gives for a project; blank until the file is there, which leaves accounts out of the build. */
@Suppress("UNCHECKED_CAST")
class FirebaseFile(name: String) {
    private val o = file(name).takeIf { it.exists() }?.let { groovy.json.JsonSlurper().parse(it) as Map<String, Any> }
    private val clients = (o?.get("client") as? List<Map<String, Any>>).orEmpty()
    val project = (o?.get("project_info") as? Map<String, Any>)?.get("project_id")?.toString().orEmpty()
    val key = (clients.firstOrNull()?.get("api_key") as? List<Map<String, Any>>)?.first()?.get("current_key")?.toString().orEmpty()

    /** Google sign-in only works once the file lists this app with its signing fingerprint. */
    val webClient = if (clients.none { c -> "com.simu.app" in c["client_info"].toString() && oauth(c).any { it["client_type"] == 1 } }) ""
    else clients.flatMap(::oauth).firstOrNull { it["client_type"] == 3 }?.get("client_id")?.toString().orEmpty()

    private fun oauth(c: Map<String, Any>) = (c["oauth_client"] as? List<Map<String, Any>>).orEmpty()
}
val accounts = FirebaseFile("google-services-accounts.json")
val own = FirebaseFile("google-services-simu.json")

android {
    namespace = "com.simu.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.simu.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 36
        versionName = "0.32.0"
        // RetroArch is native code. x86_64 only for the Android emulator on a PC: -Ppc
        ndk { abiFilters += if (project.hasProperty("pc")) listOf("x86_64") else listOf("arm64-v8a") }
        buildConfigField("String", "REPO", "\"CoolBeanGames/simu-releases\"")   // public; where Updater looks
        buildConfigField("String", "ACCOUNTS_PROJECT", "\"${accounts.project}\"")
        buildConfigField("String", "ACCOUNTS_KEY", "\"${accounts.key}\"")
        buildConfigField("String", "GOOGLE_CLIENT", "\"${accounts.webClient}\"")
        buildConfigField("String", "OWN_PROJECT", "\"${own.project}\"")
        buildConfigField("String", "OWN_KEY", "\"${own.key}\"")
    }
    // A personal build that brings its own song: -Psong=path. Never for a public release.
    findProperty("song")?.let { path ->
        val dir = layout.buildDirectory.dir("song").get().asFile
        file(path).copyTo(File(dir, "music"), overwrite = true)
        sourceSets["main"].assets.srcDir(dir)
    }
    // The same for menu sounds: -Psounds=folder with change.wav, select.wav, back.wav, trophy.wav and update.wav.
    findProperty("sounds")?.let { path ->
        val dir = layout.buildDirectory.dir("sounds").get().asFile
        file(path).copyRecursively(File(dir, "sounds"), overwrite = true)
        sourceSets["main"].assets.srcDir(dir)
    }
    signingConfigs {
        if (keys.isNotEmpty()) create("release") {
            storeFile = file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    // Extracted at installation, as RetroArch expects, and smaller to download.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libretroarch-activity.so" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.maxParallelForks = 3; it.maxHeapSize = "1500m"; it.inputs.property("emulator", System.getenv("FIRESTORE_EMULATOR_HOST").orEmpty()) }     // AccountTest skips itself without one
    }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.android.gms:play-services-auth:21.1.1")       // permission to use the person's Drive
    implementation("com.google.firebase:firebase-messaging:24.1.0")       // alerts about people; off until Push has its values
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.github.luben:zstd-jni:1.5.7-6@aar")       // reads PPSSPP's save states
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.github.luben:zstd-jni:1.5.7-6")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
