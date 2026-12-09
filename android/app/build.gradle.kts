import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing comes from a gitignored keystore.properties next to settings.gradle.kts, or from
// FROG_COMPANION_* environment variables. Without either, release builds are left unsigned.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use(::load)
}
fun signingValue(property: String, env: String): String? =
    keystoreProperties.getProperty(property)?.takeIf { it.isNotBlank() } ?: System.getenv(env)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("storeFile", "FROG_COMPANION_KEYSTORE")
val releaseStorePassword = signingValue("storePassword", "FROG_COMPANION_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "FROG_COMPANION_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "FROG_COMPANION_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword).all { it != null }

android {
    namespace = "xyz.beffa.frog.companion"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.tillo.frogcompanion"
        minSdk = 29
        targetSdk = 37
        versionCode = 12
        versionName = "1.3.0"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Side-by-side captures against other keyboards: the release build (R8, not debuggable, the
        // baseline profile) with the debug playground and demo autofill service, signed with the debug
        // key. Captures then time the code people install, not a debuggable build about twice as slow.
        create("capture") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    sourceSets {
        getByName("capture") {
            kotlin.srcDir("src/debug/java")
            res.srcDir("src/debug/res")
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.zxing.android.embedded)
    implementation(libs.androidx.autofill)
    implementation(libs.androidx.emoji2)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// The protocol's shared test vectors live once, at the repository root, and the Mac test suite reads the same
// file. Unit tests get its path as a system property and run again when it changes.
class ProtocolVectorsArgument(
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val file: File,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Dfrog.protocol.vectors=${file.absolutePath}")
}

tasks.withType<Test>().configureEach {
    jvmArgumentProviders += ProtocolVectorsArgument(rootProject.file("../protocol/test-vectors.json"))
    // The keyboard's tests read the bundled dictionaries from the source tree: rebuilt ones rerun them.
    inputs.dir("src/main/assets/dict").withPathSensitivity(PathSensitivity.RELATIVE)
    // HexBenchTest (hex's noisy-tap typing benchmark) runs only when asked: -Phexbench, or -Phexbench=en,de.
    providers.gradleProperty("hexbench").orNull?.let { systemProperty("frog.hexbench", it) }
}
