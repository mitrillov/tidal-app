import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}
val releaseVersion = rootProject.file("VERSION").readText().trim()
val versionParts = releaseVersion.split('.').map(String::toInt)
require(versionParts.size == 3 && versionParts.all { it in 0..999 })
val noticeAssets = layout.buildDirectory.dir("generated/noticeAssets")
val copyNotices = tasks.register<Sync>("copyNotices") {
    from(rootProject.file("LICENSE"), rootProject.file("docs/licenses/Apache-2.0.txt"))
    into(noticeAssets.map { it.dir("licenses") })
}
val ytDlpVersion = "2026.12.06"
val ytDlpSha256 = "72dc239eb5d7706361f166198753981d5353ef2d44672d0a5034a57ce595b26d"
val ytDlpAsset = layout.buildDirectory.dir("generated/ytDlpAssets")
val fetchYtDlp = tasks.register("fetchYtDlp") {
    val asset = ytDlpAsset.map { it.file("yt-dlp") }
    inputs.property("version", ytDlpVersion)
    inputs.property("sha256", ytDlpSha256)
    outputs.file(asset)
    doLast {
        val url = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$ytDlpVersion/yt-dlp").toURL()
        val bytes = url.openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }.getInputStream().use { it.readNBytes(8_000_001) }
        val checksum = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(checksum == ytDlpSha256) { "The yt-dlp release did not match its pinned SHA-256 checksum." }
        asset.get().asFile.apply { parentFile.mkdirs(); writeBytes(bytes) }
    }
}
android {
    namespace = "io.github.yyan115.opentune"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.yyan115.opentune"
        minSdk = 29
        targetSdk = 36
        versionCode = versionParts[0] * 1_000_000 + versionParts[1] * 1_000 + versionParts[2]
        versionName = releaseVersion
        buildConfigField("String", "YT_DLP_VERSION", "\"$ytDlpVersion\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // A test that stops answering fails after four minutes with its stack, so that it does not hold the whole run until the time limit of the job.
        testInstrumentationRunnerArguments["timeout_msec"] = "240000"
    }
    fun signingValue(name: String) = providers.environmentVariable("OPENTUNE_$name")
    val releaseKeyPath = signingValue("KEYSTORE").orNull
    if (releaseKeyPath != null) signingConfigs.create("release") {
        storeFile = file(releaseKeyPath)
        storePassword = signingValue("STORE_PASSWORD").get()
        keyAlias = signingValue("KEY_ALIAS").getOrElse("opentune")
        keyPassword = signingValue("KEY_PASSWORD").get()
    }
    // A preview app is built like the release app, but it has its own application ID, name and signing key,
    // so that it installs next to the real app and never touches its data.
    val previewKeyPath = signingValue("PREVIEW_KEYSTORE").orNull
    if (previewKeyPath != null) signingConfigs.create("preview") {
        storeFile = file(previewKeyPath)
        storePassword = signingValue("PREVIEW_STORE_PASSWORD").get()
        keyAlias = signingValue("PREVIEW_KEY_ALIAS").getOrElse("preview")
        keyPassword = signingValue("PREVIEW_STORE_PASSWORD").get()
    }
    buildTypes {
        release {
            if (releaseKeyPath != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            // A version with a suffix is never offered as an update, and About shows that this is a preview.
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName(if (previewKeyPath != null) "preview" else "debug")
            matchingFallbacks += "release"
        }
        debug {
            applicationIdSuffix = ".debug"
            // Adds the en-XA and ar-XB test languages, which mark every string that comes from a resource.
            isPseudoLocalesEnabled = true
            // Coverage of the tests slows them down, so it is a switch: ./gradlew -Pcoverage :app:createDebugCoverageReport writes the report to app/build/reports/coverage.
            if (providers.gradleProperty("coverage").isPresent) {
                enableAndroidTestCoverage = true
                enableUnitTestCoverage = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { compose = true; buildConfig = true }
    // Test helpers that the unit tests and the device tests both use live in one folder.
    sourceSets {
        getByName("test").java.srcDir("src/sharedTest/kotlin")
        getByName("androidTest").java.srcDir("src/sharedTest/kotlin")
        // The fake TIDAL of the tests builds its answers from real answers of the service, which the tests of the core module read as well.
        getByName("androidTest").assets.srcDir("../core/src/test/resources/fixtures")
    }
    // The list of languages in the system settings follows the values-xx folders.
    androidResources { generateLocaleConfig = true }
    sourceSets.getByName("main").assets.srcDir(noticeAssets)
    sourceSets.getByName("main").assets.srcDir(ytDlpAsset)
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs.useLegacyPackaging = true
    }
    testOptions { animationsDisabled = true }
    lint { abortOnError = true; checkDependencies = true }
}
tasks.named("preBuild") { dependsOn(copyNotices, fetchYtDlp) }
kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":core"))
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.browser)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.dash)
    implementation(libs.media3.session)
    implementation(libs.media3.hls)
    implementation(libs.media3.ui.compose)
    implementation(libs.media3.datasource)
    implementation(libs.work.runtime)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.work.testing)
    androidTestImplementation(libs.mockwebserver)
    debugImplementation(libs.compose.test.manifest)
    debugImplementation(libs.compose.tooling)
}
