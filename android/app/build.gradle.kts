import java.util.Date
import java.util.Locale
import java.util.Properties
import java.text.SimpleDateFormat

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.macdroid"
    compileSdk = 34
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.macdroid"
        minSdk = 26
        targetSdk = 34
        versionCode = 510
        versionName = "5.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val signingProps = Properties().apply {
        val candidates = listOfNotNull(
            System.getenv("DEXOLINK_KEYSTORE_PROPERTIES")?.takeIf { it.isNotBlank() }?.let { file(it) },
            file("${System.getProperty("user.home")}/.dexolink/signing/keystore.properties"),
            rootProject.file("keystore.properties")
        )
        candidates.firstOrNull { it.exists() }?.inputStream()?.use { load(it) }
    }
    fun signingValue(key: String, env: String): String? =
        System.getenv(env)?.takeIf { it.isNotBlank() } ?: signingProps.getProperty(key)?.takeIf { it.isNotBlank() }

    val releaseStorePath = signingValue("storeFile", "DEXOLINK_KEYSTORE_PATH")
    val releaseStoreFile = releaseStorePath?.let { path ->
        val direct = file(path)
        if (direct.isAbsolute && direct.exists()) direct else rootProject.file(path).takeIf { it.exists() }
    }
    val releaseStorePassword = signingValue("storePassword", "DEXOLINK_KEYSTORE_PASSWORD")
    val releaseKeyAlias = signingValue("keyAlias", "DEXOLINK_KEY_ALIAS")
    val releaseKeyPassword = signingValue("keyPassword", "DEXOLINK_KEY_PASSWORD")
    val hasReleaseSigning = releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            } else {
                logger.warn("DexoLink: no release signing configured (keystore.properties or DEXOLINK_KEYSTORE_* env). Release APK will be signed with the debug key and Play Protect will flag it.")
                val debugKeystore = getByName("debug")
                storeFile = debugKeystore.storeFile
                storePassword = debugKeystore.storePassword
                keyAlias = debugKeystore.keyAlias
                keyPassword = debugKeystore.keyPassword
            }
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("standard") {
            dimension = "edition"
            isDefault = true
        }
        create("full") {
            dimension = "edition"
            versionNameSuffix = "-full"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.1"
    }
    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.version",
                "/META-INF/DEPENDENCIES",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*"
            )
        }
    }

    sourceSets["main"].java.srcDir(layout.buildDirectory.dir("generated/dexoBuildInfo"))

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("androidx.activity:activity-compose:1.8.0")
    implementation(platform("androidx.compose:compose-bom:2023.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2023.08.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

val generateDexoBuildConfig by tasks.registering {
    val versionName = android.defaultConfig.versionName ?: "0.0.0"
    val versionCode = android.defaultConfig.versionCode ?: 0
    val outDir = layout.buildDirectory.dir("generated/dexoBuildInfo/com/macdroid")
    inputs.property("versionName", versionName)
    inputs.property("versionCode", versionCode)
    outputs.dir(outDir)
    outputs.upToDateWhen { false }
    doLast {
        val now = Date()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val time = SimpleDateFormat("HH:mm:ss z", Locale.US).format(now)
        val stamp = SimpleDateFormat("MMM d, yyyy 'at' HH:mm:ss z", Locale.US).format(now)
        val file = outDir.get().file("DexoBuildConfig.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            |package com.macdroid
            |
            |object DexoBuildConfig {
            |    const val VERSION_NAME = "$versionName"
            |    const val VERSION_CODE = $versionCode
            |    const val BUILD_DATE = "$date"
            |    const val BUILD_TIME = "$time"
            |    const val BUILD_TIMESTAMP = "$stamp"
            |}
            |""".trimMargin()
        )
    }
}

tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    dependsOn(generateDexoBuildConfig)
}
