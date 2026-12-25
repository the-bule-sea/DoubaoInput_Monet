import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) {
        file.inputStream().use { load(it) }
    }
}

fun signingProp(propKey: String, envKey: String): String? {
    return localProps.getProperty(propKey) ?: System.getenv(envKey)
}

val ksFile = signingProp("signing.storeFile", "KEYSTORE_FILE")
val ksPassword = signingProp("signing.storePassword", "KEYSTORE_PASSWORD")
val ksAlias = signingProp("signing.keyAlias", "KEY_ALIAS")
val ksKeyPassword = signingProp("signing.keyPassword", "KEY_PASSWORD")
val hasReleaseSigning = !ksFile.isNullOrBlank() &&
    !ksPassword.isNullOrBlank() &&
    !ksAlias.isNullOrBlank() &&
    !ksKeyPassword.isNullOrBlank() &&
    file(ksFile).isFile

android {
    namespace = "com.monet.doubaoime.lsp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.monet.doubaoime.lsp"
        minSdk = 30
        targetSdk = 36
        versionCode = 6
        versionName = "1.0.5"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(ksFile!!)
                storePassword = ksPassword
                keyAlias = ksAlias
                keyPassword = ksKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
}
