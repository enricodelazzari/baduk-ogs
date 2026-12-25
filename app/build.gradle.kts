plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release workflow sets these; see README.md.
val releaseVersion: String? = providers.environmentVariable("RELEASE_VERSION").orNull?.ifEmpty { null }
val releaseCode: String? = providers.environmentVariable("RELEASE_CODE").orNull?.ifEmpty { null }
val keystore: String? = providers.environmentVariable("ANDROID_KEYSTORE").orNull
val keystorePassword: String? = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull

android {
    namespace = "baduk.ogs"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.enricodelazzari.baduk.ogs"
        minSdk = 26
        targetSdk = 36
        versionCode = releaseCode?.toInt() ?: 5
        versionName = releaseVersion ?: "0.5"
        // It is public, not a secret; see README.md.
        val ogsClientId = providers.gradleProperty("ogsClientId").getOrElse("")
        buildConfigField("String", "OGS_CLIENT_ID", "\"$ogsClientId\"")
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = keystorePassword
                keyAlias = "baduk"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            // Without the real key the app can still be tried, but not updated.
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }

    // Lets the user choose the language in the settings of the phone, from Android 13.
    androidResources.generateLocaleConfig = true

    // A list that OkHttp only needs for cookies, which are not used here.
    androidResources.ignoreAssetsPatterns += "!PublicSuffixDatabase.list"

    buildFeatures {
        aidl = true
        buildConfig = true
        compose = true
    }

    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.okhttp)

    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.robolectric)
}
