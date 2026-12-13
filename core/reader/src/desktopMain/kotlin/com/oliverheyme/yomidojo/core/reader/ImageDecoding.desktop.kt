package com.oliverheyme.yomidojo.core.reader

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect

/** Skia has no inSampleSize, so decode once and scale down into a smaller bitmap when the page
 * is at least twice the target in both directions (same rule as Android's decodeSampled). */
internal actual fun decodeSampledImageBitmap(bytes: ByteArray, maxWidthPx: Int, maxHeightPx: Int): ImageBitmap {
    val image = Image.makeFromEncoded(bytes)
    return scaleDownToTarget(image, maxWidthPx, maxHeightPx).asComposeImageBitmap()
}

internal actual fun decodeBoundsSize(bytes: ByteArray): Size {
    // Codec reads only the header, like BitmapFactory's inJustDecodeBounds.
    val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
    return Size(codec.width.toFloat(), codec.height.toFloat())
}

/** Downsamples [image] by powers of two while it stays at least the target size, then draws it
 * into a fresh bitmap. Public so the desktop app's Coil fetchers reuse it. */
fun scaleDownToTarget(image: Image, maxWidthPx: Int, maxHeightPx: Int): Bitmap {
    var sample = 1
    while (image.width / (sample * 2) >= maxWidthPx && image.height / (sample * 2) >= maxHeightPx) sample *= 2
    return drawScaled(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()), image.width / sample, image.height / sample)
}

/** Draws the [src] region of [image] into a new [width]x[height] bitmap. */
fun drawScaled(image: Image, src: Rect, width: Int, height: Int): Bitmap {
    val bitmap = Bitmap()
    bitmap.allocN32Pixels(width.coerceAtLeast(1), height.coerceAtLeast(1))
    Canvas(bitmap).drawImageRect(image, src, Rect.makeWH(width.toFloat(), height.toFloat()))
    bitmap.setImmutable()
    return bitmap
}
