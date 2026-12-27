package moe.shizuku.manager.zuku

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.LruCache
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.PathParser
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/**
 * The picture of a module, which goes on its tile, its widget and in the list.
 *
 * It is an SVG inside the module, because that is something an AI can draw and a file can hold. Only
 * the part of SVG that icons are made of is read, and what is not read is said and not left out in
 * silence. There is one colour: Android tints a tile by whether it is on, so only the shape counts.
 */
object ZukuIcon {

    private const val MAX_TEXT = 16 * 1024
    private const val MAX_SHAPES = 200

    internal data class Shape(
        val path: String,
        val fill: Boolean,
        val evenOdd: Boolean = false,
        /** The width of the line in the picture's own units, or 0 for none. */
        val stroke: Float = 0f,
        val cap: String = "butt",
        val join: String = "miter"
    )

    internal data class Picture(val left: Float, val top: Float, val width: Float, val height: Float, val shapes: List<Shape>)

    /** What is wrong with [svg], or null for one that can be drawn. */
    fun problem(svg: String): String? = try {
        parse(svg)
        null
    } catch (e: IllegalArgumentException) {
        e.message
    }

    internal fun parse(svg: String): Picture {
        require(svg.length <= MAX_TEXT) { "the SVG is larger than 16 KB." }
        // A document type can name other files to read, and an icon needs none.
        require(!Regex("<!(?!--)").containsMatchIn(svg)) { "leave out <!DOCTYPE> and everything else that begins with <!." }
        val root = try {
            DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .apply { setErrorHandler(null) }
                .parse(InputSource(svg.trim().reader())).documentElement
        } catch (e: Exception) {
            throw IllegalArgumentException("this is not an SVG: ${e.message?.lineSequence()?.first()}")
        }
        require(root.tagName == "svg") { "this has to be an <svg> element." }

        val box = root.getAttribute("viewBox").split(' ', ',').filter { it.isNotBlank() }.map { it.toFloatOrNull() }
        val (left, top, width, height) = when {
            box.size == 4 && box.all { it != null && it.isFinite() } -> box.map { it!! }
            box.isEmpty() -> listOf(0f, 0f, number(root, "width", 24f), number(root, "height", 24f))
            else -> throw IllegalArgumentException("viewBox has to be four numbers, such as \"0 0 24 24\".")
        }
        require(width > 0 && height > 0) { "viewBox has no size." }

        val shapes = mutableListOf<Shape>()
        read(root, emptyMap(), shapes)
        require(shapes.isNotEmpty()) { "there is nothing to see in it. Draw with path, circle, ellipse, rect, line, polyline or polygon, with a fill or a stroke." }
        require(shapes.size <= MAX_SHAPES) { "more than $MAX_SHAPES shapes. An icon this small needs a handful." }
        return Picture(left, top, width, height, shapes)
    }

    private val INHERITED = setOf("fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin", "fill-rule")
    private val SILENT = setOf("title", "desc", "metadata")

    private fun read(from: Element, outer: Map<String, String>, shapes: MutableList<Shape>) {
        require(!from.hasAttribute("transform")) { "<${from.tagName}> has a transform, which is not read. Write the coordinates out." }
        val look = outer + INHERITED.filter(from::hasAttribute).associateWith { from.getAttribute(it).trim() } +
            from.getAttribute("style").split(';').filter { ':' in it }
                .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }.filterKeys { it in INHERITED }

        if (from.tagName == "svg" || from.tagName == "g") {
            val children = from.childNodes
            for (index in 0 until children.length) (children.item(index) as? Element)?.let { if (it.tagName !in SILENT) read(it, look, shapes) }
            return
        }
        val path = outline(from)
        val nodes = try {
            PathParser().parsePathString(path).toNodes()
        } catch (e: Exception) {
            throw IllegalArgumentException("the path \"${path.take(40)}\" cannot be read: ${e.message}")
        }
        require(nodes.firstOrNull().let { it is PathNode.MoveTo || it is PathNode.RelativeMoveTo } && nodes.size > 1) {
            "the path \"${path.take(40)}\" has to begin with M and then draw something."
        }

