import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :app —— AGP 9 内置 Kotlin 支持，无需再应用 org.jetbrains.kotlin.android。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// release 签名：密钥只在本机 android/keystore.properties（git 忽略，模板见 keystore.properties.example）。
// 文件不存在时 release 退回 debug 签名，只能本机测试，不能对外分发。
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties: Properties? = keystorePropertiesFile.takeIf { it.isFile }?.let { file ->
    Properties().apply { file.inputStream().use { load(it) } }
}
if (keystoreProperties == null &&
    gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
) {
    logger.warn("w: 未找到 keystore.properties，release 用 debug 签名，仅供本机测试")
}

android {
    namespace = "com.xiangming.wechatbridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xiangming.wechatbridge"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.0-beta2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val cnbRepo = (project.findProperty("cnbRepo") as String?)
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("CNB_REPO")?.takeIf { it.isNotBlank() }
            ?: "xiangming-ai/WeChatBridge"
        buildConfigField("String", "UPDATE_CNB_REPO", "\"$cnbRepo\"")
    }

    signingConfigs {
        if (keystoreProperties != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // values-en 已补齐（A4.8）：缺译重新算 error，新增中文文案必须同时写英文。
        error += "MissingTranslation"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

// R8 打开后 Compose 插件会额外拉 compose-group-mapping 生成混淆映射（只用于 Android Studio
// 还原 Compose 组名）；离线构建拿不到它，release 栈另有 mapping.txt，这里关掉。
composeCompiler {
    includeComposeMappingFile.set(false)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// lint 规则类路径（只找依赖里打包的 lint.jar）不带 Android 平台属性，会把 material-icons-core
// 解析成 -desktop 变体；该变体不含 lint 规则也不进 APK，离线缓存里没有，排除即可。
configurations.matching { it.name.endsWith("LintChecksClasspath") }.configureEach {
    exclude(group = "androidx.compose.material", module = "material-icons-core-desktop")
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)

    // 中转站搜索栏的界面行为单测（Robolectric + Compose 语义树）。
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
