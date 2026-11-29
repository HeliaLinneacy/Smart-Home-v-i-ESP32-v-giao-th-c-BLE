import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.net.URI

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.esp32ble.trmx"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      // Có debug.keystore trong thư mục dự án (AI Studio) thì dùng, không có thì dùng
      // keystore debug mặc định của Android Studio: C:\Users\<tên>\.android\debug.keystore
      val projectKeystore = file("${rootDir}/debug.keystore")
      storeFile = if (projectKeystore.exists()) projectKeystore
                  else file("${System.getProperty("user.home")}/.android/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  // ML Kit và TFLite có thể cùng mang thư viện native giống tên -> chỉ lấy 1 bản
  packaging { jniLibs { pickFirsts += "**/libtensorflowlite_jni.so" } }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // ---- Quét khuôn mặt trong app: CameraX (camera trước) + ML Kit (tìm mặt, chớp mắt) + TFLite (FaceNet)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.mlkit.face.detection)
  implementation(libs.tensorflow.lite)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.fragment.ktx)       // FragmentActivity bản mới (biometric 1.1.0 kéo theo bản cũ)
  implementation(libs.androidx.biometric)          // Xác thực khuôn mặt / vân tay (BiometricPrompt)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}

// ============================================================================
// Tự tải model nhận diện khuôn mặt FaceNet (facenet.tflite, ~23 MB) vào assets trước khi build.
// Nguồn: dự án mã nguồn mở shubham0204/OnDevice-Face-Recognition-Android (giấy phép Apache-2.0).
// Đã có file thì bỏ qua. Tải lỗi (không có mạng) thì chỉ cảnh báo, app vẫn build được nhưng
// chức năng quét mặt sẽ báo thiếu model – khi đó chép tay file .tflite vào app/src/main/assets/.
// ============================================================================
abstract class DownloadFaceModelTask : DefaultTask() {
  @get:Input abstract val url: Property<String>
  @get:OutputFile abstract val target: RegularFileProperty

  @TaskAction
  fun download() {
    val file = target.get().asFile
    if (file.exists() && file.length() > 1_000_000) return
    file.parentFile.mkdirs()
    try {
      URI(url.get()).toURL().openStream().use { input ->
        file.outputStream().use { output -> input.copyTo(output) }
      }
      if (file.length() < 1_000_000) {           // Tải về trang lỗi / file con trỏ LFS -> bỏ
        file.delete()
        logger.warn("[FaceModel] File tải về không hợp lệ, hãy chép tay facenet.tflite vào app/src/main/assets/")
      } else {
        logger.lifecycle("[FaceModel] Đã tải ${file.name} (${file.length() / 1024} KB)")
      }
    } catch (e: Exception) {
      file.delete()
      logger.warn("[FaceModel] Không tải được model (${e.message}). Chép tay facenet.tflite vào app/src/main/assets/")
    }
  }
}

val downloadFaceModel = tasks.register<DownloadFaceModelTask>("downloadFaceModel") {
  url.set("https://github.com/shubham0204/OnDevice-Face-Recognition-Android/raw/main/app/src/main/assets/facenet.tflite")
  target.set(layout.projectDirectory.file("src/main/assets/facenet.tflite"))
  outputs.upToDateWhen { target.get().asFile.let { it.exists() && it.length() > 1_000_000 } }
}
tasks.named("preBuild") { dependsOn(downloadFaceModel) }
