// Top-level build file. Plugins are declared here (apply false) and applied in :app.
// The Compose compiler plugin is versioned together with Kotlin (since Kotlin 2.0),
// so it uses the same version string as the Kotlin plugin below.
plugins {
    id("com.android.application") version "8.11.0" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}
