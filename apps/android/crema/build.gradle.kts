plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 서버 주소와 공개 키는 웹앱의 config.js에서 읽는다 (같은 서랍을 쓰니까)
val webConfig = rootProject.file("../../config.js").takeIf { it.exists() }?.readText() ?: ""
fun cfg(name: String) = Regex(name + """:\s*"([^"]*)"""").find(webConfig)?.groupValues?.get(1) ?: ""

android {
    namespace = "io.github.hee6635.drawer.crema"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.hee6635.drawer.crema"
        minSdk = 19          // 크레마 사운드업: 안드로이드 4.4
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        buildConfigField("String", "SUPABASE_URL", "\"" + cfg("SUPABASE_URL") + "\"")
        buildConfigField("String", "SUPABASE_KEY", "\"" + cfg("SUPABASE_ANON_KEY") + "\"")
    }

    buildFeatures { buildConfig = true }

    // 크레마는 ARM 32비트. 앱 크기를 줄이려고 ARM만 넣는다
    defaultConfig { ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") } }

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
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // 안드로이드 4.4에서도 도는 마지막 OkHttp
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
    // 요즘 보안 연결(TLS 1.3 · 새 암호 방식). 안드로이드 4.4 기본 부품으로는 Supabase 접속이 막힌다
    implementation("org.conscrypt:conscrypt-android:2.5.2")
}
