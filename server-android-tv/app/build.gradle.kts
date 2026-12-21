import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.sendtotv.server"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.sendtotv.server"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 4
        versionName = "1.3.0"
    }

    // Release-подпись: ключ лежит в keystore/, пароли — в keystore.properties (оба файла не
    // распространять и обязательно сохранить копию: без ключа обновления не установятся поверх).
    val ksProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    signingConfigs {
        if (ksProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 не включаем: APK ставится вручную, а сжатие требует полного перепрогона на ТВ
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.recyclerview)
    implementation(libs.constraintlayout)
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime)
    implementation(libs.nanohttpd)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.coil)
    implementation(libs.webkit)
    implementation(libs.zxing)
    implementation(libs.exifinterface)
}

// Only translate bundled templates. User files, titles and addresses are never rewritten.
val webTemplates = fileTree("src/main/assets/web") { include("*.js", "*.html") }
val translations = file("src/main/web-en.tsv")
val localizedAssets = layout.buildDirectory.dir("generated/localizedAssets")
val englishWeb by tasks.registering {
    inputs.files(webTemplates, translations)
    outputs.dir(localizedAssets)
    doLast {
        val dictionary = translations.readLines().associate {
            it.substringBefore('\t') to it.substringAfter('\t')
        }
        val pattern = dictionary.keys.sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }.toRegex()
        val out = localizedAssets.get().dir("web-en").asFile.apply { mkdirs() }
        webTemplates.forEach { src ->
            val translated = pattern.replace(src.readText()) { dictionary.getValue(it.value) }
            out.resolve(src.name).writeText(translated)
        }
    }
}
android.sourceSets.getByName("main").assets.srcDir(localizedAssets)
tasks.named("preBuild") { dependsOn(englishWeb) }
