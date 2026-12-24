import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    // freeRASP: runtime checks for root, hooking, tampering, debugging and emulators (data/Security.kt)
    id("app.talsec.plugin")
}

/**
 * SHA-256 of the signing certificate, read from the keystore at build time. Baked into BuildConfig
 * so the app can refuse to run if it has been re-signed (see data/Integrity.kt). Returns "" when the
 * keystore isn't present (local and CI debug/test builds), which turns the runtime check off — so it
 * only ever enforces on a properly signed release. Never throws the build: a problem here just leaves
 * the check disabled.
 */
fun signingCertSha256(ksPath: String?, storePassword: String?, alias: String?): String {
    if (ksPath.isNullOrBlank() || storePassword.isNullOrBlank() || alias.isNullOrBlank()) return ""
    return runCatching {
        val ks = KeyStore.getInstance("PKCS12")
        File(ksPath).inputStream().use { ks.load(it, storePassword.toCharArray()) }
        val cert = ks.getCertificate(alias) as X509Certificate
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
    }.getOrDefault("")
}

android {
    namespace = "com.avidviewer.tv"
    // freeRASP SDK version (the plugin adds the library)
    talsec {
        sdkVersion = "20.0.1"
    }
    compileSdk = 35

    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        applicationId = "com.avidviewer.tv"
        minSdk = 23
        targetSdk = 35
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "1.0.0"

        // Expected signing cert (empty = check off). Read once here so the keystore isn't touched per build type.
        buildConfigField(
            "String",
            "EXPECTED_SIG_SHA256",
            "\"" + signingCertSha256(System.getenv("SIGNING_KEYSTORE_PATH")?.ifBlank { null }, System.getenv("SIGNING_STORE_PASSWORD"), System.getenv("SIGNING_KEY_ALIAS")) + "\""
        )
    }

    // The release key comes from GitHub Actions secrets. Every build is signed with the
    // same key so new versions install over old ones and keep your data.
    val ksPath = System.getenv("SIGNING_KEYSTORE_PATH")?.ifBlank { null }
    signingConfigs {
        if (ksPath != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (ksPath != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            // smbj's encryption library ships duplicate license/manifest files
            excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST")
        }
    }
    // Usability tests run the real screens on the JVM (Robolectric), so no emulator is needed.
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "3g"
                System.getenv("SMB_TEST_ADDRESS")?.let { v -> it.environment("SMB_TEST_ADDRESS", v) }
                // Print the full reason for any failure in the build log.
                it.testLogging {
                    events("failed", "skipped")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                    showStackTraces = true
                    showCauses = true
                }
            }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")

    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    // Nov 22, 2026: DASH channels (.mpd) crashed the app without it (AVR-efddbf19, ClassNotFoundException).
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // SAMBA / Windows network shares (SMB 2 and 3) for backups
    implementation("com.google.zxing:core:3.5.3") // QR code for "Report a bug"

    // Usability tests (remote-control navigation and crash hunting)
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
}
