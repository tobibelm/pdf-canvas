plugins {
    id("com.android.application")
}

android {
    namespace = "de.belm.pdfcanvas"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.belm.pdfcanvas"
        minSdk = 29          // MatePad Pro 2019 = Android 10
        targetSdk = 36
        versionCode = 146
        versionName = "0.41.2"
    }

    // Fester Schlüssel im Projekt (keystore/pdf-canvas.keystore): Updates lassen sich von jedem Rechner aus
    // über die installierte App spielen. Die Datei sichern – ohne sie geht ein Update nur nach Deinstallieren.
    signingConfigs {
        create("app") {
            storeFile = rootProject.file("keystore/pdf-canvas.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("app")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("app")
            // nur ARM (Tablets/Handys): die Handschrift-Bibliothek gibt es sonst noch für x86 – spart ~20 MB
            // -PallAbis: dieselbe Release-APK auch für den x86-Emulator (zum Testen)
            if (!project.hasProperty("allAbis")) ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Tests auf dem Rechner (Robolectric): Speichern, Export und Rundweg über fremde Programme – laufen vor jedem Release-Build mit
    testOptions { unitTests { isIncludeAndroidResources = true } }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.kotlin_module")
    }
}

dependencies {
    // Apache 2.0 – nur fuer den Export (Seite verbreitern + Vektortinte schreiben)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Apache 2.0 – Stift ohne Verzögerung: Front-Buffer-Rendering + Bewegungsvorhersage
    implementation("androidx.graphics:graphics-core:1.0.4")
    implementation("androidx.input:input-motionprediction:1.0.1")
    // Huawei – Stift-Vorhersage aus dem System (ab EMUI 11 / HarmonyOS 2), sonst ohne Wirkung
    implementation("com.huawei.stylus:penengine:11.1.0.300")
    // Apache 2.0 – WebDAV für den Nextcloud-Sync (PROPFIND/MKCOL kann HttpURLConnection nicht)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Apache 2.0 – FileProvider für Kamera-Fotos
    implementation("androidx.core:core:1.13.1")
    // ML Kit Digital Ink – Handschrift erkennen, läuft auf dem Gerät; Sprachmodell (~20 MB) wird einmal geladen
    implementation("com.google.mlkit:digital-ink-recognition:18.1.0")
    // Übersetzer: Sprachpakete werden bei Bedarf geladen und laufen dann offline; Sprache erkennen ist eingebaut
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}

tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn("testDebugUnitTest") }

// Fertige Release-APK nach pdf-canvas/apk/ legen – dort liegt immer genau eine, die neueste, mit Version im Namen
// („pdf-canvas-0.25.0-72.apk“). Ältere werden dabei entfernt. Der Ordner wird mit eingecheckt (zum Herunterladen von GitHub).
val apkVersion = "${android.defaultConfig.versionName}-${android.defaultConfig.versionCode}"
val apkDir = rootProject.layout.projectDirectory.dir("../apk")
val apkCleanOld = tasks.register<Delete>("apkAlteEntfernen") {
    delete(fileTree(apkDir) { include("*.apk"); exclude("pdf-canvas-$apkVersion.apk") })
}
val apkVersioned = tasks.register<Copy>("apkMitVersion") {
    dependsOn(apkCleanOld)
    from(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    into(apkDir)
    rename("app-release.apk", "pdf-canvas-$apkVersion.apk")
}
tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(apkVersioned) }
