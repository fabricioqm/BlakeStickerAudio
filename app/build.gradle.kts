import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** The version is written once, in version.properties. */
val appVersion: String = Properties().apply {
    load(providers.fileContents(rootProject.layout.projectDirectory.file("version.properties")).asText.get().reader())
}.getProperty("version").orEmpty().trim()

/** The number Android compares to accept an update. It grows with the version: 1.2.3 is 10203. */
val appVersionCode: Int = Regex("""(\d{1,2})\.(\d{1,2})\.(\d{1,2})""").matchEntire(appVersion)?.destructured
    ?.let { (major, minor, patch) -> major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt() }?.takeIf { it > 0 }
    ?: throw GradleException("La versión de version.properties debe ser como 1.2.3, con cada parte de 0 a 99, y ahora es \"$appVersion\"")

/** The same optimized app, able to run in an emulator. */
val forEmulator = providers.gradleProperty("emulator").isPresent

/**
 * Privacy guarantee enforced at build time: the build FAILS if the final merged manifest requests any network or
 * advertising permission, or if a networking, analytics or advertising library ends up in the app.
 */
abstract class VerifyOfflineTask : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @get:Input
    abstract val dependencies: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val forbiddenPermissions = listOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.CHANGE_WIFI_STATE",
            "com.google.android.gms.permission.AD_ID",
        )
        val forbiddenLibraries = listOf(
            "okhttp", "retrofit", "ktor", "volley", "cronet", "coil-network",
            "firebase", "play-services", "com.google.android.gms", "crashlytics", "analytics",
            "sentry", "bugsnag", "mixpanel", "amplitude", "facebook", "appsflyer", "admob",
        )
        val forbiddenComponents = listOf("telemetry", "analytics", "crashlytics", "firebase")
        val manifestText = manifest.get().asFile.readText()
        val problems = forbiddenPermissions.filter { "android:name=\"$it\"" in manifestText }.map { "Permiso prohibido: $it" } +
            Regex("<(?:provider|service|receiver|activity)\\s[^>]*?android:name=\"([^\"]+)\"").findAll(manifestText).map { it.groupValues[1] }
                .filter { name -> forbiddenComponents.any { it in name.lowercase() } }.map { "Componente prohibido: $it" } +
            dependencies.get().filter { dep -> forbiddenLibraries.any { dep.lowercase().contains(it) } }.map { "Librería prohibida: $it" }
        if (problems.isNotEmpty()) throw GradleException("La app debe ser 100 % local.\n" + problems.joinToString("\n"))
        report.get().asFile.writeText("OK: sin permisos de red y ${dependencies.get().size} dependencias revisadas.\n")
    }
}

androidComponents {
    onVariants { variant ->
        // The one to publish has no suffix: firmar.cmd makes it from this one, with a key that is not in the project.
        val suffix = (if (variant.buildType == "release") "-prueba" else "-${variant.name}") + (if (forEmulator) "-emulador" else "")
        variant.outputs.forEach { it.outputFileName.set("BlakeStickerAudio-$appVersion$suffix.apk") }

        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val verify = tasks.register<VerifyOfflineTask>("verify${cap}Offline") {
            manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            dependencies.set(provider {
                configurations.getByName("${variant.name}RuntimeClasspath")
                    .incoming.resolutionResult.allComponents.map { it.id.displayName }
            })
            report.set(layout.buildDirectory.file("offline-check/${variant.name}.txt"))
        }
        tasks.matching { it.name == "assemble$cap" || it.name == "bundle$cap" }.configureEach { dependsOn(verify) }
    }
}

android {
    namespace = "dev.blakestickeraudio"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.blakestickeraudio"
        minSdk = 30 // Android 11: first version that can encode lossy WebP with transparency at a chosen quality.
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // x86_64 is only needed to run the app in an emulator.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the local debug key so that anyone can build and install it. See firmar.cmd for the one to publish.
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            if (forEmulator) ndk { abiFilters += "x86_64" }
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

    // The licenses of fonts, model and libraries travel inside the app: Settings shows them.
    sourceSets.getByName("main").assets.directories.add(rootProject.file("licenses").path)

    androidResources {
        // The models are read straight from the installed app, without unpacking them first.
        noCompress += "onnx"
        // The UI is written in Spanish: drop the translations bundled by libraries.
        localeFilters += listOf("es")
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:media"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)
    constraints {
        implementation(libs.guava) { because("Media3 asks for a version with a known vulnerability (CVE-2026-102554)") }
    }

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test)
}
