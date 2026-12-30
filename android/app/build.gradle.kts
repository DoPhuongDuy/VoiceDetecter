import java.util.Base64

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

val dartDefines: Map<String, String> = (project.findProperty("dart-defines") as String?)
    ?.split(',')
    ?.mapNotNull { runCatching { String(Base64.getDecoder().decode(it)) }.getOrNull() }
    ?.associate { it.substringBefore('=') to it.substringAfter('=', "") }
    ?: emptyMap()
val releaseFull = dartDefines["RELEASE_FULL"] == "true"
val standaloneTalkAi = dartDefines["TALK_AI"] == "true" && !releaseFull

android {
    namespace = "com.example.project_1"

    packaging {
        // Bản x86 của sherpa-onnx cũng có libonnxruntime.so; dùng bản của onnxruntime-android.
        jniLibs.pickFirsts += "**/libonnxruntime.so"
    }
    // BuildConfig.RELEASE_LITE (đặt theo từng biến thể ở androidComponents bên dưới).
    buildFeatures {
        buildConfig = true
    }

    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // TODO: Specify your own unique Application ID (https://developer.android.com/studio/build/application-id.html).
        applicationId = "com.example.project_1"
        manifestPlaceholders["appLabel"] = "Tách giọng"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    // RNNoise (C) biên dịch bằng NDK thành librnnoise_jni.so.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            // flutter build apk --release --target-platform android-arm64 --dart-define=TALK_AI=true
            if (standaloneTalkAi) {
                applicationIdSuffix = ".talkai"
                manifestPlaceholders["appLabel"] = "Talk AI"
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Signing with the debug keys for now, so `flutter run --release` works.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

/*
 * Bản RELEASE gọn, áp dụng mỗi lần build release (không cần cờ dòng lệnh):
 * - chỉ thư viện native arm64-v8a, RNNoise cũng chỉ biên dịch cho arm64-v8a;
 * - bỏ models/separator_fp32.onnx và toàn bộ các file WAV trong demo khỏi gói, app chỉ dùng INT8;
 * - BuildConfig.RELEASE_LITE = true để app ẩn/chặn FP32 và các chức năng cần âm thanh mẫu.
 * Debug và profile giữ nguyên mọi ABI, model, demo và chức năng. File trong src/main/assets không bị đụng.
 *
 * Bản RELEASE đầy đủ (giống debug nhưng vẫn chỉ ARM64): thêm --dart-define=RELEASE_FULL=true, ví dụ
 *   flutter build apk --release --target-platform android-arm64 --dart-define=RELEASE_FULL=true
 * Flutter chuyển các dart-define sang Gradle (mã base64, cách nhau bằng dấu phẩy), nên một cờ đổi cả Kotlin lẫn Dart.
 */
val releaseAbi = "arm64-v8a"
val otherAbis = listOf("armeabi-v7a", "armeabi", "x86", "x86_64", "riscv64", "mips", "mips64")
// Mẫu bỏ qua mặc định của aapt; phải ghi lại vì thêm mẫu riêng sẽ thay danh sách mặc định.
val defaultIgnoredAssets = listOf("!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*", "!CVS", "!thumbs.db", "!picasa.ini", "!*~")

androidComponents {
    onVariants { variant ->
        val release = variant.buildType == "release"
        val lite = release && !releaseFull
        variant.buildConfigFields?.put(
            "RELEASE_LITE",
            com.android.build.api.variant.BuildConfigField("boolean", lite.toString(), "Release gọn: chỉ ARM64, chỉ INT8, không có demo"),
        )
        if (release) {
            // Mọi bản release chỉ ARM64. Chỉ chọn bản ONNX cho ARM64. Quy tắc pickFirst chung có thể giữ cả ABI bị loại.
            variant.packaging.jniLibs.pickFirsts.set(setOf("lib/$releaseAbi/libonnxruntime.so"))
            variant.packaging.jniLibs.excludes.addAll(otherAbis.map { "lib/$it/**" })
            variant.externalNativeBuild?.abiFilters?.set(listOf(releaseAbi))
        }
        if (lite) {
            variant.androidResources.ignoreAssetsPatterns.addAll(defaultIgnoredAssets + listOf("separator_fp32.onnx", "<dir>demo"))
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // Sherpa-ONNX v2.0.4 (Apache-2.0), bản gói sẵn ONNX Runtime riêng nên không đụng onnxruntime-android.
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"))
    testImplementation("junit:junit:4.13.2")
}

