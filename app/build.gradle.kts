plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.protobuf") version "0.9.4"
}

// CI versioning and signing (see docs/apk-signing.md). The distribution
// workflow (dist-apk.yml, main only) restores these from repository
// secrets; when present, the build uses one stable signing key and the
// distribution versionCode, so its APK can update an existing install.
// Verification builds (verify.yml, including pull requests) never
// receive them: they keep the pinned development versionCode and the
// standard per-machine Android debug key — which is exactly why APKs
// signed with a runner-generated debug key can never update each other:
// each ephemeral runner generates a different one.
val ciVersionCode = System.getenv("TITAN_VERSION_CODE")?.toIntOrNull()
val ciKeystoreFile = System.getenv("TITAN_KEYSTORE_FILE")
android {
    namespace = "dev.utmity.titanime"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.utmity.titanime"
        minSdk = 28
        targetSdk = 35
        versionCode = ciVersionCode ?: 2
        versionName = "0.1.1-pr2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["imeAppLabel"] = "Titan IME"
        manifestPlaceholders["imeSettingsLabel"] = "Titan IME 設定"

    }
    if (ciKeystoreFile != null) {
        signingConfigs {
            create("ci") {
                storeFile = file(ciKeystoreFile)
                storePassword = System.getenv("TITAN_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("TITAN_KEY_ALIAS")
                keyPassword = System.getenv("TITAN_KEY_PASSWORD")
                if (ciKeystoreFile.endsWith(".p12", ignoreCase = true) ||
                    ciKeystoreFile.endsWith(".pfx", ignoreCase = true)) {
                    storeType = "PKCS12"
                }
            }
        }
    }
    buildTypes {
        if (ciKeystoreFile != null) {
            val ciSigning = signingConfigs.getByName("ci")
            getByName("debug") { signingConfig = ciSigning }
            getByName("release") { signingConfig = ciSigning }
        }
        // A separate package avoids replacing a differently signed installed IME.
        // Preview has independent settings/dictionary data, and can be removed safely.
        // It inherits the debug build type, so it shares the CI signer too.
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            manifestPlaceholders["imeAppLabel"] = "Titan IME Preview"
            manifestPlaceholders["imeSettingsLabel"] = "Titan IME Preview 設定"
        }
    }
    // Exercise the experimental input table in instrumentation, without
    // installing or configuring the production IME.
    testBuildType = providers.gradleProperty("androidTestBuildType").getOrElse("debug")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("androidx.autofill:autofill:1.1.0")
    implementation("com.google.protobuf:protobuf-javalite:4.34.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("junit:junit:4.13.2")
}
protobuf {
    protoc { artifact = "com.google.protobuf:protoc:4.34.1" }
    generateProtoTasks {
        all().configureEach {
            builtins { maybeCreate("java").option("lite") }
        }
    }
}
val verifyMozcAssets by tasks.registering {
    doLast {
        for (path in listOf("src/main/jniLibs/arm64-v8a/libmozc.so", "src/main/jniLibs/arm64-v8a/libhaas_android.so", "src/main/assets/mozc.data")) {
            check(file(path).isFile) { "Missing $path. Build Mozc (scripts/import-mozc.ps1) and the Haas engine (native/haas/build_android_native.py) first." }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyMozcAssets) }
