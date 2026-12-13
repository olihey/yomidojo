package com.oliverheyme.yomidojo.core.reader

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap

/** Platform image decoding for the shared JVM page providers (PLAN.md §8, §12a): Android uses
 * BitmapFactory, desktop uses Skia. Downsamples to the target instead of decoding full-res. */
internal expect fun decodeSampledImageBitmap(bytes: ByteArray, maxWidthPx: Int, maxHeightPx: Int): ImageBitmap

/** Pixel dimensions of an encoded image without decoding its pixels. */
internal expect fun decodeBoundsSize(bytes: ByteArray): Size
