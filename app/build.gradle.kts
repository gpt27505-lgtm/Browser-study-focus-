import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Read the locked target URL from the dedicated website/url.txt file
val rawUrlFile = rootProject.file("website/url.txt")
require(rawUrlFile.exists()) {
    "Missing website/url.txt! Please create website/url.txt containing your target URL."
}

val rawTargetUrl = rawUrlFile.readText().trim()
require(rawTargetUrl.isNotEmpty()) {
    "website/url.txt is empty! Put a valid URL like https://www.studyparcham.in/ inside it."
}

val normalizedTargetUrl =
    if (rawTargetUrl.startsWith("http://") || rawTargetUrl.startsWith("https://")) {
        rawTargetUrl
    } else {
        "https://$rawTargetUrl"
    }

val parsedUri = URI(normalizedTargetUrl)
val rawHost = (parsedUri.host ?: error("Invalid URL in website/url.txt: $normalizedTargetUrl"))
    .lowercase()
val rootDomain = rawHost.removePrefix("www.")

// Build a valid Android package suffix from the domain
val safeSuffix = rootDomain
    .replace(Regex("[^a-z0-9]"), "")
    .ifEmpty { "site" }
    .let { if (it.first().isDigit()) "s$it" else it }

// Build a clean app name (e.g., "Studyparcham Lock")
val siteLabel = rootDomain
    .substringBefore(".")
    .replaceFirstChar { it.uppercase() }
    .ifEmpty { "Focus" } + " Lock"

fun String.asBuildConfigString(): String =
    "\"${this.replace("\\", "\\\\").replace("\"", "\\\"")}\""

android {
    namespace = "com.focuslock.browser"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.focuslock.browser.$safeSuffix"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        // Target modern 64-bit Android phones only (ARM64)
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        // Expose locked site settings to Kotlin code
        buildConfigField("String", "TARGET_URL", normalizedTargetUrl.asBuildConfigString())
        buildConfigField("String", "TARGET_ROOT_DOMAIN", rootDomain.asBuildConfigString())

        // Inject dynamic app name into AndroidManifest.xml
        manifestPlaceholders["appName"] = siteLabel
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.webkit:webkit:1.11.0")
}
