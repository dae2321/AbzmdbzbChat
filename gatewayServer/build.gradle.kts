import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    jvm("server") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val commonMain by getting {
            kotlin.srcDirs("../composeApp/src/commonMain/kotlin")
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.material3)
                implementation(compose.ui)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
            }
        }
        val serverTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        val serverMain by getting {
            kotlin.srcDirs("src/serverMain/kotlin", "../composeApp/src/jvmSharedMain/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.okhttp)
                implementation(libs.rhino)
                implementation(libs.pdfbox)
                implementation("org.postgresql:postgresql:42.7.15")
            }
        }
    }
}

val linuxArm64Skiko by configurations.creating {
    // 只取 skiko 的 linux-arm64 原生库；其传递依赖（旧版 coroutines/stdlib）已在运行时 classpath 中
    isTransitive = false
}
dependencies {
    linuxArm64Skiko("org.jetbrains.skiko:skiko-awt-runtime-linux-arm64:0.9.22.2")
}

val serverCompilation = kotlin.targets.getByName("server").compilations.getByName("main")

tasks.register<JavaExec>("runServer") {
    group = "application"
    description = "在本机运行 Abzmdbzb Gateway 服务端桌面程序（开发验证）"
    dependsOn("serverMainClasses")
    mainClass.set("com.abzmdbzb.chat.server.ServerMainKt")
    classpath = files(serverCompilation.output.allOutputs, serverCompilation.runtimeDependencyFiles)
    workingDir = rootProject.projectDir
    (project.findProperty("serverDataDir") as String?)?.let {
        systemProperty("abzmdbzb.server.dataDir", it)
    }
}

tasks.register("stageServerLinuxArm64") {
    group = "distribution"
    description = "收集 Ubuntu arm64 网关服务端运行文件（不含压缩）"
    dependsOn("serverJar")
    doLast {
        val jarTask = tasks.named<Jar>("serverJar").get()
        val dist = layout.buildDirectory.dir("server-dist/AbzmdbzbGateway").get().asFile
        if (dist.exists()) dist.deleteRecursively()
        val libDir = File(dist, "lib").apply { mkdirs() }
        val binDir = File(dist, "bin").apply { mkdirs() }
        copy {
            from(jarTask.archiveFile.get().asFile)
            into(libDir)
        }
        val runtimeJars = serverCompilation.runtimeDependencyFiles ?: files()
        copy {
            from(runtimeJars) {
                exclude("skiko-awt-runtime-windows-x64-*.jar")
                exclude("skiko-awt-runtime-linux-*.jar")
            }
            into(libDir)
        }
        copy {
            from(linuxArm64Skiko.resolve())
            into(libDir)
        }
        val launch = File(binDir, "AbzmdbzbGateway")
        launch.writeText(
            """
            |#!/bin/sh
            |APP_HOME="${'$'}(cd "${'$'}(dirname "${'$'}0")/.." && pwd)"
            |if [ -x "${'$'}APP_HOME/jre/bin/java" ]; then
            |  JAVA="${'$'}APP_HOME/jre/bin/java"
            |else
            |  JAVA=java
            |fi
            |exec "${'$'}JAVA" -Xmx512m -Dfile.encoding=UTF-8 -cp "${'$'}APP_HOME/lib/*" com.abzmdbzb.chat.server.ServerMainKt "${'$'}@"
            |""".trimMargin()
        )
        launch.setExecutable(true)
        File(dist, "README.txt").writeText(
            "Abzmdbzb Gateway — Ubuntu arm64 网关服务端桌面程序\n\n" +
                "运行（需 Ubuntu 桌面环境 / X11 或 Wayland）：\n" +
                "  ./bin/AbzmdbzbGateway\n\n" +
                "默认监听 0.0.0.0:8787；客户端在「设置 → 连接网关」填入本机 IP 与端口。\n" +
                "命令行参数：--data-dir <目录> 可自定义数据目录（默认 ~/.abzmdbzb-gateway）；\n" +
                "  --import-legacy 从旧网关 PostgreSQL 导入上游密钥与模型后退出。\n" +
                "旧网关数据源默认读取 ~/Desktop/Abzmdbzb_Api/Abzmdbzb（可用 ABZ_LEGACY_DIR 覆盖）。\n" +
                "HTTP API：GET /api/health、GET /api/models、POST /api/chat。\n"
        )
        val jreProp = (project.findProperty("jreArm64Dir") as String?)?.let { File(it) }
        val jreDefault = File(rootProject.projectDir, "third_party/jre-linux-arm64")
        val jre = jreProp?.takeIf { it.isDirectory } ?: jreDefault.takeIf { it.isDirectory }
        if (jre != null) {
            copy {
                from(jre)
                into(File(dist, "jre"))
            }
            logger.lifecycle("已写入内置 arm64 JRE: ${jre.absolutePath}")
        } else {
            logger.lifecycle("未找到 arm64 JRE，可由系统 java 运行（请安装 OpenJDK 17+）")
        }
        logger.lifecycle("服务端暂存目录: ${dist.absolutePath}")
    }
}
