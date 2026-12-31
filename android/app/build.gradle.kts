plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ---- Versioning for the in-app updater -------------------------------------------------
// Release builds (made by .github/workflows/release.yml, RELEASE_BUILD=true) use the workflow run number
// as versionCode, so every published release is newer than the one before. Normal/dev builds stay at 1.
val isReleaseBuild = System.getenv("RELEASE_BUILD") == "true"
val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
// Added to the run number. The Play bundle workflow sets it, so that its versions are above those of the APK releases.
val versionBase = System.getenv("VERSION_CODE_BASE")?.toIntOrNull() ?: 0
val appVersionCode = if (isReleaseBuild) versionBase + runNumber else 1
val appVersionName = if (isReleaseBuild) "1.0.$appVersionCode" else "1.0.0-dev"
// "owner/repo" of the GitHub repository that hosts the releases. GitHub Actions sets it automatically;
// for local builds pass -PgithubRepo=owner/repo.
val githubRepo = System.getenv("GITHUB_REPOSITORY") ?: (findProperty("githubRepo") as String?) ?: "OWNER/REPO"

// ---- Install statistics (optional) ---------------------------------------------------------
// Address of the owner's Google Apps Script web app (deploy/apps-script/Code.gs). Taken from, in order:
// the STATS_URL environment variable (a GitHub secret), -PstatsUrl=..., or the first https:// line of
// stats-url.txt in the repository root. Empty = statistics switched off and nothing is ever sent.
val statsUrl: String = run {
    val fromEnv = System.getenv("STATS_URL")?.trim().orEmpty()
    val fromProp = (findProperty("statsUrl") as String?)?.trim().orEmpty()
    val fromFile = rootProject.projectDir.resolve("../stats-url.txt").takeIf { it.isFile }
        ?.readLines()?.map { it.trim() }?.firstOrNull { it.startsWith("https://") }.orEmpty()
    val url = listOf(fromEnv, fromProp, fromFile).firstOrNull { it.isNotEmpty() }.orEmpty()
    // Only Google Apps Script addresses, and nothing that could break out of the Java string below.
    if (url.startsWith("https://script.google.com/") && url.none { it == '"' || it == '\\' || it.isWhitespace() }) url else ""
}

// ---- Recorder server (optional) ------------------------------------------------------------
// Address of the owner's recorder server on Render (server/README.md). Taken from, in order: the RECORDER_URL
// environment variable, -PrecorderUrl=..., or the first https:// line of recorder-url.txt in the repository
// root. Empty = the "Record on server" choice is switched off and nothing is ever sent.
val recorderUrl: String = run {
    val fromEnv = System.getenv("RECORDER_URL")?.trim().orEmpty()
    val fromProp = (findProperty("recorderUrl") as String?)?.trim().orEmpty()
    val fromFile = rootProject.projectDir.resolve("../recorder-url.txt").takeIf { it.isFile }
        ?.readLines()?.map { it.trim() }?.firstOrNull { it.startsWith("https://") }.orEmpty()
    val url = listOf(fromEnv, fromProp, fromFile).firstOrNull { it.isNotEmpty() }.orEmpty()
    // Only https addresses, and nothing that could break out of the Java string below.
    if (url.startsWith("https://") && url.none { it == '"' || it == '\\' || it.isWhitespace() }) url.trimEnd('/') else ""
}

android {
    namespace = "com.opentv.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.opentv.app"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("long", "APP_VERSION_CODE", "${appVersionCode}L")
        buildConfigField("String", "APP_VERSION_NAME", "\"$appVersionName\"")
        buildConfigField("String", "STATS_URL", "\"$statsUrl\"")
        buildConfigField("String", "RECORDER_URL", "\"$recorderUrl\"")
        buildConfigField("String", "UPDATE_URL", "\"https://github.com/$githubRepo/releases/latest/download/update.json\"")
        // The list of channels whose streams do not work, published by .github/workflows/check-streams.yml (branch "status").
        buildConfigField("String", "STATUS_URL", "\"https://raw.githubusercontent.com/$githubRepo/status/stream-status.txt\"")
        // The app updates itself from GitHub releases. The "play" build turns this off (Google Play does it there).
        buildConfigField("boolean", "SELF_UPDATE", "true")
        manifestPlaceholders["appLabel"] = "@string/app_name"
        // Only the languages the app has text in: the libraries' dozens of other translations are left out.
        resourceConfigurations += listOf("en", "bn")
    }

    // The release key must stay the same forever: Android only installs an update over an app that was
    // signed with the same key. The workflow supplies it through environment variables (GitHub secrets).
    signingConfigs {
        val keystorePath = System.getenv("KEYSTORE_FILE")
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 removes unused code and resources: without this the whole icon library ships with the app.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        // For Google Play: the release build without the app's own updater.
        create("play") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
        // The release build under another id, to try on a phone beside the installed app before publishing it.
        create("preview") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            buildConfigField("boolean", "SELF_UPDATE", "false")
            buildConfigField("String", "STATS_URL", "\"\"")
            manifestPlaceholders["appLabel"] = "OpenTV Preview"
            if (signingConfigs.findByName("release") == null) signingConfig = signingConfigs.getByName("debug")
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
        compose = true
        buildConfig = true
    }
    lint {
        // Media3 opt-in annotations trip lint in XML attributes; lint is advisory here.
        abortOnError = false
    }
    packaging {
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.browser:browser:1.8.0") // Cloudflare's page in a browser tab on top of the app
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    val media3 = "1.5.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource:$media3")

    implementation("io.coil-kt:coil-compose:2.7.0")

    // Installs the app's baseline profile (src/main/baseline-prof.txt) so that it starts and scrolls faster.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

// Channel JSON is generated by ../scripts/build-data.mjs into ../site/data.
// Bundle it into the APK so the app works offline-first and needs no backend.
val syncChannelData by tasks.registering(Copy::class) {
    from(rootProject.projectDir.resolve("../site/data"))
    into(layout.projectDirectory.dir("src/main/assets/data"))
}
tasks.named("preBuild") { dependsOn(syncChannelData) }

// The recorder server (../cloudflare) is packed into the APK too, so that the app can install it into a viewer's own
// Cloudflare account ("Connect Cloudflare").
val syncServerFiles by tasks.registering(Sync::class) {
    val server = rootProject.projectDir.resolve("../cloudflare")
    doFirst { require(server.resolve("src/index.js").isFile) { "cloudflare/src is missing" } }
    from(server.resolve("src")) { include("*.js") }
    from(server) { include("wrangler.jsonc") }
    into(layout.projectDirectory.dir("src/main/assets/server"))
}
tasks.named("preBuild") { dependsOn(syncServerFiles) }
