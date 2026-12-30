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

# 部分工作区目录（如带 Low 完整性标签的办公目录）会让安装包继承 Low Mandatory Level，
# 运行时 NSIS 无法向临时目录写入解压文件并报 “Error writing temporary file”。
# 这里额外在系统临时目录生成一份具备正常完整性的可运行副本，供本机测试与发布上传。
$safeDir = Join-Path $env:TEMP "YunRuan-Releases\v$version"
New-Item -ItemType Directory -Force -Path $safeDir | Out-Null
$safeOutput = Join-Path $safeDir $item.Name
Remove-Item -LiteralPath $safeOutput -Force -ErrorAction SilentlyContinue
Copy-Item -LiteralPath $item.FullName -Destination $safeOutput -Force
$safeItem = Get-Item -LiteralPath $safeOutput

Write-Output ("安装包已生成: {0} ({1:N1} MB)" -f $item.FullName, ($item.Length / 1MB))
Write-Output ("可直接运行副本: {0} ({1:N1} MB)" -f $safeItem.FullName, ($safeItem.Length / 1MB))