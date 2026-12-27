param(
    [switch]$SkipBuild,
    [string]$JavaHome
)

$ErrorActionPreference = 'Stop'

function Get-JavaMajor([string]$javaHomePath) {
    if (-not $javaHomePath) { return 0 }
    $java = Join-Path $javaHomePath 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $java)) { return 0 }
    $out = (& $java -version 2>&1 | Out-String)
    if ($out -match 'version "(\d+)(?:\.(\d+))?') {
        $major = [int]$Matches[1]
        if ($major -eq 1 -and $Matches[2]) { $major = [int]$Matches[2] }
        return $major
    }
    return 0
}

$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$gradleFile = Join-Path $projectRoot 'composeApp\build.gradle.kts'
$nsiFile = Join-Path $PSScriptRoot 'windows-installer.nsi'
$appDir = Join-Path $projectRoot 'composeApp\build\compose\binaries\main\app\YunRuan'

$versionMatch = Select-String -Path $gradleFile -Pattern 'packageVersion\s*=\s*"([^"]+)"' | Select-Object -First 1
if (-not $versionMatch) {
    throw "未能在 composeApp/build.gradle.kts 中找到 packageVersion"
}
$version = $versionMatch.Matches[0].Groups[1].Value

if (-not $SkipBuild) {
    # Gradle 需要 JDK 17+；系统 JAVA_HOME 若是 Java 8，自动尝试 .jdks 下的 JetBrains Runtime 或 Android Studio 自带 JBR
    $candidates = @()
    if ($JavaHome) { $candidates += $JavaHome }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $jdksRoot = Join-Path $env:USERPROFILE '.jdks'
    if (Test-Path -LiteralPath $jdksRoot) {
        $candidates += (Get-ChildItem -LiteralPath $jdksRoot -Directory | Sort-Object Name -Descending | ForEach-Object FullName)
    }
    $candidates += @(
        (Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr'),
        (Join-Path $env:ProgramFiles 'Android\Android Studio\jbr')
    )
    $selectedJava = $null
    foreach ($candidate in $candidates) {
        if ((Get-JavaMajor $candidate) -ge 17) {
            $selectedJava = $candidate
            break
        }
    }
    if (-not $selectedJava) {
        throw "未找到 JDK 17+。请设置 JAVA_HOME，或通过 -JavaHome 指定 JDK 路径。"
    }

    $oldJavaHome = $env:JAVA_HOME
    $env:JAVA_HOME = $selectedJava
    Push-Location $projectRoot
    try {
        & (Join-Path $projectRoot 'gradlew.bat') ':composeApp:createDistributable'
        if ($LASTEXITCODE -ne 0) {
            throw "gradlew :composeApp:createDistributable 失败，退出码 $LASTEXITCODE"
        }
    } finally {
        Pop-Location
        $env:JAVA_HOME = $oldJavaHome
    }
}

if (-not (Test-Path (Join-Path $appDir 'YunRuan.exe'))) {
    throw "未找到桌面应用目录 $appDir，请先执行 :composeApp:createDistributable（或去掉 -SkipBuild）"
}

$makensis = Join-Path $projectRoot 'build\nsis\nsis-3.10\makensis.exe'
if (-not (Test-Path $makensis)) {
    $cmd = Get-Command makensis.exe -ErrorAction SilentlyContinue
    if ($cmd) {
        $makensis = $cmd.Source
    } else {
        throw "未找到 makensis.exe。请将 NSIS 3 解压到 build\nsis\nsis-3.10，或把 makensis.exe 加入 PATH。"
    }
}

$outputFile = Join-Path $projectRoot "build\release\YunRuan-$version-windows-x64-setup.exe"
New-Item -ItemType Directory -Force (Split-Path -Parent $outputFile) | Out-Null
# 旧安装包经过完整性修复后可能无法被低完整性的 makensis 覆盖，先删除
Remove-Item -LiteralPath $outputFile -Force -ErrorAction SilentlyContinue

# NSIS 在部分 Windows 环境会把临时文件映射到默认 TEMP，遇到权限/重定向问题时改用项目内目录
$nsisTmp = Join-Path $projectRoot 'build\nsis_tmp'
New-Item -ItemType Directory -Force $nsisTmp | Out-Null
$oldTemp = $env:TEMP
$oldTmp = $env:TMP
try {
    $env:TEMP = $nsisTmp
    $env:TMP = $nsisTmp
    & $makensis "/DPROJECT_ROOT=$projectRoot" "/DAPP_VERSION=$version" $nsiFile
    if ($LASTEXITCODE -ne 0) {
        throw "makensis 打包失败，退出码 $LASTEXITCODE"
    }
} finally {
    $env:TEMP = $oldTemp
    $env:TMP = $oldTmp
}

$item = Get-Item -LiteralPath $outputFile

# 部分工作区目录带 Low 完整性标签，直接生成的 exe 会被 Windows 以低完整性运行，导致无法创建快捷方式和注册表项。
# 先复制到同盘的默认临时目录（继承中等完整性），再移回发布目录，使安装包保留正常完整性。
$tempRoot = [IO.Path]::GetPathRoot($env:TEMP)
$outRoot = [IO.Path]::GetPathRoot($item.FullName)
if ($tempRoot -eq $outRoot) {
    $staging = Join-Path $env:TEMP ("YunRuan-setup-" + [guid]::NewGuid().ToString('N') + ".exe")
    Copy-Item -LiteralPath $item.FullName -Destination $staging -Force
    Remove-Item -LiteralPath $item.FullName -Force
    Move-Item -LiteralPath $staging -Destination $item.FullName -Force
    $item = Get-Item -LiteralPath $outputFile
}

Write-Output ("安装包已生成: {0} ({1:N1} MB)" -f $item.FullName, ($item.Length / 1MB))