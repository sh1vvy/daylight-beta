import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("androidx.baselineprofile")
}
/** An Android OAuth client id from [read], checked for its shape; blank when there's none. */
fun googleClient(name: String, read: (String) -> String): String =
    read(name).also { require(it.isEmpty() || it.matches(Regex("[A-Za-z0-9._-]+\\.apps\\.googleusercontent\\.com"))) { "$name has unexpected characters" } }

android {
    namespace = "com.sh1vvy.daylight.next"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.sh1vvy.daylight.next"
        minSdk = 26
        targetSdk = 36
        // Phones (64- and 32-bit ARM; many budget phones run a 32-bit system) and the x86_64
        // emulator. 32-bit x86 is only old emulators.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        // Published builds (tools/publish-keepsake.sh) pass a versionCode that only ever goes up and
        // a versionName with the publish number; everything else stays at the base version.
        versionCode = providers.gradleProperty("daylightVersionCode").orNull?.toInt() ?: 5
        versionName = providers.gradleProperty("daylightVersionName").orNull ?: "0.1.0-beta.2"
        // No keys to Daylight's own accounts ship in the app: Gemini, ElevenLabs, the Last.fm secret
        // and Daylight FM's server live behind the gate (fm/src/gate.js), which only lets in this
        // app, signed by our key, on a locked phone. local.properties holds what the server needs.
        val localLines = rootProject.file("local.properties").takeIf { it.exists() }?.readLines().orEmpty()
        fun secret(name: String) =
            (localLines.firstOrNull { it.trim().startsWith("$name=") }?.substringAfter("=")
                ?: providers.environmentVariable(name).getOrElse("")).trim()
        // Google's own sign-in (likes only) and Drive backup, from an Android OAuth client registered for
        // this package and the key the build is signed with. Without one, both stay hidden.
        //   DAYLIGHT_GOOGLE_ANDROID_CLIENT_ID=...          (debug and preview, this Mac's key)
        //   DAYLIGHT_RELEASE_GOOGLE_ANDROID_CLIENT_ID=...  (the release key)
        googleClient("DAYLIGHT_GOOGLE_ANDROID_CLIENT_ID", ::secret).let { buildConfigField("String", "GOOGLE_ANDROID_CLIENT_ID", "\"$it\"") }
        manifestPlaceholders["appLabel"] = if (project.hasProperty("keepsake")) "Daylight Next" else "Daylight Beta"
        buildConfigField("String", "GEMINI_MODEL", "\"${secret("DAYLIGHT_GEMINI_MODEL").ifEmpty { "gemini-3.5-flash-lite" }}\"")
        //   DAYLIGHT_ELEVENLABS_VOICE=... (optional, a voice id)
        buildConfigField("String", "ELEVENLABS_VOICE", "\"${secret("DAYLIGHT_ELEVENLABS_VOICE")}\"")
        // Last.fm sign-in, history and scrobbling, from an API account at last.fm/api/account/create
        // (no callback URL needed). Without the key, Last.fm stays hidden.
        //   DAYLIGHT_LASTFM_KEY=...   (DAYLIGHT_LASTFM_SECRET goes to the server as LASTFM_SECRET)
        // The API key is public (it names the app); the secret signs requests and stays on the server.
        val lastFmKey = secret("DAYLIGHT_LASTFM_KEY")
        require(lastFmKey.matches(Regex("[A-Fa-f0-9]*"))) { "DAYLIGHT_LASTFM_KEY has unexpected characters" }
        buildConfigField("String", "LASTFM_KEY", "\"$lastFmKey\"")
        // Spotify sign-in (PKCE, no secret) for importing your own Spotify playlists in full, from an
        // app at developer.spotify.com with redirect URI daylight://spotify-callback and the Web
        // API enabled. Development Mode needs the owner's Premium and allows 5 users. Without it,
        // pasted links still import (the first 100 songs).
        //   DAYLIGHT_SPOTIFY_CLIENT_ID=...
        val spotifyClient = secret("DAYLIGHT_SPOTIFY_CLIENT_ID")
        require(spotifyClient.matches(Regex("[A-Fa-f0-9]*"))) { "DAYLIGHT_SPOTIFY_CLIENT_ID has unexpected characters" }
        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"$spotifyClient\"")
        // Daylight's own test and private builds have a larger daily share of the hosts' voices. The
        // server decides by the signing key (fm/src/limits.js); this only keeps the app in step.
        buildConfigField("boolean", "FAMILY_BUILD", "false")
        buildConfigField("String", "UPDATE_CHANNEL", "\"\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Keepsake builds (-Pkeepsake) are signed with their own release key, kept outside the repo
    // (path and password in local.properties). Losing it means uninstalling to update.
    val keepsake = project.hasProperty("keepsake")
    val localProps = rootProject.file("local.properties").takeIf { it.exists() }
        ?.readLines().orEmpty().mapNotNull { line -> line.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
        .toMap()
    val keepsakeStore = localProps["DAYLIGHT_KEEPSAKE_STORE"]?.let(::file)?.takeIf { keepsake && it.exists() }
    if (keepsakeStore != null) {
        signingConfigs.create("keepsake") {
            storeFile = keepsakeStore
            storePassword = localProps.getValue("DAYLIGHT_KEEPSAKE_STORE_PASSWORD")
            keyAlias = localProps["DAYLIGHT_KEEPSAKE_KEY_ALIAS"] ?: "keepsake"
            keyPassword = localProps["DAYLIGHT_KEEPSAKE_KEY_PASSWORD"] ?: storePassword
        }
    }
    // Public releases, signed with Daylight's release key (path and password in local.properties, the
    // key kept outside the repo). Without it, assembleRelease makes an unsigned APK.
    val releaseStore = localProps["DAYLIGHT_RELEASE_STORE"]?.let(::file)?.takeIf { it.exists() }
    if (releaseStore != null) {
        signingConfigs.create("daylight") {
            storeFile = releaseStore
            storePassword = localProps.getValue("DAYLIGHT_RELEASE_STORE_PASSWORD")
            keyAlias = localProps["DAYLIGHT_RELEASE_KEY_ALIAS"] ?: "daylight"
            keyPassword = localProps["DAYLIGHT_RELEASE_KEY_PASSWORD"] ?: storePassword
        }
    }
    buildTypes {
        debug {
            if (project.hasProperty("firstRun")) applicationIdSuffix = ".firstrun"
            buildConfigField("boolean", "FAMILY_BUILD", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStore != null) {
                signingConfig = signingConfigs.getByName("daylight")
                // Only a build signed with the release key can take the public updates.
                buildConfigField("String", "UPDATE_CHANNEL", "\"public\"")
            }
            googleClient("DAYLIGHT_RELEASE_GOOGLE_ANDROID_CLIENT_ID") { localProps[it].orEmpty() }.let { buildConfigField("String", "GOOGLE_ANDROID_CLIENT_ID", "\"$it\"") }
            // -PsideBySide: the same build under another name, to try beside the one on a phone.
            if (project.hasProperty("sideBySide")) applicationIdSuffix = ".check"
        }
        create("preview") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName(if (keepsakeStore != null) "keepsake" else "debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "FAMILY_BUILD", "true")
            googleClient("DAYLIGHT_GOOGLE_ANDROID_CLIENT_ID") { localProps[it].orEmpty() }.let { buildConfigField("String", "GOOGLE_ANDROID_CLIENT_ID", "\"$it\"") }
            // Only the keepsake preview, signed with its key, takes its updates (updates/UpdateFeed.kt).
            buildConfigField("String", "UPDATE_CHANNEL", if (keepsakeStore != null) "\"keepsake\"" else "\"\"")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
    // A private build for one person (-Pkeepsake): adds app/keepsake, a theme and its art (see
    // design/Keepsake.kt). Every other build compiles src/keepless instead and carries none of it.
    sourceSets["main"].java.srcDir(if (project.hasProperty("keepsake")) "keepsake/java" else "src/keepless/java")
    if (project.hasProperty("keepsake")) sourceSets["main"].res.srcDir("keepsake/res")
    if (project.hasProperty("keepsake")) sourceSets["test"].java.srcDir("keepsake/test")
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
}
// Our own baseline profile, generated on a signed-in phone by :baselineprofile and checked in under
// src/main/generated/baselineProfiles so release and preview both ship it:
//   ./gradlew :app:generateBaselineProfile -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true
// (the flag keeps Gradle from uninstalling the app, and with it the account, after the run).
baselineProfile {
    mergeIntoMain = true
    automaticGenerationDuringBuild = false
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(project(":library-core"))
    implementation(project(":provider-youtube"))
    implementation(project(":lyrics"))
    implementation(project(":airplay"))
    implementation(project(":addons"))
    implementation(project(":decoder-opus"))
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    // Installs the baseline profile on sideloads and updates outside Play (Apache-2.0).
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    baselineProfile(project(":baselineprofile"))
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.media3:media3-exoplayer:1.9.3")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.3")
    implementation("androidx.media3:media3-session:1.9.3")
    // Chromecast: Media3's Cast player on Google's Cast framework.
    implementation("androidx.media3:media3-cast:1.9.3")
    implementation("androidx.media3:media3-datasource:1.9.3")
    implementation("androidx.media3:media3-database:1.9.3")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("dev.chrisbanes.haze:haze:1.7.2")
    // Daylight FM's host voice: Phonon 31m (Apache-2.0) on the phone through xn-ptts (libptts_ffi.so
    // via JNA).
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation("org.apache.commons:commons-compress:1.28.0")
    // Custom Tabs: Last.fm sign-in in the user's browser, inside Daylight's task (Apache-2.0).
    implementation("androidx.browser:browser:1.8.0")
    // WorkManager: Last.fm scrobbles and the history import while Daylight is off screen (Apache-2.0).
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // Lottie: plays the Meteocons time-of-day animations on Replay (Apache-2.0).
    implementation("com.airbnb.android:lottie-compose:6.6.6")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    // OkHttp: Jam's live WebSocket (Apache-2.0). Same version Coil already brings in.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation(kotlin("test-junit"))
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    // The real org.json for unit tests (Android's own is a stub off-device).
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.08.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // Composable-level sections in system traces of the optimized local build (frame timing work).
    "previewImplementation"("androidx.compose.runtime:runtime-tracing")
    "previewImplementation"("androidx.tracing:tracing-perfetto:1.0.0")
    "previewImplementation"("androidx.tracing:tracing-perfetto-binary:1.0.0")
}
