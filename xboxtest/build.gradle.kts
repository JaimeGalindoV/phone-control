import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
}

// The controller screen is the real app's own file, not a copy that could drift.
val sharedSources by tasks.registering(Sync::class) {
    from("../app/src/main/kotlin") { include("**/ControllerView.kt", "**/KeyRowView.kt") }
    into(layout.buildDirectory.dir("shared"))
}

android {
    namespace = "com.btkeytrackpad" // the shared files use this R
    compileSdk = 35

    defaultConfig {
        applicationId = "com.btkeytrackpad.xboxtest"
        minSdk = 28
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
    }

    buildFeatures.buildConfig = true
    sourceSets["main"].res.srcDir("../app/src/main/res")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        disable += listOf("OldTargetApi", "UnusedResources")
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir(sharedSources)
}

dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
