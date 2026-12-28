package moe.shizuku.manager.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** One family of line icons for the chat, 24 by 24 with a stroke of 1.8. */
internal object ChatIcons {

    private fun line(vararg paths: String, width: Float = 1.8f, mirrored: Boolean = false) = lazy {
        ImageVector.Builder("line", 24.dp, 24.dp, 24f, 24f, autoMirror = mirrored).apply {
            paths.forEach {
                addPath(
                    PathParser().parsePathString(it).toNodes(), stroke = SolidColor(Color.White),
                    strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
                )
            }
        }.build()
    }

    private fun solid(vararg paths: String) = lazy {
        ImageVector.Builder("solid", 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach { addPath(PathParser().parsePathString(it).toNodes(), fill = SolidColor(Color.White)) }
        }.build()
    }

    private fun ring(x: Double, y: Double, r: Double) = "M${x - r},${y}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0"

    val menu by line("M4,8h16", "M4,16h10", width = 2f, mirrored = true)
    val up by line("M12,19V5", "M5.5,11.5L12,5l6.5,6.5", width = 2.2f)
    val stop by solid("M8.2,6.5h7.6a1.7,1.7 0 0 1 1.7,1.7v7.6a1.7,1.7 0 0 1 -1.7,1.7h-7.6a1.7,1.7 0 0 1 -1.7,-1.7v-7.6a1.7,1.7 0 0 1 1.7,-1.7z")
    val down by line("M6,9l6,6 6,-6")
    val right by line("M9,6l6,6 -6,6", mirrored = true)
    val left by line("M15,5l-7,7 7,7", width = 2f, mirrored = true)
    val toEnd by line("M12,5v14", "M5.5,12.5L12,19l6.5,-6.5")
    val more by solid(ring(5.5, 12.0, 1.6), ring(12.0, 12.0, 1.6), ring(18.5, 12.0, 1.6))
    val search by line(ring(11.0, 11.0, 6.5), "M20,20l-4.3,-4.3")
    val compose by line(
        "M12,4H6.5A2.5,2.5 0 0 0 4,6.5v11A2.5,2.5 0 0 0 6.5,20h11a2.5,2.5 0 0 0 2.5,-2.5V12",
        "M18.4,3.6a2,2 0 0 1 2.9,2.9L12.6,15.2 9,16l.8,-3.6z"
    )
    val pen by line("M16.5,4.5a2.1,2.1 0 0 1 3,3L8,19l-4,1 1,-4z")
    val trash by line(
        "M4,7h16", "M9,7V5a1.5,1.5 0 0 1 1.5,-1.5h3A1.5,1.5 0 0 1 15,5v2",
        "M6,7l.8,11.2A2,2 0 0 0 8.8,20h6.4a2,2 0 0 0 2,-1.8L18,7", "M10,11v5", "M14,11v5"
    )
    val pin by line("M9,4h6", "M10,4v6l-3,3.5V15h10v-1.5L14,10V4", "M12,15v5")
    val copy by line(
        "M10.5,8.5h7a2,2 0 0 1 2,2v7a2,2 0 0 1 -2,2h-7a2,2 0 0 1 -2,-2v-7a2,2 0 0 1 2,-2z",
        "M5.5,15.5h-.5a1.5,1.5 0 0 1 -1.5,-1.5V6A2.5,2.5 0 0 1 6,3.5h8A1.5,1.5 0 0 1 15.5,5v.5"
    )
    val check by line("M5,12.5l4.5,4.5L19,7.5", width = 2.2f)
    val x by line("M6.5,6.5l11,11", "M17.5,6.5l-11,11")
    val mic by line("M12,3.5a2.8,2.8 0 0 1 2.8,2.8v5a2.8,2.8 0 0 1 -5.6,0v-5A2.8,2.8 0 0 1 12,3.5z", "M5.8,11a6.2,6.2 0 0 0 12.4,0", "M12,17.2v3.3")
    val sliders by line("M4,7h9", "M17,7h3", ring(15.0, 7.0, 2.0), "M4,17h3", "M11,17h9", ring(9.0, 17.0, 2.0))
    val shield by line("M12,3.5l7,2.7v5.3c0,4.2 -2.8,7.3 -7,9 -4.2,-1.7 -7,-4.8 -7,-9V6.2z")
    val share by line("M12,15V4", "M7.5,8L12,3.5 16.5,8", "M5,13v4.5A2,2 0 0 0 7,19.5h10a2,2 0 0 0 2,-2V13")
    val select by line(
        "M8,4.5H6A1.5,1.5 0 0 0 4.5,6v2", "M16,4.5h2A1.5,1.5 0 0 1 19.5,6v2", "M8,19.5H6A1.5,1.5 0 0 1 4.5,18v-2",
        "M16,19.5h2a1.5,1.5 0 0 0 1.5,-1.5v-2", "M9,9.5h6", "M12,9.5v6"
    )
    val module by line(
        "M5.5,4h4A1.5,1.5 0 0 1 11,5.5v4A1.5,1.5 0 0 1 9.5,11h-4A1.5,1.5 0 0 1 4,9.5v-4A1.5,1.5 0 0 1 5.5,4z",
        "M14.5,4h4A1.5,1.5 0 0 1 20,5.5v4a1.5,1.5 0 0 1 -1.5,1.5h-4A1.5,1.5 0 0 1 13,9.5v-4A1.5,1.5 0 0 1 14.5,4z",
        "M5.5,13h4a1.5,1.5 0 0 1 1.5,1.5v4A1.5,1.5 0 0 1 9.5,20h-4A1.5,1.5 0 0 1 4,18.5v-4A1.5,1.5 0 0 1 5.5,13z",
        "M16.5,13l1,2.5 2.5,1 -2.5,1 -1,2.5 -1,-2.5 -2.5,-1 2.5,-1z"
    )
    val warn by line("M12,4L21,19.5H3z", "M12,10v4.5", "M12,17v.1")
}
