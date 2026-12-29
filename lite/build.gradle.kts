import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}


// Build the same UI, vault, media player and encrypted download pipeline with a different engine.
val main = rootProject.file("app/src/main")
val shared = layout.buildDirectory.dir("generated/shared")
val shareSources = tasks.register<Sync>("shareSources") {
    into(shared)
    from(rootProject.file("app/src/androidTest/assets")) {
        into("testAssets")
        include("download/ts/**","download/dash/**")
    }
    if (providers.gradleProperty("liteModelFixture").orNull == "true") {
        from(rootProject.file("build/scan-translation/model-fixture")) { into("testAssets/translation") }
    }
    from(main.resolve("java")) {
        into("java")
        exclude(listOf("browser/Browser","browser/Tab","browser/Platform","browser/VeilGeckoView","browser/Permissions",
            "browser/Prompts","browser/ErrorPage","browser/PageTranslations","core/Engine","core/DnsPolicy",
            "core/ConnectionPolicy","adblock/UboBridge","adblock/UboConfig","download/Fetcher","download/links/SharePage",
            "ui/UboPanel","scan/OfflineTextTranslation").map { "app/veil/$it.kt" })
    }
    from(main.resolve("assets")) {
        into("assets")
        exclude("extensions/ublock/**","extensions/veil/**","extensions/scan-translation/**","extensions/share-parser/**","site-storage-contract.json")
    }
    from(main.resolve("assets")) {
        into("assets")
        include("extensions/ublock/assets/**","extensions/ublock/LICENSE*","extensions/veil/Readability*",
            "extensions/veil/LICENSE*","extensions/veil/reader.js","extensions/veil/search-paging.js",
            "extensions/veil/scan-image.js","extensions/veil/content.js","extensions/veil/identity.js")
    }
}
android {
    namespace = "app.veil"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "app.veil.lite"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "0.1.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String","UPDATE_REPOSITORY","\"xurdinge/veil\"")
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main") {
        manifest.srcFile(main.resolve("AndroidManifest.xml"))
        java.srcDir(shared.get().dir("java").asFile)
        kotlin.srcDir(shared.get().dir("java").asFile)
        res.srcDir(main.resolve("res"))
        assets.srcDir(shared.get().dir("assets").asFile)
    }
    sourceSets.getByName("androidTest").assets.srcDir(shared.get().dir("testAssets").asFile)
    buildTypes {
        debug { ndk { abiFilters += "x86_64" } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),rootProject.file("app/proguard-rules.pro"),"proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    for (variant in listOf("debug","release")) sourceSets.getByName(variant).res.srcDir("src/brand/res")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources.merges += listOf("META-INF/DEPENDENCIES","META-INF/LICENSE*","META-INF/NOTICE*")
        resources.excludes += listOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        jniLibs.useLegacyPackaging = true
    }
}
tasks.named("preBuild") { dependsOn(shareSources) }

dependencies {
    implementation("androidx.collection:collection-ktx:1.7.0")
    // Pure Java BT engine with an application-owned encrypted Storage backend.
    implementation("com.github.atomashpolskiy:bt-core:1.10") { exclude(group = "com.google.inject",module = "guice"); exclude(group = "com.google.guava",module = "guava") }
    implementation("com.github.atomashpolskiy:bt-dht:1.10") { exclude(group = "com.google.inject",module = "guice"); exclude(group = "com.google.guava",module = "guava") }
    implementation("com.google.inject:guice:4.2.3:no_aop") { exclude(group = "com.google.guava",module = "guava") }
    implementation("com.google.guava:guava:33.4.8-android")
    implementation("org.slf4j:slf4j-nop:1.7.36")
    val localWebKit = rootProject.file("build/webkit-1.15.0.aar")
    if (gradle.startParameter.isOffline && localWebKit.exists()) {
        val digest = MessageDigest.getInstance("SHA-256").digest(localWebKit.readBytes()).joinToString("") { "%02x".format(it) }
        check(digest == "241c90aac937b6562592976da5cc73100538bf255000f490ed37296da1773960")
        implementation(files(localWebKit))
    } else implementation("androidx.webkit:webkit:1.15.0")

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
    // Offline OCR. Models are installed on demand; camera frames never leave the device.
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

