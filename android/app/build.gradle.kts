plugins {
    id("com.android.application")
}

// CI sets this from the tag: v1.2.3 becomes 1.2.3.
val appVersion = System.getenv("PINGTHROUGH_VERSION")?.removePrefix("v")
    ?.takeIf { Regex("""\d+\.\d+\.\d+""").matches(it) } ?: "0.1.0"
val keystore: String? = System.getenv("PINGTHROUGH_KEYSTORE")?.takeIf { it.isNotEmpty() }

android {
    namespace = "io.github.wicolian.pingthrough"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.wicolian.pingthrough"
        minSdk = 26
        // Do not raise this to 37. Android 17 keeps sign-in texts from apps that target 37 for three hours.
        // https://developer.android.com/about/versions/17/behavior-changes-17
        targetSdk = 36
        versionName = appVersion
        versionCode = appVersion.split(".").fold(0) { sum, part -> sum * 1000 + part.toInt() }
    }

    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("PINGTHROUGH_KEYSTORE_PASSWORD")
            keyAlias = "pingthrough"
            keyPassword = System.getenv("PINGTHROUGH_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            // Not shrunk or obfuscated, so anyone can compare the app with this source.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }
    lint {
        // The target is 36 on purpose, see above.
        disable += setOf("OldTargetApi", "GradleDependency")
    }
}

dependencies {
    // Reads QR codes, offline. Apache License 2.0, no dependencies of its own.
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
    // The JSON classes of Android are empty in unit tests.
    testImplementation("org.json:json:20240303")
}
