// Shared Maven Central publication for every published module.
//
// Applied from a module's build.gradle.kts with
//   apply(from = rootProject.file("gradle/publish.gradle.kts"))
// AFTER the module's `android { publishing { singleVariant("release")
// { withSourcesJar(); withJavadocJar() } } }` block, so the AAR,
// -sources.jar and -javadoc.jar all land in the publication.
//
// Per-module values come from that module's gradle.properties
// (POM_ARTIFACT_ID, POM_NAME, POM_DESCRIPTION); shared values come
// from the root gradle.properties (POM_URL, POM_SCM_*, POM_LICENSE_*,
// POM_DEVELOPER_*). group/version come from the project itself.
//
// Signing — never hard-coded. The key is read from Gradle properties
// (~/.gradle/gradle.properties or ORG_GRADLE_PROJECT_* env vars) or
// plain env vars:
//
//   signingInMemoryKey          | SIGNING_KEY          private key: ASCII-armoured,
//                                                      or base64 of the armoured key
//                                                      (what maven-central-claim/
//                                                      generate-signing-key.sh emits)
//   signingInMemoryKeyId        | SIGNING_KEY_ID       optional, last 8 hex of fingerprint
//   signingInMemoryKeyPassword  | SIGNING_PASSWORD     key passphrase
//
// No key → publications are left unsigned (fine for publishToMavenLocal
// dry runs). `centralBundle` refuses to build without a key, because
// Central rejects unsigned components.
//
// Release flow (Central Portal, central.sonatype.com):
//   ./gradlew centralBundle
//   → build/central-bundle/crossdeck-android-<version>-bundle.zip
//   upload via Portal UI ("Publish Component") or the Publisher API:
//     curl -H "Authorization: Bearer $(printf '%s:%s' "$MAVENCENTRAL_USERNAME" "$MAVENCENTRAL_PASSWORD" | base64)" \
//          -F bundle=@build/central-bundle/crossdeck-android-<version>-bundle.zip \
//          "https://central.sonatype.com/api/v1/publisher/upload?publishingType=USER_MANAGED"
//   (USER_MANAGED = validate, then a human clicks Publish in the Portal.)

import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.plugins.signing.SigningExtension

apply(plugin = "maven-publish")
apply(plugin = "signing")

fun prop(name: String): String =
    (findProperty(name) as String?)
        ?: error("Missing Gradle property '$name' (see gradle.properties)")

fun secret(propName: String, envName: String): String? =
    (findProperty(propName) as String?)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

val signingKey = secret("signingInMemoryKey", "SIGNING_KEY")?.let { raw ->
    if (raw.contains("BEGIN PGP")) raw
    else String(java.util.Base64.getMimeDecoder().decode(raw.trim()), Charsets.UTF_8)
}
val signingKeyId = secret("signingInMemoryKeyId", "SIGNING_KEY_ID")
val signingPassword = secret("signingInMemoryKeyPassword", "SIGNING_PASSWORD")

// Every published module stages into ONE shared Maven-layout directory
// so a single zip carries the whole release (core + compose).
val centralStagingDir = rootProject.layout.buildDirectory.dir("central-staging")

afterEvaluate {
    configure<PublishingExtension> {
        publications {
            register<MavenPublication>("release") {
                from(components["release"])
                groupId = project.group.toString()
                artifactId = prop("POM_ARTIFACT_ID")
                version = project.version.toString()

                pom {
                    name.set(prop("POM_NAME"))
                    description.set(prop("POM_DESCRIPTION"))
                    url.set(prop("POM_URL"))
                    inceptionYear.set("2026")
                    licenses {
                        license {
                            name.set(prop("POM_LICENSE_NAME"))
                            url.set(prop("POM_LICENSE_URL"))
                            distribution.set("repo")
                        }
                    }
                    developers {
                        developer {
                            id.set(prop("POM_DEVELOPER_ID"))
                            name.set(prop("POM_DEVELOPER_NAME"))
                            url.set(prop("POM_DEVELOPER_URL"))
                        }
                    }
                    scm {
                        url.set(prop("POM_SCM_URL"))
                        connection.set(prop("POM_SCM_CONNECTION"))
                        developerConnection.set(prop("POM_SCM_DEV_CONNECTION"))
                    }
                }
            }
        }
        repositories {
            maven {
                name = "centralStaging"
                url = uri(centralStagingDir)
            }
        }
    }

    configure<SigningExtension> {
        if (signingKey != null) {
            useInMemoryPgpKeys(signingKeyId, signingKey, signingPassword)
            sign(the<PublishingExtension>().publications["release"])
        }
    }
}

// One zip for the Central Portal, built once at the root no matter
// how many modules apply this script.
if (rootProject.tasks.findByName("centralBundle") == null) {
    rootProject.tasks.register<Delete>("cleanCentralStaging") {
        delete(centralStagingDir)
    }
    rootProject.tasks.register<Zip>("centralBundle") {
        group = "publishing"
        description = "Signs every published module and zips them into a Central Portal upload bundle."
        archiveFileName.set("crossdeck-android-${project.version}-bundle.zip")
        destinationDirectory.set(rootProject.layout.buildDirectory.dir("central-bundle"))
        from(centralStagingDir) {
            // Gradle writes maven-metadata*.xml for file repos; the
            // Central Portal bundle is component files only.
            exclude("**/maven-metadata*")
        }
    }
    // Fail fast (before anything is built or staged) when a release
    // bundle is requested without a signing key.
    gradle.taskGraph.whenReady {
        if (hasTask(":centralBundle") && signingKey == null) {
            throw GradleException(
                "centralBundle needs a signing key: set signingInMemoryKey / " +
                    "signingInMemoryKeyPassword (Gradle properties) or SIGNING_KEY / " +
                    "SIGNING_PASSWORD (env). Maven Central rejects unsigned artifacts.",
            )
        }
    }
}
val stagingPublishTask = "${project.path}:publishReleasePublicationToCentralStagingRepository"
rootProject.tasks.named("centralBundle").configure {
    dependsOn(rootProject.tasks.named("cleanCentralStaging"), stagingPublishTask)
}
tasks.matching { it.name == "publishReleasePublicationToCentralStagingRepository" }.configureEach {
    mustRunAfter(rootProject.tasks.named("cleanCentralStaging"))
}
