plugins {
    id("ktproto.android-application")
}

android {
    namespace = "cn.ellerotta.ktproto.r8probe"
    compileSdk = providers.gradleProperty("ktproto.compileSdk").map(String::toInt).getOrElse(37)
    defaultConfig {
        applicationId = "cn.ellerotta.ktproto.r8probe"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":ktproto-android"))
}
