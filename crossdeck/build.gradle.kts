// :crossdeck library module — the published artefact.
//
// Floor: minSdk 21 (Android 5.0). Lower would require avoiding
// coroutines/Flow, which would gut the actor-equivalent model.
// 21+ is now ~99% of active devices; the cut is fine.
//
// One runtime dep: kotlinx-coroutines. Android idiom — every modern
// Android library uses it (including AndroidX). HTTP goes through
// java.net.HttpURLConnection (zero-dep, on the platform); JSON
// through org.json (also on the platform). No OkHttp / Moshi /
// kotlinx-serialization — consumers don't inherit our version pin.

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Maven Central coordinate: com.cross-deck:crossdeck:<version>.
// `com.cross-deck` is the reverse-DNS of cross-deck.com — the
// namespace Central verifies by DNS TXT record. The Kotlin package
// stays `com.crossdeck` (a hyphen is not legal in a package name).
//
// The version literal below is the ONE Gradle-side copy; it must stay
// in lockstep with Sdk.VERSION (Sdk.kt). `verifySdkVersion` fails the
// build on drift, and the monorepo's scripts/sync-sdk-versions.mjs +
// sdks/android/scripts/emit-contracts.mjs parse this exact line.
group = "com.cross-deck"
version = "2.0.2"

android {
    namespace = "com.crossdeck"
    compileSdk = 34

    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-opt-in=kotlin.RequiresOptIn")
    }

    buildFeatures {
        // No view binding / data binding / compose — we're a
        // headless analytics library. The optional Compose helpers
        // live in the separate :crossdeck-compose module.
        buildConfig = false
    }

    testOptions {
        // Pure JVM unit tests — no need for Robolectric for the
        // bulk of bank-grade behaviour coverage. The few Android
        // framework dependencies (SharedPreferences, Context) are
        // hidden behind interfaces we test with fakes.
        unitTests.isReturnDefaultValues = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

// Strict-API forces every public declaration to state its
// visibility explicitly — no accidental `public class Foo` slipping
// in. Mirrors the Swift SDK's strict-concurrency stance.
// Applied to main sources only (`kotlin { explicitApi() }`
// skips test source sets — a raw -Xexplicit-api=strict compiler flag
// would also apply to tests and reject every `class FooTest`).
kotlin {
    explicitApi()
}

dependencies {
    // The single runtime dependency. AndroidX libs (lifecycle-process)
    // bring kotlinx-coroutines along anyway; declaring it explicitly
    // pins the version the SDK is tested against.
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // AndroidX lifecycle — auto-flush on app-background. Two tiny
    // jars; same dependency RN's autolinking pulls implicitly on
    // an RN host app.
    implementation("androidx.lifecycle:lifecycle-process:2.7.0")
    implementation("androidx.lifecycle:lifecycle-common:2.7.0")

    // Test surface — pure-JVM unit tests, no Android framework.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    // org.json ships inside android.jar only as method stubs (every
    // call returns null/0 under isReturnDefaultValues), so JVM unit
    // tests need the real implementation on the test classpath. The
    // shipped AAR still uses the platform copy — this is test-only.
    testImplementation("org.json:json:20231013")
}

// Bank-grade contracts sidecar — regenerate the JAR-resource
// `contracts.json` from the monorepo `contracts/**/*.json` source
// of truth before every build. Wired as a preBuild dependency so
// gradle builds, AAR assembly, and IDE syncs all see fresh data.
// Same Node script CI runs in `contract-audit`, so a script-vs-
// CI drift is structurally impossible.
val emitContracts = tasks.register<Exec>("emitContracts") {
    workingDir = rootDir
    commandLine("node", "scripts/emit-contracts.mjs")
    // Inputs/outputs let gradle skip re-run when neither changed.
    inputs.dir(rootProject.file("../../contracts"))
    inputs.file("build.gradle.kts")
    outputs.file("src/main/resources/crossdeck/contracts.json")
}
tasks.named("preBuild").configure { dependsOn(emitContracts) }

// Lockstep guard — the AAR's Maven version and the wire
// `Crossdeck-Sdk-Version` header (Sdk.VERSION) must never disagree.
val verifySdkVersion = tasks.register("verifySdkVersion") {
    val sdkFile = file("src/main/kotlin/com/crossdeck/Sdk.kt")
    val gradleVersion = project.version.toString()
    inputs.file(sdkFile)
    doLast {
        val m = Regex("""public const val VERSION\s*:\s*String\s*=\s*"([^"]+)"""")
            .find(sdkFile.readText())
            ?: throw GradleException("Sdk.kt is missing the VERSION literal")
        if (m.groupValues[1] != gradleVersion) {
            throw GradleException(
                "Android SDK version drift: Sdk.VERSION=\"${m.groupValues[1]}\" but " +
                    "build.gradle.kts version=\"$gradleVersion\". Bump both in lockstep.",
            )
        }
    }
}
tasks.named("preBuild").configure { dependsOn(verifySdkVersion) }

// Maven Central publication (POM, sources/javadoc jars, signing,
// Central Portal bundle) — shared with :crossdeck-compose.
apply(from = rootProject.file("gradle/publish.gradle.kts"))
