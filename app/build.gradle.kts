plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.tiny11"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.tiny11"
        minSdk = 30
        targetSdk = 34
        versionCode = 3
        versionName = "3.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // libqemu.so 를 폰에서 실행하려면 설치할 때 파일로 풀려 있어야 한다.
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}
