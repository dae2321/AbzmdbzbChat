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
            kotlin.srcDirs("../shared/src/commonMain/kotlin")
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
            kotlin.srcDirs("src/serverMain/kotlin", "../shared/src/jvmSharedMain/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.okhttp)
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
    description = "在本机运行 YunRuan Gateway 服务端桌面程序（开发验证）"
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
        File(dist, "abzmdbzb-gateway.service").writeText(
            """
            |[Unit]
            |Description=YunRuan Gateway
            |After=network.target
            |
            |[Service]
            |Type=simple
            |ExecStart=%h/.local/opt/AbzmdbzbGateway/bin/AbzmdbzbGateway --headless --data-dir %h/.abzmdbzb-gateway
            |SuccessExitStatus=143
            |Restart=on-failure
            |RestartSec=5
            |TimeoutStopSec=20
            |UMask=0077
            |
            |[Install]
            |WantedBy=default.target
            |""".trimMargin()
        )
        File(dist, "README.txt").writeText(
            """
            |YunRuan Gateway · Ubuntu arm64
            |
            |先在独立数据目录验证。已有部署请先核对数据目录、端口、旧网关路径、访问令牌及运行账号。
            |新目录且无配置时，无窗口模式只监听 127.0.0.1 的 8787 端口。已有 server_config.json 时沿用其中的配置。
            |以下命令均可追加 --data-dir <目录>，默认使用 ~/.abzmdbzb-gateway。
            |
            |  ./bin/AbzmdbzbGateway --headless   无窗口运行，用 SIGTERM 正常停止
            |  ./bin/AbzmdbzbGateway --status     查询本机健康状态，不触发模型调用
            |  ./bin/AbzmdbzbGateway --manage     管理窗口，查看状态和调整已有 Auto 路由
            |  ./bin/AbzmdbzbGateway              服务在运行时接入管理窗口，否则启动原完整桌面程序
            |  ./bin/AbzmdbzbGateway --import-legacy   服务停止后，按需导入旧网关上游
            |
            |管理窗口和完整桌面程序需要图形环境。关闭管理窗口不影响常驻服务。
            |完整桌面程序默认监听 0.0.0.0 的 8787 端口，供其他设备使用前请设置访问令牌和网络访问范围。
            |首次配置渠道及密钥请使用完整桌面程序。旧网关路径可用 ABZ_LEGACY_DIR 指定。
            |
            |随包的 abzmdbzb-gateway.service 是可选的 systemd 用户服务模板，解压不自动安装。
            |模板假定程序在 ~/.local/opt/AbzmdbzbGateway。核对路径后将模板放入 ~/.config/systemd/user/。
            |  systemctl --user daemon-reload
            |  systemctl --user enable --now abzmdbzb-gateway.service
            |  systemctl --user status abzmdbzb-gateway.service
            |  systemctl --user disable --now abzmdbzb-gateway.service
            |需要在用户未登录时启动服务的主机，请由管理员核对该用户的 linger 设置。
            |回退前先停用服务，用原版本及备份数据恢复。禁止两个版本同时使用同一数据目录。
            |
            |健康检查 GET /api/health。模型列表 GET /api/models。对话 POST /api/chat。
            |短时续传使用 POST /api/chat/replay。过期、断流或服务重启后从客户端检查点继续。
            |请求诊断保存在数据目录的 requests.log 和 requests.log.1。进程日志由服务管理器接收。
            |""".trimMargin()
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
