plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.hee6635.drawer"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.hee6635.drawer"
        minSdk = 26
        targetSdk = 35
        // 빌드할 때마다 올라감 (GitHub Actions의 실행 번호). 그래야 새 APK로 덮어 설치된다
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // 서명 키는 저장소에 두지 않는다. GitHub Actions 비밀값(ANDROID_KEYSTORE_B64 · ANDROID_KEYSTORE_PASSWORD)이 있으면 그 키로,
    // 없으면 임시(debug) 키로 서명한다. 같은 키여야 업데이트가 덮어 설치된다.
    val ks = rootProject.file("release.keystore")
    val ksPass = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: ""
    signingConfigs {
        if (ks.exists() && ksPass.isNotEmpty()) {
            create("release") {
                storeFile = ks
                storePassword = ksPass
                keyAlias = "drawer"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
