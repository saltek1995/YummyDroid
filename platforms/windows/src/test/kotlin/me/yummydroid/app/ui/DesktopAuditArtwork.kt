package me.yummydroid.app.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.Color
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.Polygon
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.random.Random

// Keep the same landscape motifs and first twelve palettes as the Android wide catalog audit.
internal class DesktopAuditArtwork {
    private val images = mutableMapOf<String, Lazy<ImageBitmap>>()

    fun url(id: Int, wide: Boolean = false): String {
        val url = "https://fixtures.invalid/${if (wide) "still" else "poster"}/$id.png"
        images.getOrPut(url) { lazy { landscape(id, if (wide) 640 else 240) } }
        return url
    }

    fun load(url: String): ImageBitmap? = if (url.isBlank()) null else images.getValue(url).value

    private val colors = listOf(
        0x12448A to 0x7CE3E9, 0x552C74 to 0xFFAB67, 0x1B1856 to 0xDF669A,
        0x136CA8 to 0xFCEDD0, 0x963639 to 0xFFCF78, 0x8263A3 to 0xF9B8C0,
        0x0F153D to 0x5E80DC, 0x036477 to 0xAFDED2, 0x3E156B to 0xE6606A,
        0x131441 to 0x9B6DDC, 0x2F5473 to 0xD6E4E7, 0x277875 to 0xFFD787,
        0x1F5E88 to 0xF9B0A1, 0x2B435D to 0xAAD8EE, 0x4365AA to 0xF1A856,
        0x0B3C68 to 0xD7F8F9, 0x313654 to 0xA897C1, 0x175168 to 0xF3CC97,
        0x553881 to 0xBCE7E3, 0x4977B8 to 0xEAC7A5, 0x292852 to 0x67AFD3,
        0x226578 to 0xE9A86F, 0x703D4A to 0xFFB7A7, 0x344486 to 0xBAB8FF,
    )
    private val dark = Color(0x131A36)
    private val light = Color(0xFFEFC1)

    private fun landscape(id: Int, width: Int): ImageBitmap {
        val (sky, horizon) = colors[id - 1]
        val random = Random(id)
        val image = BufferedImage(width, 360, BufferedImage.TYPE_INT_ARGB)
        val canvas = image.createGraphics()
        try {
            with(canvas) {
                setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                paint = LinearGradientPaint(0f, 0f, 0f, 360f, floatArrayOf(0f, .56f, 1f),
                    arrayOf(Color(sky), Color(horizon), dark))
                fillRect(0, 0, width, 360)
                val sun = width * (if (id % 2 == 0) 2 else 1) / 3
                val altitude = random.nextInt(90, 150)
                color = Color(255, 241, 192, 68)
                fillOval(sun - 42, altitude - 42, 84, 84)
                color = light
                val radius = if (id > 6) 17 else 29
                fillOval(sun - radius, altitude - radius, 2 * radius, 2 * radius)
                repeat(width / 4) {
                    val size = random.nextInt(1, 4)
                    fillOval(random.nextInt(width), random.nextInt(140), size, size)
                }
                color = Color(21, 36, 78, 80)
                repeat(3) { layer ->
                    fillPolygon(Polygon().apply {
                        addPoint(-40, 211)
                        for (x in -40..width + 40 step 38) addPoint(x, random.nextInt(130, 176) + layer * 17)
                        addPoint(width + 40, 211)
                    })
                }
                color = Color(255, 241, 192, 136)
                repeat(52) {
                    val offset = random.nextInt(84)
                    val x = sun + random.nextInt(-11 - offset / 2, 11 + offset / 2)
                    fillRect(x, 212 + offset, random.nextInt(2, 16), 1)
                }
                translate((width - 240) / 2, 0)
                subject((id - 1) % 6, random)
            }
        } finally {
            canvas.dispose()
        }
        return image.toComposeImageBitmap()
    }

    private fun Graphics2D.subject(motif: Int, random: Random) {
        fun polygon(tint: Color, vararg points: Int) {
            color = tint
            fillPolygon(Polygon().apply {
                for (i in points.indices step 2) addPoint(points[i], points[i + 1])
            })
        }
        when (motif) {
            0 -> { // Sailboat
                polygon(light, 108, 210, 146, 117, 146, 210)
                polygon(Color.WHITE, 151, 134, 151, 210, 193, 210)
                polygon(dark, 100, 214, 200, 214, 183, 226, 116, 226)
            }
            1 -> { // Lighthouse
                polygon(dark, -200, 235, 0, 189, 98, 202, 143, 232, -200, 280)
                polygon(light, 53, 201, 64, 112, 82, 112, 95, 205)
                polygon(Color(0xBB3540), 59, 161, 61, 143, 87, 143, 90, 161)
                polygon(dark, 48, 106, 73, 84, 98, 106)
                fillRect(56, 106, 34, 19)
                color = light
                fillRect(61, 108, 24, 11)
            }
            2 -> { // City lights
                for (x in -198..440 step 22) {
                    val roof = random.nextInt(103, 199)
                    color = dark
                    fillRect(x, roof, 20, 360 - roof)
                    color = light
                    for (y in roof + 5..295 step 9) for (a in x + 3..x + 16 step 6) {
                        if (random.nextBoolean()) fillRect(a, y, 3, 4)
                    }
                }
            }
            3 -> { // Balloon over the mountains
                polygon(dark, -18, 210, 89, 106, 181, 210)
                polygon(light, 50, 147, 89, 106, 131, 153, 99, 138, 82, 150, 73, 138)
                color = Color(0xF55842)
                fillOval(150, 91, 43, 50)
                color = dark
                fillRect(166, 144, 11, 8)
            }
            4 -> { // Elevated railway
                color = dark
                fillRect(-200, 185, 640, 14)
                for (x in -182..440 step 65) fillRect(x, 192, 11, 168)
                fillRoundRect(54, 159, 255, 25, 16, 16)
                color = light
                for (x in 62..294 step 18) fillRect(x, 165, 12, 9)
            }
            5 -> { // Flowering branch
                polygon(dark, -200, 26, 146, 110, 31, 101, -200, 163)
                repeat(310) {
                    color = Color(if (random.nextBoolean()) 0xFFCCE1 else 0xD55076)
                    val x = random.nextInt(-200, 153)
                    val radius = random.nextInt(2, 9)
                    fillOval(x - radius, 46 + x / 4 + random.nextInt(65) - radius, 2 * radius, 2 * radius)
                }
            }
        }
    }
}
