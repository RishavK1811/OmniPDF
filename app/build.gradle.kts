import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProperties.load(it) }
}

fun compareNumericVersions(a: String, b: String): Int {
    val partsA = a.split('.', '-').map { it.toIntOrNull() }
    val partsB = b.split('.', '-').map { it.toIntOrNull() }
    val maxLen = maxOf(partsA.size, partsB.size)
    for (i in 0 until maxLen) {
        val pA = partsA.getOrNull(i)
        val pB = partsB.getOrNull(i)
        if (pA != null && pB != null) {
            if (pA != pB) return pA.compareTo(pB)
        } else if (pA != null) {
            return 1
        } else if (pB != null) {
            return -1
        }
    }
    return a.compareTo(b)
}

fun findLatestNdkDir(sdkDir: File?): File? {
    val ndkRoot = sdkDir?.let { File(it, "ndk") } ?: return null
    if (!ndkRoot.isDirectory) return null
    return ndkRoot.listFiles()
        ?.filter { it.isDirectory }
        ?.maxWithOrNull { a, b -> compareNumericVersions(a.name, b.name) }
}

val rustDir = rootProject.file("rust")
val rustHostReleaseDir = File(rustDir, "target/release")
val rustHostLibFile = File(rustHostReleaseDir, "libomnipdf_core.so")
val uniffiBindingsDir = layout.buildDirectory.dir("generated/source/uniffi/kotlin").get().asFile
val rustJniLibsDir = layout.buildDirectory.dir("generated/rustJniLibs").get().asFile

val userHome = System.getProperty("user.home") ?: ""
val cargoBinDir = if (userHome.isNotEmpty()) File(userHome, ".cargo/bin") else null
val resolvedCargo: String = System.getenv("CARGO")?.trim()?.takeIf { it.isNotEmpty() }
    ?: cargoBinDir?.let { File(it, "cargo") }?.takeIf { it.canExecute() }?.absolutePath
    ?: "cargo"

val resolvedCargoBinPath: String? = File(resolvedCargo).parentFile?.takeIf { it.isDirectory }?.absolutePath
    ?: cargoBinDir?.takeIf { it.isDirectory }?.absolutePath

val resolvedNdkDir: File? = System.getenv("ANDROID_NDK_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let { File(it) }
    ?.takeIf { it.isDirectory }
    ?: localProperties.getProperty("sdk.dir")?.trim()?.takeIf { it.isNotEmpty() }?.let { findLatestNdkDir(File(it)) }
    ?: userHome.takeIf { it.isNotEmpty() }?.let { findLatestNdkDir(File(it, "Android/Sdk")) }

val rustAbis = listOf("arm64-v8a", "armeabi-v7a")

val isReleaseOrBundleTask = gradle.startParameter.taskNames.any { taskName ->
    taskName.contains("Release", ignoreCase = true) ||
        taskName.contains("Bundle", ignoreCase = true)
}

android {
    namespace = "com.offlinepdf.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rishav.omnipdf"
        minSdk = 29
        targetSdk = 35
        versionCode = 12
        versionName = "2.3.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val storeFilePath = keystoreProperties.getProperty("storeFile")?.trim()
            if (!storeFilePath.isNullOrEmpty()) {
                storeFile = rootProject.file(storeFilePath)
            }
            storePassword = keystoreProperties.getProperty("storePassword")
            keyAlias = keystoreProperties.getProperty("keyAlias")
            keyPassword = keystoreProperties.getProperty("keyPassword")
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    splits {
        abi {
            isEnable = isReleaseOrBundleTask
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    androidResources {
        localeFilters += "en"
    }

    sourceSets {
        getByName("main") {
            jniLibs.directories.add(rustJniLibsDir.absolutePath)
            kotlin.directories.add(uniffiBindingsDir.absolutePath)
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.jvmArgs("--enable-native-access=ALL-UNNAMED")
                it.systemProperty("jna.library.path", rustHostReleaseDir.absolutePath)
                val existingJavaLibPath = System.getProperty("java.library.path")
                val combinedJavaLibPath = if (existingJavaLibPath.isNullOrBlank()) {
                    rustHostReleaseDir.absolutePath
                } else {
                    "$existingJavaLibPath${File.pathSeparator}${rustHostReleaseDir.absolutePath}"
                }
                it.systemProperty("java.library.path", combinedJavaLibPath)
            }
        }
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "DebugProbesKt.bin",
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/ASL2.0",
                "META-INF/androidx/**/LICENSE.txt",
                "META-INF/*.version",
                "META-INF/proguard/*",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    constraints {
        implementation("org.bouncycastle:bcprov-jdk15to18:1.87") {
            because("Patch 12 BouncyCastle CVEs from transitive 1.72")
        }
        implementation("org.bouncycastle:bcpkix-jdk15to18:1.87") {
            because("Patch BouncyCastle PKIX CVEs and align with bcprov 1.87")
        }
        implementation("org.bouncycastle:bcutil-jdk15to18:1.87") {
            because("Keep BouncyCastle utility artifacts aligned at 1.87")
        }
    }

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.leakcanary.android)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.pdfbox.android)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.profileinstaller)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.kotlinx.coroutines.test)

    implementation("net.java.dev.jna:jna:5.19.1@aar")
    testImplementation("net.java.dev.jna:jna:5.19.1")
}

