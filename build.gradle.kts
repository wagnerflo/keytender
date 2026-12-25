plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "de.wagnerflo.keytender"
    compileSdk {
        version = release(37)
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/AndroidManifest.xml")
            java.directories.clear()
            java.directories.add("src/java")
            kotlin.directories.clear()
            kotlin.directories.add("src/java")
            res.directories.clear()
            res.directories.add("src/res")
            assets.directories.clear()
            assets.directories.add("src/assets")
            keepRules.directories.clear()
            keepRules.directories.add("src/keepRules")
        }
        getByName("test") {
            java.directories.clear()
            java.directories.add("test/java")
            kotlin.directories.clear()
            kotlin.directories.add("test/java")
        }
    }

    defaultConfig {
        applicationId = "de.wagnerflo.keytender"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        manifestPlaceholders["appLabel"] = "KeyTender"
    }

    buildTypes {
        // Release builds are built and signed by F-Droid; there is no
        // signing config here.
        release {
            // R8: shrinking, optimization, obfuscation, and unused
            // resources removed. The classic switches: the newer
            // optimization block needs an opt-in flag.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "src/keepRules/rules.keep",
            )
        }
        // A separate app next to the release one: own package, name and
        // data. Only one app can hold the credential management role
        // per Android user, so test it in another user (see design.md,
        // "Builds and distribution").
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            manifestPlaceholders["appLabel"] = "KeyTender Debug"
        }
        // The release build (R8) as the debug app, signed with the
        // debug key: to test R8's output on the device.
        create("releaseTest") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-releasetest"
            manifestPlaceholders["appLabel"] = "KeyTender Debug"
            matchingFallbacks += listOf("release")
        }
    }

    // By default AGP adds a list of all dependencies to the APK, for
    // Google Play. The list is encrypted with a public key of Google,
    // so only Google can read it. F-Droid rejects APKs with data that
    // nobody else can check, so leave the list out.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            pickFirsts += "META-INF/LICENSE.md"
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    // Screenshots of the screens from the previews in
    // src/screenshotTest/. Nothing of it ends up in an APK.
    //   record:   ./gradlew updateDebugScreenshotTestDefaultTestSuite
    //   validate: ./gradlew testDebugScreenshotTestDefaultTestSuite
    testOptions {
        screenshotTests.create("screenshotTest") {
            engineVersion = libs.versions.screenshot.get()
            targetVariants.add("debug")
            dependencies {
                implementation(
                    project.dependencies.platform(
                        libs.androidx.compose.bom))
                implementation(libs.androidx.compose.ui.tooling)
                implementation(libs.screenshot.validation.api)
            }
        }
    }
}

// The screenshots F-Droid shows, numbered in the order of the
// previews' names (Screenshot1…, Screenshot2…).
tasks.register<Copy>("copyScreenshots") {
    // Run together with the update task, it copies the new images.
    mustRunAfter("updateDebugScreenshotTestDefaultTestSuite")
    from("src/screenshotTestDefaultDebug/reference") {
        include("**/Screenshot*.png")
    }
    into("fastlane/metadata/android/en-US/images/phoneScreenshots")
    eachFile {
        val number = Regex("""Screenshot(\d+)""")
            .find(name)!!.groupValues[1]
        path = "$number.png"
    }
    includeEmptyDirs = false
}

// releaseTest without a Baseline Profile: for a non-debuggable build
// Android Studio installs the profile along with the APK, and that
// fails in another Android user (INSTALL_BASELINE_PROFILE_FAILED in the
// Private Space). The libraries' profiles only speed up the first
// starts; the real release keeps them.
tasks.configureEach {
    if (name.contains("ReleaseTestArtProfile"))
        enabled = false
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bouncycastle.bcpkix)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
