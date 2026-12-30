package com.abzmdbzb.chat.ui

import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager

actual val supportsFileDialogs: Boolean = true

actual fun pickDirectoryDialog(title: String, initialPath: String): PickDirectoryResult {
    if (isWindows()) {
        pickWindowsDirectory(title, initialPath)?.let { return it }
    }
    return pickWithSwing(title, initialPath)
}

private fun isWindows(): Boolean =
    System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

/**
 * Windows 11 现代系统文件夹选择框。
 *
 * 通过系统 PowerShell 调用 Shell 的 IFileOpenDialog（FOS_PICKFOLDERS），得到资源管理器风格、
 * 深色主题的现代选择窗口；无法启动 PowerShell 时返回 null，由调用方回落到 Swing 文件选择框。
 */
private fun pickWindowsDirectory(title: String, initialPath: String): PickDirectoryResult? {
    val script = """
        ${'$'}ErrorActionPreference = 'Stop'
        [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
        Add-Type -Language CSharp -TypeDefinition @"
        using System;
        using System.IO;
        using System.Runtime.InteropServices;

        namespace AbzNativePicker {
            [ComImport, Guid("42f85136-db7e-439c-85f1-e4075d135fc8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
            internal interface IFileDialog {
                [PreserveSig] int Show(IntPtr parent);
                void SetFileTypes(uint cFileTypes, IntPtr rgFilterSpec);
                void SetFileTypeIndex(uint iFileType);
                void GetFileTypeIndex(out uint piFileType);
                void Advise(IntPtr pfde, out uint pdwCookie);
                void Unadvise(uint dwCookie);
                void SetOptions(uint fos);
                void GetOptions(out uint pfos);
                void SetDefaultFolder(IShellItem psi);
                void SetFolder(IShellItem psi);
                void GetFolder(out IShellItem ppsi);
                void GetCurrentSelection(out IShellItem ppsi);
                void SetFileName([MarshalAs(UnmanagedType.LPWStr)] string pszName);
                void GetFileName([MarshalAs(UnmanagedType.LPWStr)] out string pszName);
                void SetTitle([MarshalAs(UnmanagedType.LPWStr)] string pszTitle);
                void SetOkButtonLabel([MarshalAs(UnmanagedType.LPWStr)] string pszText);
                void SetFileNameLabel([MarshalAs(UnmanagedType.LPWStr)] string pszLabel);
                void GetResult(out IShellItem ppsi);
                void AddPlace(IShellItem psi, int fdap);
                void SetDefaultExtension([MarshalAs(UnmanagedType.LPWStr)] string pszDefaultExtension);
                void Close(int hr);
                void SetClientGuid(ref Guid guid);
                void ClearClientData();
                void SetFilter(IntPtr pFilter);
            }

            [ComImport, Guid("43826D1E-E718-42EE-BC55-A1E261C37BFE"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
            internal interface IShellItem {
                void BindToHandler(IntPtr pbc, ref Guid bhid, ref Guid riid, out IntPtr ppv);
                void GetParent(out IShellItem ppsi);
                void GetDisplayName(uint sigdnName, [MarshalAs(UnmanagedType.LPWStr)] out string ppszName);
                void GetAttributes(uint sfgaoMask, out uint psfgaoAttribs);
                void Compare(IShellItem psi, uint hint, out int piOrder);
            }

            public static class NativeFolderPicker {
                [DllImport("shell32.dll", CharSet = CharSet.Unicode, PreserveSig = true)]
                private static extern int SHCreateItemFromParsingName(
                    [MarshalAs(UnmanagedType.LPWStr)] string pszPath, IntPtr pbc, ref Guid riid,
                    [MarshalAs(UnmanagedType.Interface)] out IShellItem ppv);

                [DllImport("user32.dll")]
                private static extern IntPtr GetForegroundWindow();

                public static string Pick(string title, string initialPath) {
                    Guid clsid = new Guid("DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7");
                    IFileDialog dialog = (IFileDialog)Activator.CreateInstance(Type.GetTypeFromCLSID(clsid));
                    uint options;
                    dialog.GetOptions(out options);
                    dialog.SetOptions(options | 0x20u | 0x40u | 0x800u | 0x8u);
                    if (!string.IsNullOrEmpty(title)) dialog.SetTitle(title);
                    if (!string.IsNullOrEmpty(initialPath) && Directory.Exists(initialPath)) {
                        try {
                            Guid shellItemIid = new Guid("43826D1E-E718-42EE-BC55-A1E261C37BFE");
                            IShellItem folder;
                            if (SHCreateItemFromParsingName(initialPath, IntPtr.Zero, ref shellItemIid, out folder) == 0 && folder != null) {
                                dialog.SetFolder(folder);
                            }
                        } catch {
                            // 初始目录无法定位时保持系统默认位置
                        }
                    }
                    int hr = dialog.Show(GetForegroundWindow());
                    if (hr == unchecked((int)0x800704C7)) return null;
                    if (hr != 0) Marshal.ThrowExceptionForHR(hr);
                    IShellItem result;
                    dialog.GetResult(out result);
                    string path;
                    result.GetDisplayName(0x80058000u, out path);
                    return path;
                }
            }
        }
        "@
        ${'$'}path = [AbzNativePicker.NativeFolderPicker]::Pick(${'$'}env:ABZ_PICK_TITLE, ${'$'}env:ABZ_PICK_INITIAL)
        if ([string]::IsNullOrEmpty(${'$'}path)) { exit 2 }
        [Console]::Out.WriteLine(${'$'}path)
        exit 0
    """.trimIndent()
    val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
    return try {
        val builder = ProcessBuilder(
            "powershell.exe", "-NoProfile", "-STA",
            "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-EncodedCommand", encoded,
        )
        builder.environment()["ABZ_PICK_TITLE"] = title
        builder.environment()["ABZ_PICK_INITIAL"] = initialPath
        val process = builder.start()
        val out = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        when (process.waitFor()) {
            0 -> {
                val picked = out.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                when {
                    picked.isNullOrEmpty() -> PickDirectoryResult.Failed("未获取到所选文件夹路径")
                    !File(picked).isDirectory -> PickDirectoryResult.Failed("选择的路径不是文件夹")
                    else -> PickDirectoryResult.Picked(picked)
                }
            }
            2 -> PickDirectoryResult.Cancelled
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}

private fun pickWithSwing(title: String, initialPath: String): PickDirectoryResult = try {
    val holder = AtomicReference<PickDirectoryResult>()
    val task = Runnable {
        try {
            runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            val start = initialPath.trim().takeIf { it.isNotEmpty() && File(it).isDirectory }?.let(::File)
            val chooser = if (start != null) JFileChooser(start) else JFileChooser()
            chooser.dialogTitle = title
            chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            chooser.isAcceptAllFileFilterUsed = false
            val chosen = if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) {
                PickDirectoryResult.Cancelled
            } else {
                val picked = chooser.selectedFile
                when {
                    picked == null -> PickDirectoryResult.Cancelled
                    !picked.isDirectory -> PickDirectoryResult.Failed("请选择一个文件夹")
                    else -> PickDirectoryResult.Picked(picked.absolutePath)
                }
            }
            holder.set(chosen)
        } catch (e: Exception) {
            holder.set(PickDirectoryResult.Failed(e.message ?: e::class.simpleName ?: "选择文件夹失败"))
        }
    }
    if (SwingUtilities.isEventDispatchThread()) task.run() else SwingUtilities.invokeAndWait(task)
    holder.get() ?: PickDirectoryResult.Failed("选择文件夹失败")
} catch (e: Exception) {
    PickDirectoryResult.Failed(e.message ?: e::class.simpleName ?: "选择文件夹失败")
}