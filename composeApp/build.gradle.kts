import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val commonMain by getting {
            kotlin.srcDirs("../shared/src/commonMain/kotlin")
        }
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.core)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.okhttp)
            implementation(libs.rhino)
            implementation(libs.pdfbox.android)
        }
        val desktopMain by getting {
            kotlin.srcDirs("src/jvmSharedMain/kotlin", "../shared/src/jvmSharedMain/kotlin")
        }
        desktopMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.okhttp)
            implementation(libs.rhino)
            implementation(libs.pdfbox)
        }
    }
}

android {
    namespace = "com.abzmdbzb.chat"
    compileSdk = libs.versions.androidCompileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.abzmdbzb.chat"
        minSdk = libs.versions.androidMinSdk.get().toInt()
        targetSdk = libs.versions.androidTargetSdk.get().toInt()
        versionCode = 27
        versionName = "1.8.1"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    val isolatedDir = layout.buildDirectory.dir("tmp/$name/app-data").get().asFile.absolutePath
    systemProperty("abzmdbzb.dataDir", isolatedDir)
    systemProperty("abzmdbzb.dataDir.isolated", "true")
}

compose.desktop {
    application {
        mainClass = "com.abzmdbzb.chat.MainKt"
        nativeDistributions {
            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi)
            packageName = "YunRuan"
            packageVersion = "1.8.1"
            description = "YunRuan - remote gateway multi-model desktop client"
            vendor = "YunRuan"
            windows {
                iconFile.set(project.file("src/desktopMain/resources/app-icon.ico"))
                menuGroup = "YunRuan"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6d4a2f1e-9b7c-4c3a-8f2e-1a5d7c9b3e21"
            }
        }
    }
}






