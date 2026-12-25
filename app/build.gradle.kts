import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.jasonkuo.dailyrecorder"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jasonkuo.dailyrecorder"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "1.0.12"
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
}

// 每次构建 Debug / Release APK 后自动按版本号重命名并覆盖拷贝到 ~/Downloads/
tasks.configureEach {
    if (name == "assembleDebug" || name == "assembleRelease") {
        val variant = if (name == "assembleRelease") "release" else "debug"
        val srcName = "app-$variant.apk"
        val ver = android.defaultConfig.versionName ?: "1.0.0"
        val outName = if (name == "assembleRelease") "Voxfolio-v$ver.apk" else "Voxfolio-v$ver-debug.apk"
        doLast {
            val apk = layout.buildDirectory.file("outputs/apk/$variant/$srcName").get().asFile
            val renamed = File(apk.parentFile, outName)
            val downloads = File(System.getProperty("user.home"), "Downloads")
            if (apk.exists()) {
                apk.copyTo(renamed, overwrite = true)
                if (downloads.isDirectory) {
                    apk.copyTo(File(downloads, outName), overwrite = true)
                }
            }
        }
    }
}
