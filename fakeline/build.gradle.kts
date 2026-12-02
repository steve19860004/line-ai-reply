// 測試專用「假 LINE」：套件名稱跟 LINE 一樣，模擬 LINE 的通知行為，統計 LINE AI 回覆的回覆率。
// 只在 CI 模擬器上用，不會發佈。
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "jp.naver.line.android"
    compileSdk = 35
    defaultConfig {
        applicationId = "jp.naver.line.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "test"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { abortOnError = false; checkReleaseBuilds = false }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
