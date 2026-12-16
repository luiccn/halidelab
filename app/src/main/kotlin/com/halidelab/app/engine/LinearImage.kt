package com.halidelab.app.engine

import android.graphics.Bitmap
import com.halidelab.app.model.FilmAspectRatio
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Scene-referred 32-bit IEEE 754 floating-point linear RGB image.
 * Values are unbounded linear light (0.0 = black, ~0.18 = middle gray, >1.0 = specular highlights).
 */
class LinearImage(
  val width: Int,
  val height: Int,
  val rgb: FloatArray,
  val isRaw: Boolean = false,
  val iso: Int? = null,
  val shutterNs: Long? = null,
  val cameraModel: String? = null,
) {
  init {
    require(rgb.size == width * height * 3) {
      "Expected FloatArray of size ${width * height * 3}, got ${rgb.size}"
    }
  }

  /**
   * Renders a clean sRGB preview bitmap of the raw linear image (using a gentle
   * Filmic/Reinhard highlight roll-off so linear RAW data looks natural).
   */
  fun toDisplayBitmap(maxDimension: Int = 0): Bitmap {
    val scale = if (maxDimension > 0 && max(width, height) > maxDimension) {
      maxDimension.toFloat() / max(width, height).toFloat()
    } else {
      1f
    }
    val outW = max(1, (width * scale).toInt())
    val outH = max(1, (height * scale).toInt())
    val pixels = IntArray(outW * outH)

    for (y in 0 until outH) {
      val sy = min(height - 1, (y / scale).toInt())
      val rowBase = sy * width * 3
      val outRow = y * outW
      for (x in 0 until outW) {
        val sx = min(width - 1, (x / scale).toInt())
        val idx = rowBase + sx * 3
        val r = toneMapAndSrgb(rgb[idx])
        val g = toneMapAndSrgb(rgb[idx + 1])
        val b = toneMapAndSrgb(rgb[idx + 2])
        pixels[outRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
      }
    }
    return Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
  }

  fun clone(): LinearImage = LinearImage(
    width = width,
    height = height,
    rgb = rgb.copyOf(),
    isRaw = isRaw,
    iso = iso,
    shutterNs = shutterNs,
    cameraModel = cameraModel,
  )

  fun downsampleTo(maxLongEdge: Int): LinearImage {
    val longEdge = max(width, height)
    if (maxLongEdge <= 0 || longEdge <= maxLongEdge) return this
    val scale = maxLongEdge.toFloat() / longEdge.toFloat()
    val outW = max(16, (width * scale).roundToInt())
    val outH = max(16, (height * scale).roundToInt())
    val out = FloatArray(outW * outH * 3)
    for (y in 0 until outH) {
      val sy = min(height - 1, (y / scale).toInt())
      for (x in 0 until outW) {
        val sx = min(width - 1, (x / scale).toInt())
        val sIdx = (sy * width + sx) * 3
        val dIdx = (y * outW + x) * 3
        out[dIdx] = rgb[sIdx]
        out[dIdx + 1] = rgb[sIdx + 1]
        out[dIdx + 2] = rgb[sIdx + 2]
      }
    }
    return LinearImage(outW, outH, out, isRaw, iso, shutterNs, cameraModel)
  }

  /**
   * Applies an optical-center crop matching digital zoom above the physical lens's native focal length.
   */
  fun centerCropZoom(zoomFactor: Float): LinearImage {
    if (zoomFactor <= 1.02f) return this
    val newW = max(16, (width / zoomFactor).toInt())
    val newH = max(16, (height / zoomFactor).toInt())
    val x0 = (width - newW) / 2
    val y0 = (height - newH) / 2
    val cropped = FloatArray(newW * newH * 3)
    for (y in 0 until newH) {
      val srcOffset = ((y0 + y) * width + x0) * 3
      val dstOffset = y * newW * 3
      System.arraycopy(rgb, srcOffset, cropped, dstOffset, newW * 3)
    }
    return LinearImage(
      width = newW,
      height = newH,
      rgb = cropped,
      isRaw = isRaw,
      iso = iso,
      shutterNs = shutterNs,
      cameraModel = cameraModel,
    )
  }

  /**
   * Non-destructively center-crops the linear negative to a classic film aspect ratio.
   * By default (`swapOrientation = false`), aligns the aspect ratio's long side with the
   * sensor's long edge to MAXIMIZE sensor resolution and field of view (+78% more pixels!).
   * Set `swapOrientation = true` to explicitly cross-crop (e.g. horizontal XPan from a vertical capture).
   */
  fun centerCropAspectRatio(
    aspectRatio: FilmAspectRatio,
    swapOrientation: Boolean = false,
  ): LinearImage {
    val baseRatio = aspectRatio.ratioLongToShort ?: return this
    val sensorIsLandscape = width >= height
    val useLandscapeTarget = if (swapOrientation) !sensorIsLandscape else sensorIsLandscape
    val targetRatio = if (useLandscapeTarget) baseRatio else 1f / baseRatio
    val curRatio = width.toFloat() / max(1, height).toFloat()
    if (abs(curRatio - targetRatio) < 0.015f) return this

    val newW: Int
    val newH: Int
    if (curRatio > targetRatio) {
      newH = height
      newW = (height * targetRatio).roundToInt().coerceIn(16, width)
    } else {
      newW = width
      newH = (width / targetRatio).roundToInt().coerceIn(16, height)
    }
    val x0 = (width - newW) / 2
    val y0 = (height - newH) / 2
    val cropped = FloatArray(newW * newH * 3)
    for (y in 0 until newH) {
      val srcOffset = ((y0 + y) * width + x0) * 3
      val dstOffset = y * newW * 3
      System.arraycopy(rgb, srcOffset, cropped, dstOffset, newW * 3)
    }
    return LinearImage(
      width = newW,
      height = newH,
      rgb = cropped,
      isRaw = isRaw,
      iso = iso,
      shutterNs = shutterNs,
      cameraModel = cameraModel,
    )
  }

  companion object {
    fun linearToSrgbByte(v: Float): Int {
      val clamped = v.coerceIn(0f, 1f)
      val encoded = if (clamped <= 0.0031308f) {
        clamped * 12.92f
      } else {
        1.055f * clamped.pow(1f / 2.4f) - 0.055f
      }
      return (encoded * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

    fun srgbByteToLinear(byteVal: Int): Float {
      val s = (byteVal and 0xFF) / 255f
      return if (s <= 0.04045f) {
        s / 12.92f
      } else {
        ((s + 0.055f) / 1.055f).pow(2.4f)
      }
    }

    private fun toneMapAndSrgb(linear: Float): Int {
      val x = max(0f, linear)
      // Gentle filmic shoulder so HDR >1.0 RAW highlights don't harshly clip
      val mapped = x / (1f + x * 0.22f)
      return linearToSrgbByte(mapped)
    }

    /**
     * Generates a synthetic 14-bit-equivalent HDR nocturnal street scene in linear light
     * with intense specular neon signs, tungsten sodium streetlights, wet pavement reflections,
     * and deep blue-hour shadows so users can immediately test halation & silver-halide grain.
     */
    fun createSyntheticNeonNegative(width: Int = 1200, height: Int = 1600): LinearImage {
      val rgb = FloatArray(width * height * 3)
      val wF = width.toFloat()
      val hF = height.toFloat()

      for (y in 0 until height) {
        val v = y / hF // 0 top -> 1 bottom
        val rowOffset = y * width * 3
        for (x in 0 until width) {
          val u = x / wF

          // Deep blue-hour night sky gradient transitioning into wet city street
          var r: Float
          var g: Float
          var b: Float

          if (v < 0.62f) {
            // Night sky + distant building silhouettes
            val skyT = v / 0.62f
            r = 0.012f + 0.032f * skyT
            g = 0.022f + 0.048f * skyT
            b = 0.052f + 0.075f * skyT

            // Procedural city building skyline
            val bldCol = (u * 11f).toInt()
            val bldHeight = when (bldCol % 5) {
              0 -> 0.22f
              1 -> 0.34f
              2 -> 0.16f
              3 -> 0.28f
              else -> 0.38f
            }
            if (v > bldHeight) {
              // Dark architectural concrete facade
              r *= 0.28f
              g *= 0.32f
              b *= 0.38f

              // Lit apartment/office windows (warm tungsten & cool fluorescent)
              val wx = (u * 55f) % 1f
              val wy = (v * 72f) % 1f
              val cellHash = ((u * 55f).toInt() * 73856093 xor (v * 72f).toInt() * 19349663) and 0xFF
              if (wx in 0.22f..0.72f && wy in 0.25f..0.70f && cellHash < 48) {
                if (cellHash % 3 == 0) {
                  // Cool daylight fluorescent office
                  r += 0.38f; g += 0.56f; b += 0.65f
                } else {
                  // Warm tungsten room
                  r += 0.92f; g += 0.58f; b += 0.24f
                }
              }
            }
          } else {
            // Wet asphalt street with perspective reflections
            val roadT = (v - 0.62f) / 0.38f
            val ripple = 0.85f + 0.15f * sin(u * 90f + sin(v * 45f) * 2f) * cos(v * 140f)
            r = (0.016f + 0.028f * roadT) * ripple
            g = (0.022f + 0.030f * roadT) * ripple
            b = (0.034f + 0.038f * roadT) * ripple

            // Crosswalk lines
            if (v in 0.74f..0.82f && ((u * 9f) % 1f) < 0.45f) {
              r += 0.08f; g += 0.085f; b += 0.09f
            }
          }

          // Bright tungsten streetlamp orb (HDR radiance > 3.5 -> strong red halation!)
          val lamp1Dist = hypot((u - 0.24f) * 1.0f, (v - 0.31f) * (hF / wF))
          if (lamp1Dist < 0.22f) {
            val core = exp(-lamp1Dist * lamp1Dist / 0.00028f) * 4.2f
            val glow = exp(-lamp1Dist * lamp1Dist / 0.0085f) * 0.48f
            r += core * 1.15f + glow * 1.0f
            g += core * 0.86f + glow * 0.68f
            b += core * 0.48f + glow * 0.32f
          }

          // Second distant halogen streetlamp
          val lamp2Dist = hypot((u - 0.78f) * 1.0f, (v - 0.39f) * (hF / wF))
          if (lamp2Dist < 0.18f) {
            val core = exp(-lamp2Dist * lamp2Dist / 0.00018f) * 3.6f
            val glow = exp(-lamp2Dist * lamp2Dist / 0.0065f) * 0.36f
            r += core * 1.1f + glow * 0.95f
            g += core * 0.95f + glow * 0.78f
            b += core * 0.80f + glow * 0.58f
          }

          // Vivid cyan-teal neon storefront bar (triggers CineStill cyberpunk contrast!)
          val dxNeon1 = max(0f, max(0.46f - u, u - 0.74f))
          val dyNeon1 = max(0f, max(0.49f - v, v - 0.515f))
          val dNeon1 = hypot(dxNeon1, dyNeon1 * (hF / wF))
          if (dNeon1 < 0.16f) {
            val tube = exp(-dNeon1 * dNeon1 / 0.00012f) * 3.4f
            val halo = exp(-dNeon1 * dNeon1 / 0.0055f) * 0.32f
            r += tube * 0.38f + halo * 0.10f
            g += tube * 1.05f + halo * 0.78f
            b += tube * 1.25f + halo * 0.95f
          }

          // Warm magenta/amber vertical diner neon sign
          val dxNeon2 = max(0f, max(0.18f - u, u - 0.21f))
          val dyNeon2 = max(0f, max(0.42f - v, v - 0.58f))
          val dNeon2 = hypot(dxNeon2, dyNeon2 * (hF / wF))
          if (dNeon2 < 0.18f) {
            val tube = exp(-dNeon2 * dNeon2 / 0.00014f) * 3.8f
            val halo = exp(-dNeon2 * dNeon2 / 0.006f) * 0.35f
            r += tube * 1.35f + halo * 1.15f
            g += tube * 0.42f + halo * 0.24f
            b += tube * 0.58f + halo * 0.42f
          }

          // Headlights / taillights streak near horizon
          val carL = hypot((u - 0.41f), (v - 0.64f) * (hF / wF))
          val carR = hypot((u - 0.50f), (v - 0.64f) * (hF / wF))
          if (carL < 0.10f) {
            val hl = exp(-carL * carL / 0.00016f) * 4.5f
            r += hl * 1.1f; g += hl * 1.05f; b += hl * 0.95f
          }
          if (carR < 0.10f) {
            val hl = exp(-carR * carR / 0.00016f) * 4.5f
            r += hl * 1.1f; g += hl * 1.05f; b += hl * 0.95f
          }

          // Wet-street specular reflection columns from lamps & neon
          if (v >= 0.62f) {
            val streakNoise = 0.65f + 0.35f * sin(v * 210f + u * 25f)
            val reflAmber = exp(-((u - 0.21f) * (u - 0.21f)) / 0.0045f) * streakNoise * 0.35f * (1f - (v - 0.62f))
            val reflCyan = exp(-((u - 0.60f) * (u - 0.60f)) / 0.012f) * streakNoise * 0.28f * (1f - (v - 0.62f))
            val reflWhite = exp(-((u - 0.455f) * (u - 0.455f)) / 0.006f) * streakNoise * 0.42f * (1f - (v - 0.62f))
            r += reflAmber * 1.2f + reflCyan * 0.12f + reflWhite * 1.0f
            g += reflAmber * 0.45f + reflCyan * 0.85f + reflWhite * 0.92f
            b += reflAmber * 0.25f + reflCyan * 1.05f + reflWhite * 0.82f
          }

          val idx = rowOffset + x * 3
          rgb[idx] = r
          rgb[idx + 1] = g
          rgb[idx + 2] = b
        }
      }

      return LinearImage(
        width = width,
        height = height,
        rgb = rgb,
        isRaw = true,
        iso = 640,
        shutterNs = 16_666_667L, // 1/60s
        cameraModel = "HalideLab Synthetic 14-bit RAW",
      )
    }
  }
}
