import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    /* AGP 9 compiles Kotlin itself: no Kotlin Android plugin. */
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val appVersion = "0.2.1-firetv7"

/* F-Droid's build, asked for with -Pfdroid: F-Droid updates the app, which
 * then does not look for its releases itself. Without it, the build released
 * on GitHub. */
val fdroid = providers.gradleProperty("fdroid").isPresent

/* The release key, from keystore.properties at the project's root - not in
 * git: storeFile, storePassword, keyAlias, keyPassword. Without it, a
 * release build comes out unsigned. */
val keystore = rootProject.file("keystore.properties").takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }

/* The APKs' and bundles' names: LaserMediaPlayer-0.2.0-release.apk rather
 * than app-release.apk - LaserMediaPlayer-0.2.0-fdroid-release.apk for
 * F-Droid's build. */
base {
    archivesName = "FireDVD-$appVersion" + if (fdroid) "-fdroid" else ""
}

android {
    namespace = "io.github.pierrebog.lasermediaplayer"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.samfox84.firedvd"
        minSdk = 23
        targetSdk = 37
        versionCode = 7
        versionName = appVersion
        /* FireDVD: updates come from the repository's "apk" branch. */
        buildConfigField("boolean", "UPDATE_CHECK", "true")
        /* The ABIs of the libVLC AAR. */
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = rootProject.file(keystore.getProperty("storeFile"))
            storePassword = keystore.getProperty("storePassword")
            keyAlias = keystore.getProperty("keyAlias")
            keyPassword = keystore.getProperty("keyPassword")
        }
    }

    buildTypes {
        /* Installable beside the release: its own package, files and
         * settings, and its own name in the launcher (src/debug/res). */
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    packaging {
        /* libvlc.so is large; keep it compressed in the APK. */
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    /* libVLC 4 built by libvlcjni with laser, liblaser, libdvdcss and
     * libaacs support - see app/libs/README.md. */
    implementation(files("libs/libvlc-release.aar"))
    /* FireDVD: SFTP to the server for "Rip to server". */
    implementation("com.github.mwiede:jsch:0.2.26")
    /* curve25519 and Ed25519 for JSch, which Fire OS lacks. */
    implementation("org.bouncycastle:bcprov-jdk18on:1.80")
    implementation(libs.androidx.annotation)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
