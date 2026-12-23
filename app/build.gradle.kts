plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * Optional release signing for MyPrivateStore itself.
 *
 * Nothing secret is committed. If all four values are supplied through environment variables
 * (or -P Gradle properties / ~/.gradle/gradle.properties), the release build is signed.
 * Otherwise `assembleRelease` still succeeds and produces an unsigned APK
 * (app-release-unsigned.apk) that can be signed later with apksigner.
 */
fun signingValue(name: String): String? =
    providers.environmentVariable(name).orElse(providers.gradleProperty(name)).orNull
        ?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("MPS_RELEASE_STORE_FILE")
val releaseStorePassword = signingValue("MPS_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("MPS_RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingValue("MPS_RELEASE_KEY_PASSWORD")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { it != null }

/*
 * Non-secret Bolt Store configuration (gradle.properties, -P flags or BOLT_* environment variables):
 *  - bolt.githubClientId : public Client ID of the GitHub App (or OAuth App) used for
 *                          "Sign in with GitHub" (device flow). Client IDs are public by design;
 *                          the client SECRET is never needed and must never be added here.
 *  - bolt.githubScope    : OAuth scope. Empty for a GitHub App (permissions come from the app);
 *                          "repo" if you use a classic OAuth App and need private repositories.
 *  - bolt.catalogRepo    : "owner/repo" holding catalog.json (normally this Bolt Store repository).
 *  - bolt.catalogPath    : path of the catalog file in that repository.
 */
fun boltProperty(name: String, env: String, default: String = ""): String =
    providers.environmentVariable(env).orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: providers.gradleProperty(name).orNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: default

fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.myprivatestore.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.myprivatestore.app"
        // API 26: adaptive icons, canRequestPackageInstalls(), per-app "Install unknown apps",
        // java.time, java.util.Base64 and a mature AndroidKeyStore AES-GCM implementation.
        minSdk = 26
        targetSdk = 37
        // Release tags must be "v<versionName>" (checked by .github/workflows/release.yml).
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GITHUB_CLIENT_ID", quoted(boltProperty("bolt.githubClientId", "BOLT_GITHUB_CLIENT_ID")))
        buildConfigField("String", "GITHUB_SCOPE", quoted(boltProperty("bolt.githubScope", "BOLT_GITHUB_SCOPE")))
        buildConfigField("String", "CATALOG_REPO", quoted(boltProperty("bolt.catalogRepo", "BOLT_CATALOG_REPO")))
        buildConfigField("String", "CATALOG_PATH", quoted(boltProperty("bolt.catalogPath", "BOLT_CATALOG_PATH", "catalog.json")))
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            // R8 code shrinking/optimisation plus resource shrinking.
            optimization {
                enable = true
            }
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/versions/9/previous-compilation-data.bin",
            )
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
