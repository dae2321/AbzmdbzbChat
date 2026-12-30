package com.abzmdbzb.chat.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** 统一 1.8px 描边线性图标：克制、轻盈，避免满屏实心 Material 图标。 */
private fun strokeIcon(name: String, vararg paths: String, strokeWidth: Float = 1.8f): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        paths.forEach { d ->
            addPath(
                pathData = addPathNodes(d),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

private fun dotIcon(name: String, vararg centers: Pair<Float, Float>): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        centers.forEach { (cx, cy) ->
            addPath(
                pathData = addPathNodes("M$cx $cy m-1.6 0 a1.6 1.6 0 1 0 3.2 0 a1.6 1.6 0 1 0 -3.2 0"),
                fill = SolidColor(Color.Black),
            )
        }
    }.build()

private fun filledIcon(name: String, path: String): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
    }.build()

object AppIcons {
    val Menu = strokeIcon("Menu", "M4 6h16", "M4 12h16", "M4 18h16")
    val Add = strokeIcon("Add", "M12 5v14", "M5 12h14")
    val Back = strokeIcon("Back", "M19 12H5", "m12 19-7-7 7-7")
    val Forward = strokeIcon("Forward", "M5 12h14", "m12 5 7 7-7 7")
    val Close = strokeIcon("Close", "M18 6 6 18", "m6 6 12 12")
    val Delete = strokeIcon("Delete", "M3 6h18", "M8 6V4h8v2", "M19 6l-1 14H6L5 6", "M10 11v6", "M14 11v6")
    val More = dotIcon("More", 5f to 12f, 12f to 12f, 19f to 12f)
    val Tune = strokeIcon("Tune", "M4 21v-7", "M4 10V3", "M12 21v-9", "M12 8V3", "M20 21v-5", "M20 12V3", "M1 14h6", "M9 8h6", "M17 16h6")
    val Copy = strokeIcon("Copy", "M9 9h10a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2z", "M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1")
    val Refresh = strokeIcon("Refresh", "M21 12a9 9 0 1 1-2.64-6.36L21 8", "M21 3v5h-5")
    val Expand = strokeIcon("Expand", "m6 9 6 6 6-6")
    val Check = strokeIcon("Check", "m20 6-11 11-5-5")
    val Edit = strokeIcon("Edit", "M12 20h9", "M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4Z")
    val Spark = strokeIcon("Spark", "M12 3l1.9 5.1L19 10l-5.1 1.9L12 17l-1.9-5.1L5 10l5.1-1.9L12 3z", "M19 15l.9 2.1L22 18l-2.1.9L19 21l-.9-2.1L16 18l2.1-.9L19 15z")
    val Chat = strokeIcon("Chat", "M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z")
    val Bolt = strokeIcon("Bolt", "M13 2 3 14h9l-1 8 10-12h-9l1-8z")
    val Model = strokeIcon("Model", "M12 2 2 7l10 5 10-5-10-5z", "m2 12 10 5 10-5", "m2 17 10 5 10-5")
    val Sun = strokeIcon("Sun", "M12 17a5 5 0 1 0 0-10 5 5 0 0 0 0 10z", "M12 1v2", "M12 21v2", "m4.22 4.22 1.42 1.42", "m18.36 18.36 1.42 1.42", "M1 12h2", "M21 12h2", "m4.22 19.78 1.42-1.42", "m18.36 5.64 1.42-1.42")
    val Moon = strokeIcon("Moon", "M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z")
    val Auto = strokeIcon("Auto", "M3 4h18a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", "M8 22h8", "M12 18v4", "M8 8h8", "M8 11.5h5")
    val ArrowUp = strokeIcon("ArrowUp", "M12 19V5", "m5 12 7-7 7 7", strokeWidth = 2.2f)
    val NewChat = strokeIcon("NewChat", "M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7", "M18.5 2.5a2.12 2.12 0 0 1 3 3L12 15l-4 1 1-4z")
    val Folder = strokeIcon("Folder", "M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z")
    val File = strokeIcon("File", "M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z", "M14 2v6h6", "M16 13H8", "M16 17H8")
    val Settings = strokeIcon(
        "Settings",
        "M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z",
        "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
    )
    val Stop = filledIcon("Stop", "M7 5h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z")