val rustMinSdk = android.defaultConfig.minSdk
    ?: error("android.defaultConfig.minSdk must be set for cargo-ndk")

val rustPathEnv: String = listOfNotNull(resolvedCargoBinPath, System.getenv("PATH"))
    .filter { it.isNotEmpty() }
    .joinToString(File.pathSeparator)

val buildRustHost = tasks.register<Exec>("buildRustHost") {
    group = "rust"
    description = "Builds omnipdf-core cdylib for the host Linux platform (JVM unit tests & UniFFI bindgen)."
    workingDir = rustDir
    environment("PATH", rustPathEnv)
    // Preserve UNIFFI_META_* symbols on the host cdylib so uniffi-bindgen can inspect it;
    // Android release builds keep profile.release strip = "symbols".
    environment("CARGO_PROFILE_RELEASE_STRIP", "none")
    commandLine(resolvedCargo, "build", "-p", "omnipdf-core", "--release")

    inputs.files(
        fileTree(rustDir) {
            include(
                "Cargo.toml",
                "Cargo.lock",
                ".cargo/**",
                "omnipdf-core/Cargo.toml",
                "omnipdf-core/src/**"
            )
        }
    )
    inputs.property("hostStrip", "none")
    outputs.file(rustHostLibFile)
}

val generateUniffiBindings = tasks.register<Exec>("generateUniffiBindings") {
    group = "rust"
    description = "Generates Kotlin UniFFI bindings from the host omnipdf-core cdylib."
    dependsOn(buildRustHost)
    workingDir = rustDir
    environment("PATH", rustPathEnv)
    commandLine(
        resolvedCargo,
        "run",
        "-p",
        "uniffi-bindgen",
        "--",
        "generate",
        "--library",
        rustHostLibFile.absolutePath,
        "--language",
        "kotlin",
        "--no-format",
        "--out-dir",
        uniffiBindingsDir.absolutePath
    )

    inputs.file(rustHostLibFile)
    inputs.files(
        fileTree(rustDir) {
            include(
                "Cargo.toml",
                "Cargo.lock",
                "uniffi-bindgen/Cargo.toml",
                "uniffi-bindgen/src/**"
            )
        }
    )
    outputs.dir(uniffiBindingsDir)
}

val rustNdkPathString = resolvedNdkDir?.absolutePath
val buildRustAndroid = tasks.register<Exec>("buildRustAndroid") {
    group = "rust"
    description = "Cross-compiles omnipdf-core for Android ABIs via cargo-ndk."
    workingDir = rustDir
    environment("PATH", rustPathEnv)
    if (rustNdkPathString != null) {
        environment("ANDROID_NDK_HOME", rustNdkPathString)
    }

    val args = mutableListOf(resolvedCargo, "ndk")
    rustAbis.forEach { abi ->
        args.add("-t")
        args.add(abi)
    }
    args.addAll(
        listOf(
            "--platform",
            rustMinSdk.toString(),
            "-o",
            rustJniLibsDir.absolutePath,
            "build",
            "-p",
            "omnipdf-core",
            "--release"
        )
    )
    commandLine(args)

    doFirst {
        if (rustNdkPathString == null) {
            throw GradleException(
                "Android NDK not found. Set ANDROID_NDK_HOME or install an NDK under <sdk.dir>/ndk/."
            )
        }
    }

    inputs.files(
        fileTree(rustDir) {
            include(
                "Cargo.toml",
                "Cargo.lock",
                ".cargo/**",
                "omnipdf-core/Cargo.toml",
                "omnipdf-core/src/**"
            )
        }
    )
    inputs.property("minSdk", rustMinSdk)
    inputs.property("abis", rustAbis)
    inputs.property("ndkDir", rustNdkPathString ?: "")
    outputs.dir(rustJniLibsDir)
}

tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    dependsOn(generateUniffiBindings)
}
tasks.matching { it.name.startsWith("ksp") && it.name.endsWith("Kotlin") }.configureEach {
    dependsOn(generateUniffiBindings)
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(buildRustAndroid)
}
tasks.matching { it.name.startsWith("test") && it.name.endsWith("UnitTest") }.configureEach {
    dependsOn(buildRustHost)
}
