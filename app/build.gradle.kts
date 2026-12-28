import java.util.Properties
import java.util.zip.ZipFile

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
        versionCode = 4
        versionName = "2.1"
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

    // Comprimidas, las bibliotecas ocupan bastante menos al bajar el APK; instalado ocupa lo mismo.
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

/**
 * Mete en el APK el perfil de baseline-prof.txt donde Android 15 lo busca al instalar, venga de donde venga
 * el APK: así el teclado ya está compilado desde el primer minuto. El que pone el plugin (assets/dexopt)
 * solo lo leen las tiendas y la biblioteca profileinstaller, que aquí no está.
 */
abstract class EmbedProfile : DefaultTask() {
    /** Lo que genera compileReleaseArtProfile: en la carpeta 0, el formato de Android 12 en adelante. */
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val metadata: DirectoryProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun embed() {
        val profile = ZipFile(metadata.file("0/.dm").get().asFile).use { it.getInputStream(it.getEntry("primary.prof")).readBytes() }
        check(String(profile, 0, 8, Charsets.ISO_8859_1) == "pro\u0000015\u0000") { "El perfil no está en el formato que lee Android 15" }
        assets.file("art-profile/baseline.prof").get().asFile.apply { parentFile.mkdirs() }.writeBytes(profile)
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val embed = tasks.register<EmbedProfile>("embedReleaseProfile") {
        dependsOn("compileReleaseArtProfile")
        metadata.set(layout.buildDirectory.dir("intermediates/dex_metadata_directory/release/compileReleaseArtProfile"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(embed, EmbedProfile::assets)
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
