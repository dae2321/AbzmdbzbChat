; YunRuan Windows 安装包脚本（NSIS 3.x）
; 由 tools/build_windows_installer.ps1 调用并传入 PROJECT_ROOT / APP_VERSION。
; 也可手动执行：
;   makensis.exe /DPROJECT_ROOT=<仓库根目录> /DAPP_VERSION=1.5.0 tools\windows-installer.nsi

Unicode true
!include "MUI2.nsh"
!include "LogicLib.nsh"

!ifndef PROJECT_ROOT
  !error "PROJECT_ROOT is required, e.g. /DPROJECT_ROOT=E:\User\AiWork\AbzmdbzbChat"
!endif
!ifndef APP_VERSION
  !error "APP_VERSION is required, e.g. /DAPP_VERSION=1.5.0"
!endif

!define APP_NAME "YunRuan"
!define APP_ID "YunRuan"
!define APP_EXE "YunRuan.exe"
!define APP_PUBLISHER "YunRuan"

!define SOURCE_DIR "${PROJECT_ROOT}\composeApp\build\compose\binaries\main\app\YunRuan"
!define ICON_FILE "${PROJECT_ROOT}\composeApp\src\desktopMain\resources\app-icon.ico"
!define OUTPUT_NAME "YunRuan-${APP_VERSION}-windows-x64-setup.exe"
!define OUTPUT_FILE "${PROJECT_ROOT}\build\release\${OUTPUT_NAME}"

Name "${APP_NAME}"
Caption "${APP_NAME} ${APP_VERSION} 安装程序"
BrandingText "${APP_NAME} ${APP_VERSION}"
OutFile "${OUTPUT_FILE}"
InstallDir "D:\${APP_ID}"
InstallDirRegKey HKCU "Software\${APP_ID}" "InstallDir"
RequestExecutionLevel user
ShowInstDetails show
ShowUninstDetails show

SetCompressor /SOLID lzma
SetCompressorDictSize 32

Icon "${ICON_FILE}"
UninstallIcon "${ICON_FILE}"

VIProductVersion "${APP_VERSION}.0"
VIAddVersionKey /LANG=2052 "ProductName" "${APP_NAME}"
VIAddVersionKey /LANG=2052 "ProductVersion" "${APP_VERSION}"
VIAddVersionKey /LANG=2052 "FileDescription" "${APP_NAME} 安装程序"
VIAddVersionKey /LANG=2052 "FileVersion" "${APP_VERSION}"
VIAddVersionKey /LANG=2052 "CompanyName" "${APP_PUBLISHER}"
VIAddVersionKey /LANG=2052 "LegalCopyright" "${APP_PUBLISHER}"
VIAddVersionKey /LANG=2052 "OriginalFilename" "${OUTPUT_NAME}"

!define MUI_ICON "${ICON_FILE}"
!define MUI_UNICON "${ICON_FILE}"
!define MUI_ABORTWARNING

!define MUI_FINISHPAGE_RUN "$INSTDIR\${APP_EXE}"
!define MUI_FINISHPAGE_RUN_TEXT "运行 ${APP_NAME}"
!define MUI_FINISHPAGE_RUN_NOTCHECKED

!insertmacro MUI_PAGE_WELCOME
!define MUI_PAGE_CUSTOMFUNCTION_LEAVE ValidateInstallDir
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "SimpChinese"

; 查找第一个存在的非 C 盘分区，作为默认安装盘
!macro YunRuanTryDrive LETTER
  ${If} $R0 == 0
    IfFileExists "${LETTER}:\*.*" 0 +3
      StrCpy $INSTDIR "${LETTER}:\${APP_ID}"
      StrCpy $R0 1
  ${EndIf}
!macroend

