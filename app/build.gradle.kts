import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Instanz-Konfiguration: local.properties > gradle.properties
val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
fun cfg(key: String): String = (local.getProperty(key) ?: providers.gradleProperty(key).orNull ?: error("Property $key fehlt")).trim()

android {
    namespace = "app.meineschule.expressive"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.meineschule.expressive"
        minSdk = 26
        targetSdk = 36
        // Release-Workflow setzt die Version aus dem Git-Tag (vX.Y.Z → versionName X.Y.Z, versionCode X*10000+Y*100+Z).
        versionCode = providers.gradleProperty("app.versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("app.versionName").orNull ?: "0.1.0"
        buildConfigField("String", "MSD_ORIGIN", "\"${cfg("msd.origin").trimEnd('/')}\"")
    }
    // Signatur nur, wenn der Schlüssel per Umgebungsvariablen übergeben wird (Release-Workflow); sonst entsteht eine unsignierte Release-APK.
    val ksPath = System.getenv("MSD_KEYSTORE")
    signingConfigs { if (ksPath != null) create("release") {
        storeFile = file(ksPath); storePassword = System.getenv("MSD_KEYSTORE_PASSWORD"); keyAlias = System.getenv("MSD_KEY_ALIAS"); keyPassword = System.getenv("MSD_KEY_PASSWORD")
    } }
    buildTypes {
        release { if (ksPath != null) signingConfig = signingConfigs.getByName("release"); // R8 vorerst aus: die verkleinerte Release-APK startete nicht (Ursache ohne Logcat unklar), die unverkleinerte verhält sich wie Debug.
            isMinifyEnabled = false; isShrinkResources = false; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
        debug { applicationIdSuffix = ".debug"; versionNameSuffix = "-debug" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES") }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive.nav.suite)
    implementation(libs.compose.material3.window.size)
    implementation(libs.compose.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.jsoup)
    implementation(libs.signalr)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.work.runtime)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
                "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
                "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
                "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
                "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
                "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
                "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
            )

    }
}
