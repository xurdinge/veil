import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val geckoVersion = "161.0.20261130185826"
val storageProbe = providers.gradleProperty("siteStorageProbe").orNull == "true"
val storageSources = listOf("app/src/main/java/app/veil/core/SiteStorage.kt","app/src/main/java/app/veil/core/Engine.kt",
    "app/src/main/java/app/veil/core/LoginSites.kt","app/src/main/assets/extensions/veil/background.js",
    "app/src/main/assets/extensions/veil/site-data/api.js","app/src/main/assets/extensions/veil/site-data/schema.json",
    "app/src/androidTest/java/app/veil/browser/CookiePolicyTest.kt")
val storageDigest = MessageDigest.getInstance("SHA-256").apply {
    storageSources.forEach { source ->
        update(source.toByteArray()); update(0.toByte())
        update(rootProject.file(source).readText().replace("\r\n","\n").toByteArray())
    }
}.digest().joinToString("") { "%02x".format(it) }

android {
    namespace = "app.veil"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.veil"
        minSdk = 26
        testInstrumentationRunner = "app.veil.VeilTestRunner"
        targetSdk = 36
        versionCode = 24
        versionName = "1.3.2"
        buildConfigField("String", "UPDATE_REPOSITORY", "\"xurdinge/veil\"")
        buildConfigField("String", "GECKO_VERSION", "\"$geckoVersion\"")
        buildConfigField("String", "STORAGE_CONTRACT_SHA256", "\"$storageDigest\"")
        // Only arm64 is shipped: GeckoView carries ~60 MB of native code per ABI.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        debug {
            // Debug builds also run on the x86_64 emulator used for automated checks.
            ndk { abiFilters += "x86_64" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal-use build: signed with the local debug key. Replace before distributing.
            signingConfig = signingConfigs.getByName("debug")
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

    // Every supported UI language must remain available without a Play language download.
    bundle { language { enableSplit = false } }

    androidResources {
        // uBO ships WebAssembly modules; keep them stored as-is.
        noCompress += listOf("wasm")
        // The default pattern drops directories starting with "_", which removes uBO's _locales.
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    packaging {
        resources.merges += listOf("META-INF/DEPENDENCIES","META-INF/LICENSE*","META-INF/NOTICE*")
        resources.excludes += listOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        // Compress native code in the APK: libxul alone is ~150 MB uncompressed.
        jniLibs.useLegacyPackaging = true
        // Crash-reporter binaries (~4 MB compressed). Veil never enables Gecko's crash reporter,
        // and the service that would load them is removed in AndroidManifest.xml.
        jniLibs.excludes += listOf("**/libcrashhelper.so", "**/libcrashtools.so")
    }
}

val updateFixtures = layout.buildDirectory.dir("generated/update-fixtures")
val verifySiteStorageContract by tasks.registering(Exec::class) {
    commandLine("python",rootProject.file("tools/check_site_storage_contract.py"))
    onlyIf { !storageProbe }
}
val verifyUboNativeBridge by tasks.registering(Exec::class) {
    commandLine("python",rootProject.file("tools/build_ublock.py"),"--check")
}
tasks.named("preBuild") { dependsOn(verifySiteStorageContract,verifyUboNativeBridge) }
// The escape hatch exists solely to build the debug APK used by the emulator probe.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst { check(!storageProbe) { "Release builds require a verified Gecko storage contract." } }
}
android.sourceSets.getByName("androidTest").assets.srcDir(updateFixtures.get().asFile)
val generateUpdateFixtures by tasks.registering(Exec::class) {
    dependsOn("validateSigningDebug")
    val signer = android.signingConfigs.getByName("debug").storeFile!!
    inputs.file(rootProject.file("tools/generate_update_fixtures.py"))
    inputs.file(project.file("build.gradle.kts"))
    inputs.file(signer)
    outputs.dir(updateFixtures)
    commandLine("python",rootProject.file("tools/generate_update_fixtures.py"),"--sdk",androidComponents.sdkComponents.sdkDirectory.get().asFile,
        "--keystore",signer,"--output",updateFixtures.get().asFile)
}
// Every task that reads the androidTest assets needs the fixtures first, lint included.
tasks.matching { it.name == "mergeDebugAndroidTestAssets" || (it.name.contains("DebugAndroidTest") && it.name.contains("lint", ignoreCase = true)) }
    .configureEach { dependsOn(generateUpdateFixtures) }

dependencies {
    // Pure Java BT engine with an application-owned encrypted Storage backend.
    implementation("com.github.atomashpolskiy:bt-core:1.10") { exclude(group = "com.google.inject",module = "guice"); exclude(group = "com.google.guava",module = "guava") }
    implementation("com.github.atomashpolskiy:bt-dht:1.10") { exclude(group = "com.google.inject",module = "guice"); exclude(group = "com.google.guava",module = "guava") }
    implementation("com.google.inject:guice:4.2.3:no_aop") { exclude(group = "com.google.guava",module = "guava") }
    implementation("com.google.guava:guava:33.4.8-android")
    implementation("org.slf4j:slf4j-nop:1.7.36")
    implementation("org.mozilla.geckoview:geckoview:$geckoVersion")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.core:core-ktx:1.19.1")

    // Offline QR recognition; no model downloads, services or telemetry.
    implementation("io.github.zxing-cpp:android:3.1.1")
    // Offline OCR. Models are bundled; camera frames never leave the device.
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    // Encoding only; R8 removes the Java decoders and unused barcode formats.
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")

    // Argon2id for the private-space key derivation (pure Java, no native code).
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
}