Function .onInit
  ; 安装目录禁止位于 C 盘；旧版若安装在 C 盘，升级时自动切换到其它可用磁盘
  StrCpy $R0 $INSTDIR 2
  ${If} $R0 == "C:"
  ${OrIf} $R0 == "c:"
  ${OrIf} $R0 == ""
    StrCpy $R0 0
    !insertmacro YunRuanTryDrive D
    !insertmacro YunRuanTryDrive E
    !insertmacro YunRuanTryDrive F
    !insertmacro YunRuanTryDrive G
    !insertmacro YunRuanTryDrive H
    !insertmacro YunRuanTryDrive I
    !insertmacro YunRuanTryDrive J
    !insertmacro YunRuanTryDrive K
    !insertmacro YunRuanTryDrive L
    !insertmacro YunRuanTryDrive M
    !insertmacro YunRuanTryDrive N
    !insertmacro YunRuanTryDrive O
    !insertmacro YunRuanTryDrive P
    !insertmacro YunRuanTryDrive Q
    !insertmacro YunRuanTryDrive R
    !insertmacro YunRuanTryDrive S
    !insertmacro YunRuanTryDrive T
    !insertmacro YunRuanTryDrive U
    !insertmacro YunRuanTryDrive V
    !insertmacro YunRuanTryDrive W
    !insertmacro YunRuanTryDrive X
    !insertmacro YunRuanTryDrive Y
    !insertmacro YunRuanTryDrive Z
    ${If} $R0 == 0
      MessageBox MB_OK|MB_ICONSTOP "安装目录不能位于 C 盘，且未检测到其它可用磁盘。请先准备一个非 C 盘分区后再安装。"
      Abort
    ${EndIf}
  ${EndIf}
FunctionEnd

Function ValidateInstallDir
  StrCpy $R0 $INSTDIR 2
  ${If} $R0 == "C:"
  ${OrIf} $R0 == "c:"
    MessageBox MB_OK|MB_ICONEXCLAMATION "安装目录不能位于 C 盘，请选择其它磁盘。"
    Abort
  ${EndIf}
FunctionEnd

Section "安装 ${APP_NAME}" SecInstall
  SectionIn RO
  SetShellVarContext current
  SetOutPath "$INSTDIR"
  SetOverwrite on
  File /r "${SOURCE_DIR}\*.*"
  File /oname=app-icon.ico "${ICON_FILE}"

  WriteRegStr HKCU "Software\${APP_ID}" "InstallDir" "$INSTDIR"
  WriteUninstaller "$INSTDIR\uninstall.exe"

  ; 快捷方式直接指向随包附带的 ico，避免系统图标缓存导致显示空白图标
  CreateDirectory "$SMPROGRAMS\${APP_NAME}"
  CreateShortcut "$SMPROGRAMS\${APP_NAME}\${APP_NAME}.lnk" "$INSTDIR\${APP_EXE}" "" "$INSTDIR\app-icon.ico" 0 SW_SHOWNORMAL "" "${APP_NAME}"
  CreateShortcut "$DESKTOP\${APP_NAME}.lnk" "$INSTDIR\${APP_EXE}" "" "$INSTDIR\app-icon.ico" 0 SW_SHOWNORMAL "" "${APP_NAME}"

  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "DisplayName" "${APP_NAME}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "DisplayVersion" "${APP_VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "Publisher" "${APP_PUBLISHER}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "DisplayIcon" "$INSTDIR\app-icon.ico"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "UninstallString" '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "QuietUninstallString" '"$INSTDIR\uninstall.exe" /S'
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}" "NoRepair" 1
SectionEnd

Section "Uninstall"
  SetShellVarContext current
  Delete "$DESKTOP\${APP_NAME}.lnk"
  Delete "$SMPROGRAMS\${APP_NAME}\${APP_NAME}.lnk"
  RMDir "$SMPROGRAMS\${APP_NAME}"

  ; 只清理程序文件，保留安装目录下的 data（配置、会话、插件与默认工作区）
  ClearErrors
  FindFirst $0 $1 "$INSTDIR\*"
  IfErrors uninstall_finished
  uninstall_loop:
    StrCmp $1 "" uninstall_finished
    StrCmp $1 "." uninstall_next
    StrCmp $1 ".." uninstall_next
    StrCmp $1 "data" uninstall_next
    IfFileExists "$INSTDIR\$1\*.*" 0 uninstall_delete_file
      RMDir /r "$INSTDIR\$1"
      Goto uninstall_next
    uninstall_delete_file:
      Delete "$INSTDIR\$1"
    uninstall_next:
    FindNext $0 $1
    Goto uninstall_loop
  uninstall_finished:
  FindClose $0
  RMDir "$INSTDIR"

  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\${APP_ID}"
  DeleteRegKey HKCU "Software\${APP_ID}"
SectionEnd