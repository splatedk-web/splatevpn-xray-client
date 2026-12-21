import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Explicit A/B build for diagnosing a native-core regression.
val diagnosticXrayDir = providers.gradleProperty("splateXrayDir").orNull
val igareckBuiltIn = rootProject.findProject(":igareck-android") != null
val diagnosticXrayVersion = providers.gradleProperty("splateXrayVersion").orNull
require((diagnosticXrayDir == null) == (diagnosticXrayVersion == null)) {
    "splateXrayDir and splateXrayVersion must be supplied together"
}

android {
    namespace = "com.danieldk.splatevpn"
    compileSdk = 35
    testBuildType = providers.gradleProperty("splateTestBuildType").orElse("debug").get().also {
        require(it in setOf("debug", "release")) { "splateTestBuildType must be debug or release" }
    }

    defaultConfig {
        applicationId = "com.danieldk.splatevpn"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = if (diagnosticXrayDir == null) "1.3.5" else "1.3.5-core-compare"
        buildConfigField("String", "XRAY_VERSION", "\"${diagnosticXrayVersion ?: "26.11.9"}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    if (igareckBuiltIn) sourceSets.getByName("androidTest").java.srcDir("../igareck-android/src/androidTest/java")
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
    if (diagnosticXrayDir != null) {
        val coreDir = file(diagnosticXrayDir)
        listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64").forEach { abi ->
            listOf("libxray.so", "libsplatetun.so", "libmihomo.so", "libnaive.so").forEach { library ->
                require(coreDir.resolve("$abi/$library").isFile) { "Missing diagnostic native library: $abi/$library" }
            }
        }
        sourceSets.getByName("main").jniLibs.setSrcDirs(listOf(coreDir))
    }

    val signingProps = Properties().apply {
        val localPropsFile = rootProject.file("local.properties")
        if (localPropsFile.isFile) {
            localPropsFile.inputStream().use { load(it) }
        }
    }
    fun resolveSigningValue(propKey: String, envKey: String): String? =
        providers.gradleProperty(propKey).orNull?.takeIf { it.isNotBlank() }
            ?: signingProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
            ?: providers.environmentVariable(envKey).orNull?.takeIf { it.isNotBlank() }

    val releaseStoreFile = resolveSigningValue("splate.signing.storeFile", "SPLATE_STORE_FILE")
    val releaseStorePassword = resolveSigningValue("splate.signing.storePassword", "SPLATE_STORE_PASSWORD")
    val releaseKeyAlias = resolveSigningValue("splate.signing.keyAlias", "SPLATE_KEY_ALIAS")
    val releaseKeyPassword = resolveSigningValue("splate.signing.keyPassword", "SPLATE_KEY_PASSWORD")
    val hasReleaseSigning = releaseStoreFile != null &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword

                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "IGARECK_BUILT_IN", igareckBuiltIn.toString())
        }
        release {
            buildConfigField("boolean", "IGARECK_BUILT_IN", igareckBuiltIn.toString())
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    bundle { language { enableSplit = false } }
    packaging {
        jniLibs {
            // HEV runs through JNI. Its standalone PIE executable is not a shared
            // library and must not be scanned as one by Android's page-size checker.
            excludes.add("**/libhevsockstun.so")
            useLegacyPackaging = true
            // Preserve Go/executable ELF sections from llvm-strip --strip-unneeded in release builds.
            keepDebugSymbols.addAll(listOf("**/libxray.so", "**/libmihomo.so", "**/libnaive.so", "**/libamneziawg.so", "**/libgojni.so", "**/libtor.so"))
        }
    }

    applicationVariants.all {
        val variant = this
        outputs.all {
            val output = this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val abi = output?.getFilter("ABI") ?: "universal"
            output?.outputFileName = "SplateVPN-${variant.versionName}-$abi.apk"
        }
    }
}

dependencies {
    if (igareckBuiltIn) {
        implementation(project(":igareck-android"))
    }
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // Navigation Compose
    implementation(libs.androidx.navigation.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Gson
    implementation(libs.gson)
    implementation("com.google.mlkit:translate:17.0.3")

    // WorkManager
    implementation(libs.androidx.work.runtime.ktx)

    // Offline QR scanner (no Play Services required).
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Embedded Tor and pluggable transports; all processing stays in this app.
    implementation(project(":tor-android"))
    implementation("com.netzarchitekten:IPtProxy:5.7.0")
    implementation("com.google.re2j:re2j:1.8")

    // QR Code Generator (ZXing Core)
    implementation(libs.zxing.core)

    // OkHttp for robust HTTP/HTTPS redirects and subscription downloading
    implementation(libs.okhttp)
    // Proxy override is confined to the separate SmartDNS verification process.
    implementation("androidx.webkit:webkit:1.12.1")

    testImplementation(libs.junit)
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

// Keep versioned schemas for migration validation and release review.
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Shipping without the prepared module must fail explicitly instead of hiding Anti-DPI in release.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        check(igareckBuiltIn) { "Release requires built-in Anti-DPI. Run scripts/prepare_igareck_android.py and configure splateIgareckDir." }
    }
}
