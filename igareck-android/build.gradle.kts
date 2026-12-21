plugins {
    alias(libs.plugins.android.library)
}

val prepared = rootProject.file(extra["splateIgareckDir"] as String)
require(prepared.resolve("upstream-revision").isFile) {
    "Prepare the Igareck Android sources with scripts/prepare_igareck_android.py"
}

android {
    namespace = "com.igareck.antidpi"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    buildFeatures { aidl = true }
    sourceSets.named("main") {
        java.srcDir(prepared.resolve("java"))
        aidl.setSrcDirs(listOf(prepared.resolve("aidl")))
        res.setSrcDirs(listOf(prepared.resolve("res")))
        assets.setSrcDirs(listOf(prepared.resolve("assets")))
        jniLibs.setSrcDirs(listOf(prepared.resolve("jniLibs")))
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation(libs.junit)
    implementation(fileTree(prepared.resolve("deps")) {
        include("*.jar")
        exclude("annotation-*.jar")
    })
    compileOnly(files(prepared.resolve("deps/annotation-1.3.0.jar")))
}
