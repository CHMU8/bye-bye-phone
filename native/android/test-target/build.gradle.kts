plugins { id("com.android.application"); kotlin("android") }
android {
    namespace="com.chmu.byephone.testtarget"
    compileSdk=36
    defaultConfig { applicationId="com.chmu.byephone.testtarget";minSdk=33;targetSdk=36;versionCode=1;versionName="0.1.0-test" }
    flavorDimensions += "target"
    productFlavors {
        create("one") { dimension="target";applicationIdSuffix=".one";manifestPlaceholders["appLabel"]="计时测试甲" }
        create("two") { dimension="target";applicationIdSuffix=".two";manifestPlaceholders["appLabel"]="计时测试乙" }
    }
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }
tasks.matching { it.name.contains("Release") && it.name.startsWith("pre") }.configureEach {
    doFirst { throw GradleException("This target application is for device testing only.") }
}
