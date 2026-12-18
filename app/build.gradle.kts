import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versionPropsFile = file("version.properties")
val versionProps = Properties().apply {
    if (versionPropsFile.exists()) versionPropsFile.inputStream().use { load(it) }
}
val vMajor = (versionProps.getProperty("major") ?: "0").toInt()
val vMinor = (versionProps.getProperty("minor") ?: "1").toInt()
val vCode  = (versionProps.getProperty("code")  ?: "1").toInt()

android {
    namespace = "org.rigacci.olyremote"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.rigacci.olyremote"
        minSdk = 24
        targetSdk = 36
        versionCode = vCode
        versionName = "$vMajor.$vMinor"
    }

    buildTypes {
        release {
            // Compose ships a lot of code; let R8 strip the unused parts so the
            // APK stays small. (The debug build is left un-minified for fast builds.)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    applicationVariants.all {
        val variant = this
        outputs.all {
            val outputImpl = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            val abi = outputImpl.getFilter(com.android.build.OutputFile.ABI) ?: "universal"
            outputImpl.outputFileName =
                "oly-remote-$vMajor.$vMinor-build$vCode-$abi-${variant.buildType.name}.apk"
        }
    }
}

tasks.register("bumpMajor") {
    description = "Increment the major version, reset minor to 0, bump the build code"
    doLast {
        val p = Properties()
        versionPropsFile.inputStream().use { p.load(it) }
        val major = (p.getProperty("major") ?: "0").toInt() + 1
        val code  = (p.getProperty("code")  ?: "1").toInt() + 1
        p.setProperty("major", major.toString())
        p.setProperty("minor", "0")
        p.setProperty("code", code.toString())
        versionPropsFile.outputStream().use { p.store(it, "major bumped") }
        println("Version bumped to $major.0 (build $code)")
    }
}

tasks.register("bumpVersion") {
    description = "Increment minor + build code in version.properties"
    doLast {
        val p = Properties()
        versionPropsFile.inputStream().use { p.load(it) }
        val major = (p.getProperty("major") ?: "0").toInt()
        val minor = (p.getProperty("minor") ?: "1").toInt() + 1
        val code  = (p.getProperty("code")  ?: "1").toInt() + 1
        p.setProperty("major", major.toString())
        p.setProperty("minor", minor.toString())
        p.setProperty("code",  code.toString())
        versionPropsFile.outputStream().use { p.store(it, "bumped") }
        println("Version bumped to $major.$minor (build $code)")
    }
}

tasks.register("bumpBuild") {
    description = "Increment only the build code (versionName unchanged)"
    doLast {
        val p = Properties()
        versionPropsFile.inputStream().use { p.load(it) }
        val code = (p.getProperty("code") ?: "1").toInt() + 1
        p.setProperty("code", code.toString())
        versionPropsFile.outputStream().use { p.store(it, "build bumped") }
        println("Build bumped to code $code (version ${p.getProperty("major")}.${p.getProperty("minor")})")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Jetpack Compose (Live View screen only), through the BOM so all artifacts
    // share one consistent version. Mostly pure JVM, but its graphics layer brings
    // androidx.graphics:graphics-path, which ships one native library: check the
    // release APK for 16 KB page alignment (see README).
    val composeBom = platform("androidx.compose:compose-bom:2025.01.00")
    implementation(composeBom)

    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    // Settings screen, exactly as in oly-imageshare (brings AppCompat with it).
    implementation("androidx.preference:preference-ktx:1.2.1")

    // Preview support (Android Studio only; harmless on the command line).
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