    // 桌面工作区与设置专用
    val Overview = strokeIcon("Overview", "M4 6h16", "M4 11h16", "M4 16h16", "M4 21h10")
    val Terminal = strokeIcon("Terminal", "m4 17 6-6-6-6", "M12 19h8")
    val Plug = strokeIcon("Plug", "M9 2v6", "M15 2v6", "M6 8h12v4a6 6 0 0 1-12 0V8z", "M12 18v4")
    val Puzzle = strokeIcon("Puzzle", "M3 3h7v7H3z", "M14 3h7v7h-7z", "M14 14h7v7h-7z", "M3 14h7v7H3z")
    val Command = strokeIcon("Command", "M18 3a3 3 0 0 0-3 3v12a3 3 0 1 0 3-3H6a3 3 0 1 0 3 3V6a3 3 0 1 0-3 3h12a3 3 0 1 0-3-3")
    val ChevronRight = strokeIcon("ChevronRight", "m9 18 6-6-6-6")
    val Search = strokeIcon("Search", "M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14z", "m21 21-4.35-4.35")
    val Paperclip = strokeIcon("Paperclip", "m21.44 11.05-9.19 9.19a6 6 0 0 1-8.49-8.49l8.57-8.57A4 4 0 1 1 18 8.84l-8.59 8.57a2 2 0 0 1-2.83-2.83l8.49-8.48")
    val Shield = strokeIcon("Shield", "M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z", "m9 12 2 2 4-4")
    val Globe = strokeIcon("Globe", "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z", "M3 12h18", "M12 3a14 14 0 0 1 0 18 14 14 0 0 1 0-18z")
    val Wifi = strokeIcon("Wifi", "M12 20h.01", "M2 8.82a15 15 0 0 1 20 0", "M5 12.55a11 11 0 0 1 14.08 0", "M8.53 16.11a6 6 0 0 1 6.95 0")
    val Clock = strokeIcon("Clock", "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z", "M12 7v5l3 2")
    val Camera = strokeIcon("Camera", "M4 6h3l2-3h6l2 3h3a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2z", "M16 13a4 4 0 1 1-8 0 4 4 0 1 1 8 0z")
    val Microphone = strokeIcon("Microphone", "M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0z", "M5 10v1a7 7 0 0 0 14 0v-1", "M12 18v4", "M9 22h6")
    val Image = strokeIcon("Image", "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M8.5 10a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z", "m21 15-5-5L5 21")
    val Video = strokeIcon("Video", "M23 7l-7 5 7 5V7z", "M14 5H3a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2z")
    val Play = filledIcon("Play", "M8 5v14l11-7z")
    val Download = strokeIcon("Download", "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4", "m7 10 5 5 5-5", "M12 15V3")
    val Pin = strokeIcon("Pin", "M12 17v5", "M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V7a1 1 0 0 1 1-1 2 2 0 0 0 0-4H8a2 2 0 0 0 0 4 1 1 0 0 1 1 1z")
    val PieChart = strokeIcon("PieChart", "M21.21 15.89A10 10 0 1 1 8 2.83", "M22 12A10 10 0 0 0 12 2v10z")
    val GitBranch = strokeIcon("GitBranch", "M6 3v12", "M18 9a3 3 0 1 0 0-6 3 3 0 0 0 0 6z", "M6 21a3 3 0 1 0 0-6 3 3 0 0 0 0 6z", "M18 9a9 9 0 0 1-9 9")
    val Activity = strokeIcon("Activity", "M22 12h-4l-3 9L9 3l-3 9H2")
    val Compare = strokeIcon("Compare", "M8 3 4 7l4 4", "M4 7h16", "m16 21 4-4-4-4", "M20 17H4")
    val DragHandle = dotIcon("DragHandle", 9f to 5.5f, 15f to 5.5f, 9f to 12f, 15f to 12f, 9f to 18.5f, 15f to 18.5f)
    val Maximize = strokeIcon("Maximize", "M15 3h6v6", "M9 21H3v-6", "M21 3l-7 7", "M3 21l7-7")
    val Restore = strokeIcon("Restore", "M8 3v3a2 2 0 0 1-2 2H3", "M21 8h-3a2 2 0 0 1-2-2V3", "M3 16h3a2 2 0 0 1 2 2v3", "M16 21v-3a2 2 0 0 1 2-2h3")
    val Archive = strokeIcon("Archive", "M3 4h18v4H3z", "M5 8v11a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8", "M10 12h4")
    val Lock = strokeIcon("Lock", "M5 11h14v10H5z", "M8 11V7a4 4 0 0 1 8 0v4")
    val PopOut = strokeIcon("PopOut", "M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6", "M15 3h6v6", "M10 14 21 3")
}
