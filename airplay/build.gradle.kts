plugins { id("org.jetbrains.kotlin.jvm") }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    // X25519, Ed25519, ChaCha20-Poly1305 and HKDF, the same on the JVM and on every Android version.
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    testImplementation(kotlin("test-junit"))
}
tasks.test {
    // The live test streams a tone to a real receiver only when one is named.
    environment("AIRPLAY_HOST", System.getenv("AIRPLAY_HOST") ?: "")
    environment("AIRPLAY_CREDENTIALS", System.getenv("AIRPLAY_CREDENTIALS") ?: "")
    testLogging { showStandardStreams = true }
}
