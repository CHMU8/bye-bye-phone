plugins { id("com.android.library"); kotlin("android") }
android {
    namespace = "com.chmu.byephone.guard"
    compileSdk = 36
    defaultConfig { minSdk = 33; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/guard-assets"))
}
kotlin { jvmToolchain(17) }
dependencies { implementation(project(":core")) }
val prepareGuardAssets by tasks.registering(Copy::class) {
    from(rootProject.projectDir.resolve("../../docs/spec/schema-v1.sql"))
    from(rootProject.projectDir.resolve("../../docs/spec/migration-v2-durations.sql"))
    from(rootProject.projectDir.resolve("../../content/development/bundle.json"))
    into(layout.buildDirectory.dir("generated/guard-assets"))
}
tasks.named("preBuild") { dependsOn(prepareGuardAssets) }
