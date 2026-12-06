plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun resolveBuildSeq(): Int {
    val gitCount = runCatching {
        val proc = ProcessBuilder("git", "rev-list", "--count", "HEAD")
            .directory(project.rootDir.parentFile)
            .redirectErrorStream(true)
            .start()
        proc.inputStream.bufferedReader().readText().trim().toIntOrNull()
    }.getOrNull() ?: 0
    val runNum = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
    return maxOf(gitCount, runNum, 24)
}

val buildSeq = resolveBuildSeq()

android {
    namespace = "com.slidecast.studio"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.slidecast.studio"
        minSdk = 26
        targetSdk = 35
        versionCode = 100 + buildSeq
        versionName = "1.1.$buildSeq"
    }

    signingConfigs {
        val persistentKeystore = file("conveyorbelt.keystore")
        getByName("debug") {
            storeFile = persistentKeystore
            storePassword = "conveyorbelt123"
            keyAlias = "conveyorbelt"
            keyPassword = "conveyorbelt123"
        }
        create("release") {
            storeFile = persistentKeystore
            storePassword = "conveyorbelt123"
            keyAlias = "conveyorbelt"
            keyPassword = "conveyorbelt123"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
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

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