        fun painted(what: String, without: String) = look.getOrDefault(what, without).lowercase() !in setOf("none", "transparent", "")
        val fill = painted("fill", "black") && from.tagName != "line"
        val stroke = if (painted("stroke", "none")) look["stroke-width"]?.removeSuffix("px")?.toFloatOrNull() ?: 1f else 0f
        if (fill || stroke > 0) {
            shapes += Shape(path, fill, look["fill-rule"] == "evenodd", stroke, look["stroke-linecap"] ?: "butt", look["stroke-linejoin"] ?: "miter")
        }
    }

    /** Every shape as the path it is short for. */
    private fun outline(shape: Element): String {
        fun at(name: String, without: Float = 0f) = number(shape, name, without)
        fun ellipse(x: Float, y: Float, rx: Float, ry: Float): String {
            require(rx > 0 && ry > 0) { "<${shape.tagName}> has no radius." }
            return "M${x - rx} ${y}A$rx $ry 0 1 0 ${x + rx} ${y}A$rx $ry 0 1 0 ${x - rx} ${y}Z"
        }
        return when (shape.tagName) {
            "path" -> shape.getAttribute("d")
            "circle" -> ellipse(at("cx"), at("cy"), at("r"), at("r"))
            "ellipse" -> ellipse(at("cx"), at("cy"), at("rx"), at("ry"))
            "line" -> "M${at("x1")} ${at("y1")}L${at("x2")} ${at("y2")}"
            "polyline", "polygon" -> {
                val points = shape.getAttribute("points").split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
                "M" + points.chunked(2).joinToString("L") { it.joinToString(" ") } + if (shape.tagName == "polygon") "Z" else ""
            }
            "rect" -> {
                val (x, y, w, h) = listOf(at("x"), at("y"), at("width"), at("height"))
                require(w > 0 && h > 0) { "<rect> has no size." }
                val rx = at("rx", at("ry")).coerceIn(0f, w / 2)
                val ry = at("ry", at("rx")).coerceIn(0f, h / 2)
                if (rx == 0f || ry == 0f) "M$x ${y}H${x + w}V${y + h}H${x}Z"
                else "M${x + rx} ${y}H${x + w - rx}A$rx $ry 0 0 1 ${x + w} ${y + ry}V${y + h - ry}A$rx $ry 0 0 1 ${x + w - rx} ${y + h}" +
                    "H${x + rx}A$rx $ry 0 0 1 $x ${y + h - ry}V${y + ry}A$rx $ry 0 0 1 ${x + rx} ${y}Z"
            }
            else -> throw IllegalArgumentException(
                "<${shape.tagName}> is not read here. Draw with path, circle, ellipse, rect, line, polyline, polygon and g."
            )
        }
    }

    private fun number(from: Element, name: String, without: Float): Float {
        val text = from.getAttribute(name).trim().removeSuffix("px")
        if (text.isEmpty()) return without
        return requireNotNull(text.toFloatOrNull()?.takeIf { it.isFinite() }) { "$name=\"$text\" of <${from.tagName}> is not a number." }
    }

    // ---- drawing

    private val drawn by lazy { LruCache<String, Bitmap>(32) }

    /** [svg] in white on nothing, for Android to tint, or null when there is none that can be drawn. */
    fun bitmap(svg: String, size: Int = 96): Bitmap? {
        if (svg.isBlank()) return null
        val key = "$size $svg"
        return drawn.get(key) ?: runCatching { draw(parse(svg), size) }.getOrNull()?.also { drawn.put(key, it) }
    }

    private fun draw(picture: Picture, size: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = size / maxOf(picture.width, picture.height)
        canvas.translate((size - picture.width * scale) / 2, (size - picture.height * scale) / 2)
        canvas.scale(scale, scale)
        canvas.translate(-picture.left, -picture.top)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        picture.shapes.forEach { shape ->
            val path = PathParser().parsePathString(shape.path).toPath().asAndroidPath()
            path.fillType = if (shape.evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
            if (shape.fill) canvas.drawPath(path, paint.apply { style = Paint.Style.FILL })
            if (shape.stroke > 0) canvas.drawPath(path, paint.apply {
                style = Paint.Style.STROKE
                strokeWidth = shape.stroke
                strokeCap = when (shape.cap) { "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
                strokeJoin = when (shape.join) { "round" -> Paint.Join.ROUND; "bevel" -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
            })
        }
        return bitmap
    }

    /** How much of [bitmap] is drawn on, from 0 to 1. A tile that is empty or a full square says nothing. */
    fun covered(bitmap: Bitmap): Float {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.alpha(it) > 64 }.toFloat() / pixels.size
    }
}
