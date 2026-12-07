// :crossdeck-compose — optional Jetpack Compose helpers, published as
// com.cross-deck:crossdeck-compose. Same package as before
// (com.crossdeck.compose), separate artifact.
//
// Why a separate artifact rather than compileOnly Compose inside
// :crossdeck:
//   - Enabling the Compose compiler on :crossdeck would stamp
//     @StabilityInferred (androidx.compose.runtime) onto every core
//     class, leaking Compose references into non-Compose apps.
//   - :crossdeck's consumer keep-rule (`-keep public class
//     com.crossdeck.** { public *; }`) would force R8 to trace the
//     Compose helper in apps WITHOUT Compose and fail minified builds
//     with "Missing class androidx.compose.*".
//   - Compose apps add one line; everyone else is untouched.

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Coordinates track the core SDK exactly — one release, one version.
evaluationDependsOn(":crossdeck")
group = project(":crossdeck").group
version = project(":crossdeck").version

android {
    namespace = "com.crossdeck.compose"
    compileSdk = 34

    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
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
        buildConfig = false
    }

    composeOptions {
        // Compose compiler 1.5.10 is the build matched to Kotlin 1.9.22.
        // Bump the two together (see the Compose–Kotlin compatibility map).
        kotlinCompilerExtensionVersion = "1.5.10"
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

// Strict explicit-API on main sources only (`kotlin { explicitApi() }`
// skips test source sets — a raw -Xexplicit-api=strict compiler flag
// would also apply to tests and reject every `class FooTest`).
kotlin {
    explicitApi()
}

dependencies {
    api(project(":crossdeck"))

    // The helpers' public signatures expose Modifier / @Composable, so
    // runtime + ui are `api`. These are floors: a host on a newer
    // Compose BOM resolves to its own (newer) versions.
    api("androidx.compose.runtime:runtime:1.6.7")
    api("androidx.compose.ui:ui:1.6.7")
    implementation("androidx.lifecycle:lifecycle-common:2.7.0")
}

apply(from = rootProject.file("gradle/publish.gradle.kts"))
