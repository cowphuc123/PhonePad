import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Khoá ký bản CH Play (upload key). Nằm NGOÀI dự án để không bao giờ bị commit:
//   %USERPROFILE%\.phonepad\keystore.properties  (storeFile, storePassword, keyAlias, keyPassword)
// Mất khoá này thì phải xin Google đặt lại upload key - xem tools/PLAY_RELEASE.md.
val playKeyProps = Properties().apply {
    val f = File(System.getProperty("user.home"), ".phonepad/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.phonepad.app"
    buildFeatures { buildConfig = true }
    compileSdk = 36

    defaultConfig {
        applicationId = "com.phonepad.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "0.9.1"
    }

    signingConfigs {
        if (playKeyProps.getProperty("storeFile") != null) {
            create("play") {
                storeFile = File(playKeyProps.getProperty("storeFile"))
                storePassword = playKeyProps.getProperty("storePassword")
                keyAlias = playKeyProps.getProperty("keyAlias")
                keyPassword = playKeyProps.getProperty("keyPassword")
            }
        }
    }

    // github: APK đăng trên GitHub Releases, có nút tự cập nhật (giữ mã gói cũ để người đang dùng cập nhật được).
    // play:   bản CH Play - không tự cập nhật (CH Play cấm), mã gói riêng nên cài song song được với bản GitHub.
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            // ký bằng khoá debug của máy build như các bản trước (đổi khoá thì máy đang cài không cập nhật được)
            signingConfig = signingConfigs.getByName("debug")
        }
        create("play") {
            dimension = "store"
            applicationId = "io.github.cowphuc123.phonepad"
            // upload key, không bao giờ khoá debug. Chưa có khoá thì bản release ra KHÔNG ký
            // (tools/make_release.ps1 dừng lại và báo; CH Play cũng từ chối file không ký).
            signingConfig = signingConfigs.findByName("play")
        }
    }

    // CH Play mặc định chỉ tải ngôn ngữ của điện thoại, nút 🌐 trong app sẽ không đổi được: gửi đủ mọi ngôn ngữ
    bundle { language { enableSplit = false } }

    buildTypes {
        release {
            isMinifyEnabled = false  // khoá ký lấy theo bản github / play ở trên
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")  // unit test giao thức ghép (src/test), không vào APK
}
