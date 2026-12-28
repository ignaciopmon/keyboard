import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma propia si existe keystore.properties (ver README); si no, la de depuración.
val signingProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "io.github.ignaciopmon.meaculpa"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.ignaciopmon.meaculpa"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // El motor de traducción pesa unos 15 MB por procesador. El emulador, solo con -PemuladorX86.
        ndk.abiFilters += listOf("arm64-v8a", "armeabi-v7a") + if (project.hasProperty("emuladorX86")) listOf("x86_64") else emptyList()
    }

    signingConfigs {
        if (signingProps.isNotEmpty()) {
            create("own") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Misma firma que la versión final: se puede pasar de una a otra sin desinstalar.
            signingConfigs.findByName("own")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
        }
    }

    // Comprimido, el APK baja de 29 MB a 14; instalado ocupa lo mismo.
    packaging.jniLibs.useLegacyPackaging = true
    // Las bibliotecas traen sus textos en ochenta idiomas.
    androidResources.localeFilters += "es"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                it.maxParallelForks = 3
                // Los trazos de personas de verdad no van en el repositorio.
                for (name in listOf("trazos", "frases")) providers.systemProperty(name).orNull?.let { value -> it.systemProperty(name, value) }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.annotation:annotation:1.9.1")
    // Con la versión fijada: proguard-rules.pro quita la telemetría por el nombre interno de cada clase.
    implementation("com.google.mlkit:translate:17.0.3") {
        exclude(group = "androidx.appcompat")
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
