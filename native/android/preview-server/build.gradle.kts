plugins { kotlin("jvm"); application }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":jvm-support"))
    implementation("org.json:json:20250517")
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")
}
application { mainClass.set("com.chmu.byephone.preview.PreviewServerKt") }
