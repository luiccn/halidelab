package com.halidelab.app.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lightweight asynchronous file-backed Bitmap composable with automatic downsampling.
 */
@Composable
fun DiskImage(
  file: File?,
  versionKey: Long = 0L,
  maxDimension: Int = 1440,
  contentDescription: String?,
  modifier: Modifier = Modifier,
  contentScale: ContentScale = ContentScale.Crop,
  placeholderColor: Color = Color(0xFF131317),
) {
  var bitmap by remember(file?.absolutePath, versionKey, maxDimension) { mutableStateOf<Bitmap?>(null) }

  LaunchedEffect(file?.absolutePath, versionKey, maxDimension) {
    bitmap = if (file != null && file.exists()) {
      withContext(Dispatchers.IO) {
        decodeSampledBitmap(file, maxDimension)
      }
    } else {
      null
    }
  }

  val bmp = bitmap
  if (bmp != null) {
    Image(
      bitmap = bmp.asImageBitmap(),
      contentDescription = contentDescription,
      modifier = modifier,
      contentScale = contentScale,
    )
  } else {
    Box(modifier = modifier.background(placeholderColor))
  }
}

private fun decodeSampledBitmap(file: File, maxDimension: Int): Bitmap? = runCatching {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.absolutePath, bounds)
  val longEdge = max(bounds.outWidth, bounds.outHeight)
  var sample = 1
  if (maxDimension > 0 && longEdge > maxDimension) {
    while (longEdge / (sample * 2) >= maxDimension) {
      sample *= 2
    }
  }
  val opts = BitmapFactory.Options().apply {
    inSampleSize = sample
    inPreferredConfig = Bitmap.Config.ARGB_8888
  }
  BitmapFactory.decodeFile(file.absolutePath, opts)
}.getOrNull()

fun formatShutterSpeed(shutterNs: Long?): String {
  if (shutterNs == null || shutterNs <= 0L) return "AUTO"
  val sec = shutterNs / 1_000_000_000.0
  return if (sec >= 0.4) {
    String.format("%.1fs", sec)
  } else {
    val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
    "1/${denom}s"
  }
}

fun formatEv(ev: Float): String {
  val sign = if (ev > 0.04f) "+" else ""
  return "${sign}${String.format("%.1f", ev)} EV"
}

fun formatCrystalCount(millions: Long): String {
  if (millions <= 0L) return ""
  return if (millions >= 1000L) {
    String.format("%.1fB AgX crystals", millions / 1000.0)
  } else {
    "${millions}M AgX crystals"
  }
}
