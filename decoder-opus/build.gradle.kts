import java.net.URI
import java.security.MessageDigest

// Media3's Opus extension (androidx/media 1.9.3, libraries/decoder_opus, Apache-2.0), unchanged
// apart from where CMake finds libopus. Decoding Opus in-process instead of through the platform's
// codec service costs a fraction of the CPU while music plays with the screen off.
plugins { id("com.android.library") }

// libopus (BSD-3-Clause), the release tarball checked against xiph's published SHA-256.
val opusVersion = "1.5.2"
val opusSha256 = "65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1"
val opusDir = layout.buildDirectory.dir("libopus/opus-$opusVersion").get().asFile

fun fetchOpus() {
    if (File(opusDir, "CMakeLists.txt").exists()) return
    val tarball = layout.buildDirectory.file("libopus/opus-$opusVersion.tar.gz").get().asFile
    tarball.parentFile.mkdirs()
    // xiph's server sometimes resets the first connection; a couple more tries is enough.
    val url = URI("https://downloads.xiph.org/releases/opus/opus-$opusVersion.tar.gz").toURL()
    for (attempt in 1..3) {
        val fetched = runCatching { url.openStream().use { input -> tarball.outputStream().use { input.copyTo(it) } } }
        if (fetched.isSuccess) break
        if (attempt == 3) throw fetched.exceptionOrNull()!!
        Thread.sleep(1_000L * attempt)
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(tarball.readBytes()).joinToString("") { "%02x".format(it) }
    check(digest == opusSha256) { "libopus $opusVersion checksum mismatch: $digest" }
    copy {
        from(tarTree(resources.gzip(tarball)))
        into(tarball.parentFile)
    }
}

fetchOpus()

android {
    namespace = "androidx.media3.decoder.opus"
    compileSdk = 36
    ndkVersion = "27.0.12077973"
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                targets("opusV2JNI")
                arguments("-DLIBOPUS_DIR=${opusDir.absolutePath}", "-DANDROID_STL=c++_static")
                cFlags("-O3")
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api("androidx.media3:media3-decoder:1.9.3")
    implementation("androidx.media3:media3-exoplayer:1.9.3")
    implementation("androidx.annotation:annotation:1.9.1")
}
