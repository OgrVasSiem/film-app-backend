package database.game

import database.decode
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.exp
import kotlin.math.roundToInt

// Downsample before a separable Gaussian blur. Pad edges to avoid leaking clear lettering.
internal fun posterJpeg(bytes: ByteArray, stage: Int): ByteArray? {
    val image = decode(bytes, 600) ?: return null
    val height = (image.height * 360.0 / image.width).roundToInt().coerceIn(240, 640)
    fun resize(src: BufferedImage, w: Int, h: Int, pad: Int = 0): BufferedImage {
        val dst = BufferedImage(w + 2 * pad, h + 2 * pad, BufferedImage.TYPE_INT_RGB)
        val g = dst.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(src, pad, pad, w, h, null)
        } finally { g.dispose() }
        return dst
    }
    val output = if (stage == 0) resize(image, 360, height) else {
        val w = intArrayOf(0, 19, 32, 55, 100, 210)[stage]
        val h = height * w / 360
        var small = resize(image, w, h, 4)
        val weights = FloatArray(9) { exp(-(it-4.0)*(it-4.0)/4.5).toFloat() }
        val sum = weights.sum()
        for (i in weights.indices) weights[i] /= sum
        for (kernel in listOf(Kernel(9,1,weights),Kernel(1,9,weights))) {
            small = ConvolveOp(kernel).filter(small, null)
        }
        resize(small.getSubimage(4,4,w,h), 360, height)
    }
    val buffer = ByteArrayOutputStream()
    MemoryCacheImageOutputStream(buffer).use { ImageIO.write(output, "jpg", it) }
    return buffer.toByteArray()
}
