plugins { id("com.android.application"); kotlin("android") }
android {
    namespace = "com.chmu.byephone.harness"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.chmu.byephone.harness"
        minSdk = 33
        targetSdk = 36
        versionCode = 3
        versionName = "0.3.0-preview"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { buildConfig = true }
    buildTypes { release { isMinifyEnabled = false } }
}
kotlin { jvmToolchain(17) }
dependencies { implementation(project(":guard")); debugImplementation(project(":core")) }

// This is a P0 development harness, never a distributable product.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst { throw GradleException("The native harness is debug-only; complete product release gates before distribution.") }
}
