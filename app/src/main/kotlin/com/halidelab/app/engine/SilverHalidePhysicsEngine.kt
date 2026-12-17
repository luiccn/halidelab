package com.halidelab.app.engine

import android.graphics.Bitmap
import com.halidelab.app.model.CrystalType
import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.EmulsionProcess
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.MicroscopeChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class DevelopmentProgress(
  val progress: Float,
  val stageLabel: String,
  val etaSeconds: Int,
  val previewBitmap: Bitmap? = null,
)

data class DevelopmentResult(
  val finalBitmap: Bitmap,
  val linearScanned: LinearImage,
  val simulatedCrystalsMillions: Long,
)

data class MicroscopeTelemetry(
  val zoneLabel: String,
  val localLuminance: Float,
  val developedDensityPercent: Int,
  val meanGrainMicrons: Float,
  val halationEnergy: Float,
  val crystalLabel: String = "T-GRAIN · DYE CLOUD",
)

data class MicroscopeResult(
  val bitmap: Bitmap,
  val telemetry: MicroscopeTelemetry,
)

/**
 * Physics Engine v2:
 * - Scene-referred 32-bit float linear light pipeline
 * - Optical lens filters (85B, Y8, O21, R25, G11) & spectral emulsion sensitivity
 * - 3-pass radial-approximating exponential remjet-less halation backscatter
 * - Per-layer gelatin MTF optical diffusion (deeper red layer scatters more than top blue layer)
 * - Eberhard developer-exhaustion adjacency micro-contrast
 * - Resolution-independent physical film-frame silver-halide grain (Half-Frame / 35mm / Medium Format 6x7)
 * - Chemical Push/Pull processing (-1 to +3 stops)
 * - Datasheet-calibrated two-stage Negative H&D x RA-4/Silver Print and E-6 Slide transmittance curves
 * - Subtractive CMY optical density DIR coupler color separation + virtual film scanner
 */
object SilverHalidePhysicsEngine {

  private data class PushPullPhysics(
    val totalGain: Float,
    val effNegGamma: Float,
    val effToe: Float,
    val effGrainAmt: Float,
    val effClump: Float,
  )

  private fun computePushPullPhysics(stock: FilmStock, settings: DevelopSettings): PushPullPhysics {
    val push = settings.pushPullStops.coerceIn(-1.0f, 3.0f)
    val totalGain = 2.0.pow((settings.exposureEv + push * 0.55f).toDouble()).toFloat()
    val effNegGamma = stock.negGamma * (1.0f + push * 0.14f)
    val effToe = stock.toeStrength * (1.0f + push * 0.12f)
    val pushGrainMult = 1.0f + max(0f, push) * 0.22f + min(0f, push) * 0.14f
    val effGrainAmt = stock.grainScale * settings.grainIntensity * pushGrainMult
    val effClump = (stock.grainClumping + push * 0.08f).coerceIn(0.05f, 0.98f)
    return PushPullPhysics(totalGain, effNegGamma, effToe, effGrainAmt, effClump)
  }

  suspend fun develop(
    source: LinearImage,
    settings: DevelopSettings,
    fastMode: Boolean,
    isPaused: () -> Boolean,
    onProgress: suspend (DevelopmentProgress) -> Unit,
  ): DevelopmentResult = coroutineScope {
    val startMs = System.currentTimeMillis()
    val w = source.width
    val h = source.height
    val stock = settings.stock
    val workerCount = if (fastMode) {
      Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    } else {
      (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    }

    val crystalMillions = max(120L, (w.toLong() * h.toLong() * 1225L) / 1_000_000L)

    fun estimateEta(currentProgress: Float): Int {
      if (currentProgress <= 0.03f) return if (fastMode) 4 else 9
      val elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0
      val totalSec = elapsedSec / currentProgress.coerceIn(0.03f, 0.99f)
      return max(1, (totalSec - elapsedSec).roundToInt())
    }

    suspend fun waitIfPaused() {
      while (isPaused()) {
        delay(200)
        ensureActive()
      }
    }

    val pp = computePushPullPhysics(stock, settings)
    val filter = settings.opticalFilter

    // -----------------------------------------------------------------
    // STAGE 1: Optical Filter, Exposure & Spectral Emulsion Sensitivity
    // -----------------------------------------------------------------
    waitIfPaused()
    onProgress(DevelopmentProgress(0.04f, "Exposing emulsion layers…", estimateEta(0.04f)))

    val exposed = FloatArray(w * h * 3)
    val specMat = stock.spectralMatrix

    parallelRows(h, workerCount) { yStart, yEnd ->
      val srcRgb = source.rgb
      for (y in yStart until yEnd) {
        var idx = y * w * 3
        val endIdx = idx + w * 3
        while (idx < endIdx) {
          val r = max(0f, srcRgb[idx] * pp.totalGain * filter.rgbR)
          val g = max(0f, srcRgb[idx + 1] * pp.totalGain * filter.rgbG)
          val b = max(0f, srcRgb[idx + 2] * pp.totalGain * filter.rgbB)
          exposed[idx] = max(0f, specMat[0] * r + specMat[1] * g + specMat[2] * b)
          exposed[idx + 1] = max(0f, specMat[3] * r + specMat[4] * g + specMat[5] * b)
          exposed[idx + 2] = max(0f, specMat[6] * r + specMat[7] * g + specMat[8] * b)
          idx += 3
        }
      }
    }

    waitIfPaused()
    onProgress(DevelopmentProgress(0.16f, "Simulating remjet-less halation…", estimateEta(0.16f)))

    // -----------------------------------------------------------------
    // STAGE 2A: 3-Pass Radial-Approximating Exponential Halation
    // -----------------------------------------------------------------
    val halationAmt = stock.halationIntensity * settings.halationStrength
    if (halationAmt > 0.01f) {
      val threshold = stock.halationThreshold
      val hw = max(8, w / 2)
      val hh = max(8, h / 2)
      val excess = FloatArray(hw * hh)

      parallelRows(hh, workerCount) { yStart, yEnd ->
        for (hy in yStart until yEnd) {
          val sy = min(h - 1, hy * 2)
          val rowBase = sy * w * 3
          val outRow = hy * hw
          for (hx in 0 until hw) {
            val sx = min(w - 1, hx * 2)
            val idx = rowBase + sx * 3
            val r = exposed[idx]
            val g = exposed[idx + 1]
            val b = exposed[idx + 2]
            // Long-wavelength red light penetrates deepest through tri-pack emulsion to the clear base
            val energy = 0.58f * r + 0.34f * g + 0.08f * b
            val over = max(0f, energy - threshold)
            excess[outRow + hx] = if (over > 0f) over / (1f + over * 0.28f) else 0f
          }
        }
      }

      val diag = sqrt((hw * hw + hh * hh).toFloat())
      val coreRadius = max(2, (diag * stock.halationSpreadFraction * 0.38f).roundToInt()).coerceAtMost(40)
      val wideRadius = max(5, (diag * stock.halationSpreadFraction * 1.45f).roundToInt()).coerceAtMost(110)

      val coreHalo = separableExponentialBlur3Pass(excess, hw, hh, coreRadius, workerCount)
      waitIfPaused()
      onProgress(DevelopmentProgress(0.28f, "Scattering red-layer base reflection…", estimateEta(0.28f)))
      val wideHalo = separableExponentialBlur3Pass(excess, hw, hh, wideRadius, workerCount)

      parallelRows(h, workerCount) { yStart, yEnd ->
        for (y in yStart until yEnd) {
          val fy = (y * 0.5f).coerceIn(0f, (hh - 1).toFloat())
          val y0 = fy.toInt()
          val y1 = min(hh - 1, y0 + 1)
          val ty = fy - y0
          val r0 = y0 * hw
          val r1 = y1 * hw
          val dstRow = y * w * 3

          for (x in 0 until w) {
            val fx = (x * 0.5f).coerceIn(0f, (hw - 1).toFloat())
            val x0 = fx.toInt()
            val x1 = min(hw - 1, x0 + 1)
            val tx = fx - x0

            val c00 = coreHalo[r0 + x0]; val c10 = coreHalo[r0 + x1]
            val c01 = coreHalo[r1 + x0]; val c11 = coreHalo[r1 + x1]
            val cVal = (c00 * (1f - tx) + c10 * tx) * (1f - ty) + (c01 * (1f - tx) + c11 * tx) * ty

            val w00 = wideHalo[r0 + x0]; val w10 = wideHalo[r0 + x1]
            val w01 = wideHalo[r1 + x0]; val w11 = wideHalo[r1 + x1]
            val wVal = (w00 * (1f - tx) + w10 * tx) * (1f - ty) + (w01 * (1f - tx) + w11 * tx) * ty

            val scatter = (cVal * 0.72f + wVal * 0.58f) * halationAmt
            val idx = dstRow + x * 3
            if (stock.isMonochrome) {
              exposed[idx] += scatter * 0.35f
              exposed[idx + 1] += scatter * 0.35f
              exposed[idx + 2] += scatter * 0.35f
            } else {
              exposed[idx] += scatter * 1.45f
              exposed[idx + 1] += scatter * 0.26f
              exposed[idx + 2] += scatter * 0.04f
            }
          }
        }
      }
    }

    // -----------------------------------------------------------------
    // STAGE 2B: Per-Layer Gelatin Optical MTF Diffusion
    // -----------------------------------------------------------------
    if (stock.mtfBlurSigma > 0.05f && min(w, h) >= 8) {
      applyGelatinMtfDiffusionParallel(exposed, w, h, stock.mtfBlurSigma, workerCount)
    }

    // Eberhard local luminance map
    val lumaMap = FloatArray(w * h)
    parallelRows(h, workerCount) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val row = y * w
        var idx = row * 3
        for (x in 0 until w) {
          lumaMap[row + x] = 0.25f * exposed[idx] + 0.62f * exposed[idx + 1] + 0.13f * exposed[idx + 2]
          idx += 3
        }
      }
    }
    val localAvgLuma = boxBlurFast(lumaMap, w, h, radius = max(1, min(w, h) / 360), workerCount)

    // -----------------------------------------------------------------
    // STAGE 3: Physical Film-Frame Crystals + Sensitometry + CMY DIR + Scanner
    // -----------------------------------------------------------------
    val scannedRgb = FloatArray(w * h * 3)
    val finalPixels = IntArray(w * h)

    val previewScale = min(1f, 540f / max(w, h).toFloat())
    val prevW = max(1, (w * previewScale).roundToInt())
    val prevH = max(1, (h * previewScale).roundToInt())
    val previewPixels = IntArray(prevW * prevH)
    for (py in 0 until prevH) {
      val sy = min(h - 1, (py / previewScale).toInt())
      val srcRow = sy * w * 3
      val dstRow = py * prevW
      for (px in 0 until prevW) {
        val sx = min(w - 1, (px / previewScale).toInt())
        val l = 0.3f * exposed[srcRow + sx * 3] + 0.55f * exposed[srcRow + sx * 3 + 1] + 0.15f * exposed[srcRow + sx * 3 + 2]
        val latent = (l / (1f + l) * 58f).toInt().coerceIn(8, 62)
        previewPixels[dstRow + px] = (0xFF shl 24) or ((latent + 12) shl 16) or ((latent * 3 / 4) shl 8) or (latent / 2)
      }
    }

    val totalStrips = 16
    val rowsPerStrip = max(1, (h + totalStrips - 1) / totalStrips)
    val coordScale = (2400.0f * settings.filmFormat.refScale) / max(1.0f, max(w, h).toFloat())

    val densityOffset = settings.scanDensity * 0.24f
    val contrastGain = settings.scanContrast
    val warmthR = 1f + settings.scanWarmth * 0.16f
    val warmthB = 1f - settings.scanWarmth * 0.16f
    val tintG = 1f - settings.scanTint * 0.12f

    for (strip in 0 until totalStrips) {
      ensureActive()
      waitIfPaused()

      val yStart = strip * rowsPerStrip
      val yEnd = min(h, yStart + rowsPerStrip)
      if (yStart >= yEnd) break

      val stripHeight = yEnd - yStart
      val subChunks = min(workerCount, stripHeight)
      val chunkRows = max(1, (stripHeight + subChunks - 1) / subChunks)

      val jobs = (0 until subChunks).map { workerIdx ->
        async(Dispatchers.Default) {
          val cyStart = yStart + workerIdx * chunkRows
          val cyEnd = min(yEnd, cyStart + chunkRows)
          if (cyStart >= cyEnd) return@async

          for (y in cyStart until cyEnd) {
            val rowPx = y * w
            var idx = rowPx * 3
            val gy = y.toFloat() * coordScale
            for (x in 0 until w) {
              val gx = x.toFloat() * coordScale
              val localDiff = (lumaMap[rowPx + x] - localAvgLuma[rowPx + x]).coerceIn(-0.45f, 0.45f)
              val adjacencyBoost = 1f + localDiff * stock.adjacencyStrength

              val (dR, dG, dB) = developExposedPixel(
                gx = gx,
                gy = gy,
                eR = exposed[idx],
                eG = exposed[idx + 1],
                eB = exposed[idx + 2],
                adjacencyBoost = adjacencyBoost,
                stock = stock,
                crystalType = settings.crystalOverride.resolve(stock),
                pp = pp,
                densityOffset = densityOffset,
                contrastGain = contrastGain,
                warmthR = warmthR,
                tintG = tintG,
                warmthB = warmthB,
              )

              scannedRgb[idx] = dR
              scannedRgb[idx + 1] = dG
              scannedRgb[idx + 2] = dB

              val rByte = LinearImage.linearToSrgbByte(dR)
              val gByte = LinearImage.linearToSrgbByte(dG)
              val bByte = LinearImage.linearToSrgbByte(dB)
              finalPixels[rowPx + x] = (0xFF shl 24) or (rByte shl 16) or (gByte shl 8) or bByte
              idx += 3
            }
          }
        }
      }
      jobs.awaitAll()

      val pyStart = (yStart * previewScale).toInt().coerceIn(0, prevH)
      val pyEnd = min(prevH, ((yEnd * previewScale).roundToInt()).coerceAtLeast(pyStart + 1))
      for (py in pyStart until pyEnd) {
        val sy = min(h - 1, (py / previewScale).toInt())
        val srcRow = sy * w
        val dstRow = py * prevW
        for (px in 0 until prevW) {
          val sx = min(w - 1, (px / previewScale).toInt())
          previewPixels[dstRow + px] = finalPixels[srcRow + sx]
        }
      }

      val stripFraction = (strip + 1).toFloat() / totalStrips.toFloat()
      val totalProgress = 0.40f + stripFraction * 0.56f
      val pct = (stripFraction * 100f).roundToInt()
      val stage = if (strip < totalStrips - 1) "Developing AgX crystals ($pct%)…" else "Scanning negative & finalizing…"

      val liveBitmap = Bitmap.createBitmap(previewPixels, prevW, prevH, Bitmap.Config.ARGB_8888)
      onProgress(DevelopmentProgress(totalProgress, stage, estimateEta(totalProgress), liveBitmap))

      if (!fastMode) delay(90) else yield()
    }

    val finalBitmap = Bitmap.createBitmap(finalPixels, w, h, Bitmap.Config.ARGB_8888)
    val scannedImage = LinearImage(
      width = w,
      height = h,
      rgb = scannedRgb,
      isRaw = source.isRaw,
      iso = source.iso,
      shutterNs = source.shutterNs,
      cameraModel = source.cameraModel,
    )

    onProgress(DevelopmentProgress(1.0f, "Developed", 0))
    DevelopmentResult(finalBitmap, scannedImage, crystalMillions)
  }

  /**
   * Ultra-fast (~30ms) live preview renderer for the split-screen darkroom editor.
   * Uses the exact same Physics Engine v2 pipeline on a downscaled linear negative so
   * film stocks, aspect crops, filters, push/pull, and scanner sliders update live!
   */
  suspend fun renderLiveEditPreview(
    baseLinear: LinearImage,
    settings: DevelopSettings,
  ): Bitmap = coroutineScope {
    val cropped = baseLinear.centerCropAspectRatio(settings.aspectRatio, settings.swapAspectOrientation)
    val w = cropped.width
    val h = cropped.height
    val stock = settings.stock
    val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    val pp = computePushPullPhysics(stock, settings)
    val filter = settings.opticalFilter
    val sm = stock.spectralMatrix

    val exposed = FloatArray(w * h * 3)
    parallelRows(h, workerCount) { yStart, yEnd ->
      val src = cropped.rgb
      for (y in yStart until yEnd) {
        var idx = y * w * 3
        val end = idx + w * 3
        while (idx < end) {
          val r = max(0f, src[idx] * pp.totalGain * filter.rgbR)
          val g = max(0f, src[idx + 1] * pp.totalGain * filter.rgbG)
          val b = max(0f, src[idx + 2] * pp.totalGain * filter.rgbB)
          exposed[idx] = max(0f, sm[0] * r + sm[1] * g + sm[2] * b)
          exposed[idx + 1] = max(0f, sm[3] * r + sm[4] * g + sm[5] * b)
          exposed[idx + 2] = max(0f, sm[6] * r + sm[7] * g + sm[8] * b)
          idx += 3
        }
      }
    }

    val halationAmt = stock.halationIntensity * settings.halationStrength
    if (halationAmt > 0.01f) {
      val hw = max(8, w / 2)
      val hh = max(8, h / 2)
      val excess = FloatArray(hw * hh)
      for (hy in 0 until hh) {
        val sy = min(h - 1, hy * 2)
        for (hx in 0 until hw) {
          val sx = min(w - 1, hx * 2)
          val idx = (sy * w + sx) * 3
          val en = 0.58f * exposed[idx] + 0.34f * exposed[idx + 1] + 0.08f * exposed[idx + 2]
          val ov = max(0f, en - stock.halationThreshold)
          excess[hy * hw + hx] = if (ov > 0f) ov / (1f + ov * 0.28f) else 0f
        }
      }
      val diag = sqrt((hw * hw + hh * hh).toFloat())
      val coreRadius = max(2, (diag * stock.halationSpreadFraction * 0.38f).roundToInt()).coerceAtMost(40)
      val wideRadius = max(5, (diag * stock.halationSpreadFraction * 1.45f).roundToInt()).coerceAtMost(110)
      val coreHalo = separableExponentialBlur3Pass(excess, hw, hh, coreRadius, workerCount)
      val wideHalo = separableExponentialBlur3Pass(excess, hw, hh, wideRadius, workerCount)

      parallelRows(h, workerCount) { yStart, yEnd ->
        for (y in yStart until yEnd) {
          val fy = (y * 0.5f).coerceIn(0f, (hh - 1).toFloat())
          val y0 = fy.toInt(); val y1 = min(hh - 1, y0 + 1); val ty = fy - y0
          for (x in 0 until w) {
            val fx = (x * 0.5f).coerceIn(0f, (hw - 1).toFloat())
            val x0 = fx.toInt(); val x1 = min(hw - 1, x0 + 1); val tx = fx - x0
            val cVal = (coreHalo[y0 * hw + x0] * (1f - tx) + coreHalo[y0 * hw + x1] * tx) * (1f - ty) +
              (coreHalo[y1 * hw + x0] * (1f - tx) + coreHalo[y1 * hw + x1] * tx) * ty
            val wVal = (wideHalo[y0 * hw + x0] * (1f - tx) + wideHalo[y0 * hw + x1] * tx) * (1f - ty) +
              (wideHalo[y1 * hw + x0] * (1f - tx) + wideHalo[y1 * hw + x1] * tx) * ty
            val sc = (cVal * 0.72f + wVal * 0.58f) * halationAmt
            val idx = (y * w + x) * 3
            if (stock.isMonochrome) {
              exposed[idx] += sc * 0.35f; exposed[idx + 1] += sc * 0.35f; exposed[idx + 2] += sc * 0.35f
            } else {
              exposed[idx] += sc * 1.45f; exposed[idx + 1] += sc * 0.26f; exposed[idx + 2] += sc * 0.04f
            }
          }
        }
      }
    }

    if (stock.mtfBlurSigma > 0.05f && min(w, h) >= 8) {
      applyGelatinMtfDiffusionParallel(exposed, w, h, stock.mtfBlurSigma, workerCount)
    }

    val lumaMap = FloatArray(w * h)
    parallelRows(h, workerCount) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val row = y * w
        var idx = row * 3
        for (x in 0 until w) {
          lumaMap[row + x] = 0.25f * exposed[idx] + 0.62f * exposed[idx + 1] + 0.13f * exposed[idx + 2]
          idx += 3
        }
      }
    }
    val localAvgLuma = boxBlurFast(lumaMap, w, h, radius = max(1, min(w, h) / 360), workerCount)

    val pixels = IntArray(w * h)
    val coordScale = (2400.0f * settings.filmFormat.refScale) / max(1.0f, max(w, h).toFloat())
    val densityOffset = settings.scanDensity * 0.24f
    val contrastGain = settings.scanContrast
    val warmthR = 1f + settings.scanWarmth * 0.16f
    val warmthB = 1f - settings.scanWarmth * 0.16f
    val tintG = 1f - settings.scanTint * 0.12f

    parallelRows(h, workerCount) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val rowPx = y * w
        var idx = rowPx * 3
        val gy = y.toFloat() * coordScale
        for (x in 0 until w) {
          val localDiff = (lumaMap[rowPx + x] - localAvgLuma[rowPx + x]).coerceIn(-0.45f, 0.45f)
          val adjBoost = 1f + localDiff * stock.adjacencyStrength
          val (dR, dG, dB) = developExposedPixel(
            gx = x.toFloat() * coordScale, gy = gy,
            eR = exposed[idx], eG = exposed[idx + 1], eB = exposed[idx + 2],
            adjacencyBoost = adjBoost,
            stock = stock,
            crystalType = settings.crystalOverride.resolve(stock),
            pp = pp,
            densityOffset = densityOffset, contrastGain = contrastGain,
            warmthR = warmthR, tintG = tintG, warmthB = warmthB,
          )
          val rB = LinearImage.linearToSrgbByte(dR)
          val gB = LinearImage.linearToSrgbByte(dG)
          val bB = LinearImage.linearToSrgbByte(dB)
          pixels[rowPx + x] = (0xFF shl 24) or (rB shl 16) or (gB shl 8) or bB
          idx += 3
        }
      }
    }
    Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
  }

  // -------------------------------------------------------------------------
  // GRAIN MICROSCOPE: Interactive Super-Sampled Silver Halide Crystal Loupe
  // -------------------------------------------------------------------------

  fun renderMicroscopePatch(
    source: LinearImage,
    settings: DevelopSettings,
    normX: Float,
    normY: Float,
    magnification: Float,
    channel: MicroscopeChannel,
    outSize: Int = 440,
  ): MicroscopeResult {
    val stock = settings.stock
    val w = source.width
    val h = source.height
    val pp = computePushPullPhysics(stock, settings)
    val filter = settings.opticalFilter
    val specMat = stock.spectralMatrix

    val baseSpan = min(w, h) * 0.34f
    val spanPx = max(14f, baseSpan / magnification.coerceIn(2f, 32f))
    val centerX = normX.coerceIn(0f, 1f) * (w - 1)
    val centerY = normY.coerceIn(0f, 1f) * (h - 1)
    val startX = centerX - spanPx * 0.5f
    val startY = centerY - spanPx * 0.5f

    val pixels = IntArray(outSize * outSize)
    val densityOffset = settings.scanDensity * 0.24f
    val contrastGain = settings.scanContrast
    val warmthR = 1f + settings.scanWarmth * 0.16f
    val warmthB = 1f - settings.scanWarmth * 0.16f
    val tintG = 1f - settings.scanTint * 0.12f

    var sumLuma = 0.0
    var sumDensity = 0.0
    var sumHalation = 0.0

    val filmGrainFreq = (outSize.toFloat() / spanPx).coerceIn(1.5f, 24f)
    val formatCoordScale = (2400.0f * settings.filmFormat.refScale) / max(1.0f, max(w, h).toFloat())

    for (py in 0 until outSize) {
      val fy = (startY + (py.toFloat() / outSize) * spanPx).coerceIn(0f, (h - 1).toFloat())
      val rowOut = py * outSize
      for (px in 0 until outSize) {
        val fx = (startX + (px.toFloat() / outSize) * spanPx).coerceIn(0f, (w - 1).toFloat())

        val (rawR, rawG, rawB) = sampleBilinear(source, fx, fy)
        val linR = max(0f, rawR * pp.totalGain * filter.rgbR)
        val linG = max(0f, rawG * pp.totalGain * filter.rgbG)
        val linB = max(0f, rawB * pp.totalGain * filter.rgbB)

        if (channel == MicroscopeChannel.RAW_NEGATIVE) {
          val rB = LinearImage.linearToSrgbByte(linR / (1f + linR * 0.22f))
          val gB = LinearImage.linearToSrgbByte(linG / (1f + linG * 0.22f))
          val bB = LinearImage.linearToSrgbByte(linB / (1f + linB * 0.22f))
          pixels[rowOut + px] = (0xFF shl 24) or (rB shl 16) or (gB shl 8) or bB
          val l = 0.2126f * linR + 0.7152f * linG + 0.0722f * linB
          sumLuma += l
          sumDensity += (l / (l + 0.35f))
          continue
        }

        var eR = max(1e-5f, specMat[0] * linR + specMat[1] * linG + specMat[2] * linB)
        var eG = max(1e-5f, specMat[3] * linR + specMat[4] * linG + specMat[5] * linB)
        val eB = max(1e-5f, specMat[6] * linR + specMat[7] * linG + specMat[8] * linB)

        val energy = 0.58f * eR + 0.34f * eG + 0.08f * eB
        val halExcess = max(0f, energy - stock.halationThreshold) * stock.halationIntensity * settings.halationStrength
        if (halExcess > 0f && !stock.isMonochrome) {
          eR += halExcess * 0.75f
          eG += halExcess * 0.14f
        }
        sumHalation += halExcess

        val filmX = fx * formatCoordScale * 2.4f
        val filmY = fy * formatCoordScale * 2.4f
        val localLuma = 0.25f * eR + 0.62f * eG + 0.13f * eB
        sumLuma += localLuma

        val resolvedCrystal = settings.crystalOverride.resolve(stock)
        val crystalR = microCrystalField(filmX, filmY, 11, eR, pp.effGrainAmt, pp.effClump, filmGrainFreq, resolvedCrystal, stock.bleachedDyeCloud)
        val crystalG = microCrystalField(filmX, filmY, 29, eG, pp.effGrainAmt, pp.effClump, filmGrainFreq, resolvedCrystal, stock.bleachedDyeCloud)
        val crystalB = microCrystalField(filmX, filmY, 47, eB, pp.effGrainAmt, pp.effClump, filmGrainFreq, resolvedCrystal, stock.bleachedDyeCloud)

        var outR: Float
        var outG: Float
        var outB: Float

        if (stock.isMonochrome) {
          val panE = max(1e-5f, stock.monochromeWeights[0] * eR + stock.monochromeWeights[1] * eG + stock.monochromeWeights[2] * eB)
          val crystalM = microCrystalField(filmX, filmY, 7, panE, pp.effGrainAmt * 1.15f, pp.effClump, filmGrainFreq, resolvedCrystal, stock.bleachedDyeCloud)
          val dev = developCharacteristicCurve(panE * (1f + crystalM), stock, pp.effNegGamma, pp.effToe, 1f, 1f)
          sumDensity += dev
          val toned = applyScannerGrade(dev, densityOffset, contrastGain, stock.baseFloor)
          outR = toned * stock.monochromePaperTone[0] * warmthR
          outG = toned * stock.monochromePaperTone[1] * tintG
          outB = toned * stock.monochromePaperTone[2] * warmthB
        } else {
          val hR = developCharacteristicCurve(eR * (1f + crystalR), stock, pp.effNegGamma, pp.effToe, stock.channelToe[0], stock.channelGamma[0])
          val hG = developCharacteristicCurve(eG * (1f + crystalG), stock, pp.effNegGamma, pp.effToe, stock.channelToe[1], stock.channelGamma[1])
          val hB = developCharacteristicCurve(eB * (1f + crystalB), stock, pp.effNegGamma, pp.effToe, stock.channelToe[2], stock.channelGamma[2])
          sumDensity += (hR + hG + hB) / 3f

          val (dR, dG, dB) = applyCmyDensityDirCouplers(hR, hG, hB, stock)
          val (mR, mG, mB) = applyScannerColorMatrix(dR, dG, dB, stock)
          val residSat = 1f + (stock.saturationBoost - 1f) * 0.45f
          val (satR, satG, satB) = applyChroma(mR, mG, mB, residSat)
          val bR = applyScannerGrade(satR, densityOffset, contrastGain, stock.baseFloor) * warmthR
          val bG = applyScannerGrade(satG, densityOffset, contrastGain, stock.baseFloor) * tintG
          val bB = applyScannerGrade(satB, densityOffset, contrastGain, stock.baseFloor) * warmthB
          val (fR, fG, fB) = applyStockToneCharacter(bR, bG, bB, stock)
          outR = fR; outG = fG; outB = fB
        }

        when (channel) {
          MicroscopeChannel.RED_CYAN -> { outG = outR * 0.22f; outB = outR * 0.18f }
          MicroscopeChannel.GREEN_MAGENTA -> { outR = outG * 0.18f; outB = outG * 0.24f }
          MicroscopeChannel.BLUE_YELLOW -> { outR = outB * 0.16f; outG = outB * 0.28f }
          else -> Unit
        }

        val rB = LinearImage.linearToSrgbByte(outR)
        val gB = LinearImage.linearToSrgbByte(outG)
        val bB = LinearImage.linearToSrgbByte(outB)
        pixels[rowOut + px] = (0xFF shl 24) or (rB shl 16) or (gB shl 8) or bB
      }
    }

    val totalPx = (outSize * outSize).toDouble()
    val avgLuma = (sumLuma / totalPx).toFloat()
    val avgDensity = (sumDensity / totalPx).toFloat().coerceIn(0f, 1f)
    val avgHalation = (sumHalation / totalPx).toFloat()

    val zone = when {
      avgLuma < 0.025f -> "SHADOW · Zone II"
      avgLuma < 0.075f -> "SHADOW · Zone III"
      avgLuma < 0.145f -> "LOW MID · Zone IV"
      avgLuma < 0.26f -> "MIDTONE · Zone V"
      avgLuma < 0.45f -> "HIGH MID · Zone VI"
      avgLuma < 0.78f -> "HIGHLIGHT · Zone VII"
      avgLuma < 1.35f -> "BRIGHT · Zone VIII"
      else -> "SPECULAR · Zone IX+"
    }

    val meanMicrons = (1.65f - avgDensity * 0.92f).coerceIn(0.45f, 2.1f) * pp.effGrainAmt / max(0.5f, settings.filmFormat.refScale)
    val cType = settings.crystalOverride.resolve(stock)
    val cLabel = "${cType.shortLabel} · ${if (stock.bleachedDyeCloud) "DYE CLOUD" else "METALLIC Ag"}"

    return MicroscopeResult(
      bitmap = Bitmap.createBitmap(pixels, outSize, outSize, Bitmap.Config.ARGB_8888),
      telemetry = MicroscopeTelemetry(zone, avgLuma, (avgDensity * 100f).roundToInt(), meanMicrons, avgHalation, cLabel),
    )
  }

  // -------------------------------------------------------------------------
  // Parity Test Entrypoints (Single-Pixel + Full-Frame Synchronous Pipeline)
  // -------------------------------------------------------------------------

  fun developSinglePixelForParity(
    x: Int,
    y: Int,
    frameW: Int,
    frameH: Int,
    rawR: Float,
    rawG: Float,
    rawB: Float,
    settings: DevelopSettings,
  ): Triple<Float, Float, Float> {
    val stock = settings.stock
    val pp = computePushPullPhysics(stock, settings)
    val filter = settings.opticalFilter
    val sm = stock.spectralMatrix
    val lr = max(0f, rawR * pp.totalGain * filter.rgbR)
    val lg = max(0f, rawG * pp.totalGain * filter.rgbG)
    val lb = max(0f, rawB * pp.totalGain * filter.rgbB)
    val eR = max(0f, sm[0] * lr + sm[1] * lg + sm[2] * lb)
    val eG = max(0f, sm[3] * lr + sm[4] * lg + sm[5] * lb)
    val eB = max(0f, sm[6] * lr + sm[7] * lg + sm[8] * lb)

    val coordScale = (2400.0f * settings.filmFormat.refScale) / max(1.0f, max(frameW, frameH).toFloat())
    val gx = x.toFloat() * coordScale
    val gy = y.toFloat() * coordScale

    val densityOffset = settings.scanDensity * 0.24f
    val contrastGain = settings.scanContrast
    val warmthR = 1f + settings.scanWarmth * 0.16f
    val warmthB = 1f - settings.scanWarmth * 0.16f
    val tintG = 1f - settings.scanTint * 0.12f

    return developExposedPixel(
      gx = gx, gy = gy, eR = eR, eG = eG, eB = eB,
      adjacencyBoost = 1.0f,
      stock = stock,
      crystalType = settings.crystalOverride.resolve(stock),
      pp = pp,
      densityOffset = densityOffset, contrastGain = contrastGain,
      warmthR = warmthR, tintG = tintG, warmthB = warmthB,
    )
  }

  /**
   * Synchronous full-frame pipeline (Stages 1 + 2A 3-Pass Halation + 2B Gelatin MTF + Eberhard + Stage 3)
   * with zero Android Bitmap dependency, used to prove 100% end-to-end parity against macOS Swift & Metal.
   */
  fun developFrameSyncForParity(
    w: Int,
    h: Int,
    rawRgb: FloatArray,
    settings: DevelopSettings,
  ): FloatArray {
    val stock = settings.stock
    val pp = computePushPullPhysics(stock, settings)
    val filter = settings.opticalFilter
    val sm = stock.spectralMatrix

    val exposed = FloatArray(w * h * 3)
    for (i in 0 until w * h) {
      val idx = i * 3
      val r = max(0f, rawRgb[idx] * pp.totalGain * filter.rgbR)
      val g = max(0f, rawRgb[idx + 1] * pp.totalGain * filter.rgbG)
      val b = max(0f, rawRgb[idx + 2] * pp.totalGain * filter.rgbB)
      exposed[idx] = max(0f, sm[0] * r + sm[1] * g + sm[2] * b)
      exposed[idx + 1] = max(0f, sm[3] * r + sm[4] * g + sm[5] * b)
      exposed[idx + 2] = max(0f, sm[6] * r + sm[7] * g + sm[8] * b)
    }

    val halationAmt = stock.halationIntensity * settings.halationStrength
    if (halationAmt > 0.01f) {
      val hw = max(8, w / 2)
      val hh = max(8, h / 2)
      val excess = FloatArray(hw * hh)
      for (hy in 0 until hh) {
        val sy = min(h - 1, hy * 2)
        for (hx in 0 until hw) {
          val sx = min(w - 1, hx * 2)
          val idx = (sy * w + sx) * 3
          val energy = 0.58f * exposed[idx] + 0.34f * exposed[idx + 1] + 0.08f * exposed[idx + 2]
          val over = max(0f, energy - stock.halationThreshold)
          excess[hy * hw + hx] = if (over > 0f) over / (1f + over * 0.28f) else 0f
        }
      }
      val diag = sqrt((hw * hw + hh * hh).toFloat())
      val coreRadius = max(2, (diag * stock.halationSpreadFraction * 0.38f).roundToInt()).coerceAtMost(40)
      val wideRadius = max(5, (diag * stock.halationSpreadFraction * 1.45f).roundToInt()).coerceAtMost(110)
      val coreHalo = boxBlur3PassSync(excess, hw, hh, coreRadius)
      val wideHalo = boxBlur3PassSync(excess, hw, hh, wideRadius)

      for (y in 0 until h) {
        val fy = (y * 0.5f).coerceIn(0f, (hh - 1).toFloat())
        val y0 = fy.toInt(); val y1 = min(hh - 1, y0 + 1); val ty = fy - y0
        for (x in 0 until w) {
          val fx = (x * 0.5f).coerceIn(0f, (hw - 1).toFloat())
          val x0 = fx.toInt(); val x1 = min(hw - 1, x0 + 1); val tx = fx - x0
          val cVal = (coreHalo[y0 * hw + x0] * (1f - tx) + coreHalo[y0 * hw + x1] * tx) * (1f - ty) +
            (coreHalo[y1 * hw + x0] * (1f - tx) + coreHalo[y1 * hw + x1] * tx) * ty
          val wVal = (wideHalo[y0 * hw + x0] * (1f - tx) + wideHalo[y0 * hw + x1] * tx) * (1f - ty) +
            (wideHalo[y1 * hw + x0] * (1f - tx) + wideHalo[y1 * hw + x1] * tx) * ty
          val scatter = (cVal * 0.72f + wVal * 0.58f) * halationAmt
          val idx = (y * w + x) * 3
          if (stock.isMonochrome) {
            exposed[idx] += scatter * 0.35f; exposed[idx + 1] += scatter * 0.35f; exposed[idx + 2] += scatter * 0.35f
          } else {
            exposed[idx] += scatter * 1.45f; exposed[idx + 1] += scatter * 0.26f; exposed[idx + 2] += scatter * 0.04f
          }
        }
      }
    }

    if (stock.mtfBlurSigma > 0.05f && min(w, h) >= 8) {
      applyGelatinMtfDiffusionSync(exposed, w, h, stock.mtfBlurSigma)
    }

    val lumaMap = FloatArray(w * h)
    for (i in 0 until w * h) {
      lumaMap[i] = 0.25f * exposed[i * 3] + 0.62f * exposed[i * 3 + 1] + 0.13f * exposed[i * 3 + 2]
    }
    val localAvgLuma = boxBlurSync(lumaMap, w, h, max(1, min(w, h) / 360))

    val out = FloatArray(w * h * 3)
    val coordScale = (2400.0f * settings.filmFormat.refScale) / max(1.0f, max(w, h).toFloat())
    val densityOffset = settings.scanDensity * 0.24f
    val contrastGain = settings.scanContrast
    val warmthR = 1f + settings.scanWarmth * 0.16f
    val warmthB = 1f - settings.scanWarmth * 0.16f
    val tintG = 1f - settings.scanTint * 0.12f

    for (y in 0 until h) {
      val gy = y.toFloat() * coordScale
      for (x in 0 until w) {
        val p = y * w + x
        val idx = p * 3
        val localDiff = (lumaMap[p] - localAvgLuma[p]).coerceIn(-0.45f, 0.45f)
        val adjacencyBoost = 1f + localDiff * stock.adjacencyStrength
        val (dR, dG, dB) = developExposedPixel(
          gx = x.toFloat() * coordScale, gy = gy,
          eR = exposed[idx], eG = exposed[idx + 1], eB = exposed[idx + 2],
          adjacencyBoost = adjacencyBoost,
          stock = stock,
          crystalType = settings.crystalOverride.resolve(stock),
          pp = pp,
          densityOffset = densityOffset, contrastGain = contrastGain,
          warmthR = warmthR, tintG = tintG, warmthB = warmthB,
        )
        out[idx] = dR; out[idx + 1] = dG; out[idx + 2] = dB
      }
    }
    return out
  }

  // -------------------------------------------------------------------------
  // Core Physical Emulsion Math Helpers
  // -------------------------------------------------------------------------

  private fun developExposedPixel(
    gx: Float,
    gy: Float,
    eR: Float,
    eG: Float,
    eB: Float,
    adjacencyBoost: Float,
    stock: FilmStock,
    crystalType: CrystalType,
    pp: PushPullPhysics,
    densityOffset: Float,
    contrastGain: Float,
    warmthR: Float,
    tintG: Float,
    warmthB: Float,
  ): Triple<Float, Float, Float> {
    val dyeCloud = stock.bleachedDyeCloud
    return if (stock.isMonochrome) {
      val panE = max(1e-5f, (stock.monochromeWeights[0] * eR + stock.monochromeWeights[1] * eG + stock.monochromeWeights[2] * eB) * adjacencyBoost)
      val grain = simulateSilverCrystalNoisePhysical(gx, gy, 0, panE, pp.effGrainAmt, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val developed = developCharacteristicCurve(panE * (1f + grain), stock, pp.effNegGamma, pp.effToe, 1f, 1f)
      val toned = applyScannerGrade(developed, densityOffset, contrastGain, stock.baseFloor)
      Triple(
        (toned * stock.monochromePaperTone[0] * warmthR).coerceIn(0f, 1.25f),
        (toned * stock.monochromePaperTone[1] * tintG).coerceIn(0f, 1.25f),
        (toned * stock.monochromePaperTone[2] * warmthB).coerceIn(0f, 1.25f),
      )
    } else {
      val adjR = max(1e-5f, eR * adjacencyBoost)
      val adjG = max(1e-5f, eG * adjacencyBoost)
      val adjB = max(1e-5f, eB * adjacencyBoost)

      val sharedClump = simulateSilverCrystalNoisePhysical(gx, gy, 17, (adjR + adjG + adjB) * 0.333f, pp.effGrainAmt * 0.55f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val gR = sharedClump + simulateSilverCrystalNoisePhysical(gx, gy, 1, adjR, pp.effGrainAmt * 0.62f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val gG = sharedClump + simulateSilverCrystalNoisePhysical(gx, gy, 2, adjG, pp.effGrainAmt * 0.52f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val gB = sharedClump + simulateSilverCrystalNoisePhysical(gx, gy, 3, adjB, pp.effGrainAmt * 0.72f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)

      val hR = developCharacteristicCurve(adjR * (1f + gR), stock, pp.effNegGamma, pp.effToe, stock.channelToe[0], stock.channelGamma[0])
      val hG = developCharacteristicCurve(adjG * (1f + gG), stock, pp.effNegGamma, pp.effToe, stock.channelToe[1], stock.channelGamma[1])
      val hB = developCharacteristicCurve(adjB * (1f + gB), stock, pp.effNegGamma, pp.effToe, stock.channelToe[2], stock.channelGamma[2])

      // Subtractive CMY optical density DIR coupler color separation (deepens vivid colors organically)
      val (cR, cG, cB) = applyCmyDensityDirCouplers(hR, hG, hB, stock)
      // Scanner color inversion matrix
      val (mR, mG, mB) = applyScannerColorMatrix(cR, cG, cB, stock)
      // Gentle residual linear chroma trim
      val residSat = 1f + (stock.saturationBoost - 1f) * 0.45f
      val (satR, satG, satB) = applyChroma(mR, mG, mB, residSat)

      val baseR = applyScannerGrade(satR, densityOffset, contrastGain, stock.baseFloor) * warmthR
      val baseG = applyScannerGrade(satG, densityOffset, contrastGain, stock.baseFloor) * tintG
      val baseB = applyScannerGrade(satB, densityOffset, contrastGain, stock.baseFloor) * warmthB
      applyStockToneCharacter(baseR, baseG, baseB, stock)
    }
  }

  /**
   * Subtractive CMY optical density & DIR coupler model:
   * Converts linear transmittance -> Beer-Lambert optical density D = -log10(T),
   * applies inter-layer DIR density contrast (preserving neutral gray exactly), and converts back via 10^-D.
   */
  private fun applyCmyDensityDirCouplers(
    r: Float,
    g: Float,
    b: Float,
    stock: FilmStock,
  ): Triple<Float, Float, Float> {
    val dC = -log10(max(0.004f, r))
    val dM = -log10(max(0.004f, g))
    val dY = -log10(max(0.004f, b))
    val dAvg = (dC + dM + dY) * 0.33333334f
    val dirBoost = 1.0f + stock.dirCouplerStrength * max(0.0f, stock.saturationBoost - 0.65f)
    val dC2 = max(0.0f, dAvg + ((dC - dAvg) * dirBoost).coerceIn(-1.15f, 1.15f))
    val dM2 = max(0.0f, dAvg + ((dM - dAvg) * dirBoost).coerceIn(-1.15f, 1.15f))
    val dY2 = max(0.0f, dAvg + ((dY - dAvg) * dirBoost).coerceIn(-1.15f, 1.15f))
    return Triple(
      10.0f.pow(-dC2),
      10.0f.pow(-dM2),
      10.0f.pow(-dY2),
    )
  }

  private fun applyScannerColorMatrix(r: Float, g: Float, b: Float, stock: FilmStock): Triple<Float, Float, Float> {
    val sc = stock.scannerMatrix
    return Triple(
      max(0f, sc[0] * r + sc[1] * g + sc[2] * b),
      max(0f, sc[3] * r + sc[4] * g + sc[5] * b),
      max(0f, sc[6] * r + sc[7] * g + sc[8] * b),
    )
  }

  private fun applyChroma(r: Float, g: Float, b: Float, satBoost: Float): Triple<Float, Float, Float> {
    if (abs(satBoost - 1f) < 0.001f) return Triple(r, g, b)
    val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
    return Triple(
      max(0f, luma + (r - luma) * satBoost),
      max(0f, luma + (g - luma) * satBoost),
      max(0f, luma + (b - luma) * satBoost),
    )
  }

  private fun applyStockToneCharacter(r: Float, g: Float, b: Float, stock: FilmStock): Triple<Float, Float, Float> {
    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1.2f)
    val shadowMask = exp(-luma * 14f)
    val highMask = (max(0f, luma - 0.35f) / 0.65f).coerceIn(0f, 1f).pow(1.5f)
    val st = stock.shadowTintRgb
    val ht = stock.highlightTintRgb
    return Triple(
      max(0f, r + shadowMask * st[0] + highMask * ht[0]),
      max(0f, g + shadowMask * st[1] + highMask * ht[1]),
      max(0f, b + shadowMask * st[2] + highMask * ht[2]),
    )
  }

  private fun developCharacteristicCurve(
    exposure: Float,
    stock: FilmStock,
    effNegGamma: Float,
    effToeBase: Float,
    toeMult: Float,
    gammaMult: Float,
  ): Float {
    val e = max(1e-5f, exposure)
    val u = log10(e + 0.0018f) + 0.7447f
    val toe = effToeBase * toeMult
    val shoulderSpread = if (u > 0f) (0.72f + stock.shoulderStrength * 0.34f) else 1.0f

    return if (stock.process == EmulsionProcess.E6_SLIDE) {
      val slope = effNegGamma * gammaMult * 1.12f
      val centered = (u / shoulderSpread) * slope
      if (centered >= 0f) {
        (0.18f + 0.85f * (1f - exp(-centered * 1.28f))).coerceIn(0f, 1.15f)
      } else {
        (0.18f * exp(centered * (1.42f + toe * 0.72f))).coerceIn(0f, 1.15f)
      }
    } else {
      val negLog = 2.35f * effNegGamma * gammaMult * (u / shoulderSpread)
      val negDensity = 1f / (1f + exp(-negLog))
      val paperCentered = (negDensity - 0.50f) * stock.paperGamma * 2.15f
      if (paperCentered >= 0f) {
        (0.18f + 0.84f * (1f - exp(-paperCentered * 1.16f))).coerceIn(0f, 1.15f)
      } else {
        (0.18f * exp(paperCentered * (1.85f + toe * 1.25f))).coerceIn(0f, 1.15f)
      }
    }
  }

  private fun applyScannerGrade(v: Float, densityOffset: Float, contrast: Float, baseFloor: Float): Float {
    val exposed = max(1e-5f, v * 2.0.pow(densityOffset * 3.5).toFloat())
    val contrasted = 0.18f * (exposed / 0.18f).pow(contrast)
    return max(baseFloor, contrasted)
  }

  private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
  }

  /**
   * Deterministic 3x3 Voronoi cellular crystal morphology synthesizer:
   * - TABULAR_T_GRAIN: Flat polygonal/hexagonal platelets aligned parallel to film plane (smooth interior, tight packing)
   * - CUBIC_CLASSIC: Sharp 3D octahedral/cubic silver clumps with high-contrast gritty edges
   * - CORE_SHELL_DELTA: Large epitaxial hexagonal shell + dense silver iodide core (Delta 3200)
   * - bleachedDyeCloud: Diffuses oxidized CMY dye clouds radially outward vs crisp unbleached metallic B&W silver
   */
  private fun voronoiCrystalSignal(
    fx: Float,
    fy: Float,
    seed: Int,
    crystalType: CrystalType,
    bleachedDyeCloud: Boolean,
  ): Float {
    val ix = floor(fx).toInt()
    val iy = floor(fy).toInt()
    var minD1Sq = 1e9f
    var minD2Sq = 1e9f
    var bestVal = 0f

    for (dy in -1..1) {
      val cyCell = iy + dy
      for (dx in -1..1) {
        val cxCell = ix + dx
        val px = cxCell.toFloat() + 0.14f + 0.72f * hashFloat(cxCell, cyCell, seed)
        val py = cyCell.toFloat() + 0.14f + 0.72f * hashFloat(cxCell, cyCell, seed + 53)
        val ddx = fx - px
        val ddy = fy - py
        val dSq = ddx * ddx + ddy * ddy
        if (dSq < minD1Sq) {
          minD2Sq = minD1Sq
          minD1Sq = dSq
          bestVal = (hashFloat(cxCell, cyCell, seed + 137) - 0.5f) * 2.0f
        } else if (dSq < minD2Sq) {
          minD2Sq = dSq
        }
      }
    }

    val d1 = sqrt(minD1Sq)
    val d2 = sqrt(minD2Sq)
    val edgeDist = max(0f, d2 - d1)

    return when (crystalType) {
      CrystalType.TABULAR_T_GRAIN -> {
        val platelet = smoothstep(0.0f, 0.24f, edgeDist) * (1.0f - smoothstep(0.46f, 0.78f, d1))
        if (bleachedDyeCloud) {
          val shape = exp(-minD1Sq * 2.8f) * 0.58f + platelet * 0.42f
          bestVal * shape * 1.15f
        } else {
          val shape = platelet * 0.78f + exp(-minD1Sq * 5.0f) * 0.22f
          bestVal * shape * 1.32f
        }
      }
      CrystalType.CUBIC_CLASSIC -> {
        val speck = exp(-minD1Sq * 8.5f)
        if (bleachedDyeCloud) {
          val shape = exp(-minD1Sq * 3.8f) * 0.65f + speck * 0.35f
          bestVal * shape * 1.40f
        } else {
          val shape = speck * 0.82f + (1.0f - smoothstep(0.0f, 0.42f, d1)) * 0.35f
          bestVal * shape * 1.65f
        }
      }
      CrystalType.CORE_SHELL_DELTA -> {
        val core = exp(-minD1Sq * 5.0f)
        val shell = smoothstep(0.0f, 0.22f, edgeDist) * (1.0f - smoothstep(0.50f, 0.85f, d1))
        val shape = if (bleachedDyeCloud) (core * 0.55f + shell * 0.45f) else (core * 0.65f + shell * 0.55f)
        bestVal * shape * 1.48f
      }
    }
  }

  /**
   * Resolution-independent physical film-frame silver halide crystal & dye-cloud model.
   * Combines Wiener-shaped fine lattice noise with true 3x3 Voronoi crystal morphology!
   */
  private fun simulateSilverCrystalNoisePhysical(
    gx: Float,
    gy: Float,
    layerSeed: Int,
    exposure: Float,
    grainAmt: Float,
    clumping: Float,
    shadowSuppression: Float,
    crystalType: CrystalType,
    bleachedDyeCloud: Boolean,
  ): Float {
    if (grainAmt <= 0.001f) return 0f

    val pFast = 1f - exp(-exposure * 9.5f)
    val pMed = 1f - exp(-exposure * 2.8f)
    val pFine = 1f - exp(-exposure * 0.75f)

    val dltScale = 1f - shadowSuppression * exp(-exposure * 12f)
    val envFast = sqrt(max(0f, pFast * (1f - pFast * 0.72f))) * dltScale
    val envMed = sqrt(max(0f, pMed * (1f - pMed * 0.62f)))
    val envFine = sqrt(max(0f, pFine * (1f - pFine * 0.45f)))

    val freqMult = when (crystalType) {
      CrystalType.TABULAR_T_GRAIN -> 0.78f
      CrystalType.CUBIC_CLASSIC -> 0.95f
      CrystalType.CORE_SHELL_DELTA -> 0.56f
    }

    val nFine = if (bleachedDyeCloud) {
      sampleLatticeGaussian(gx * 0.85f, gy * 0.85f, layerSeed) * 0.72f
    } else {
      val grit = if (crystalType == CrystalType.CUBIC_CLASSIC) 1.12f else 0.92f
      sampleLatticeGaussian(gx, gy, layerSeed) * grit
    }
    val nMed = voronoiCrystalSignal(gx * 0.48f * freqMult, gy * 0.48f * freqMult, layerSeed + 31, crystalType, bleachedDyeCloud)
    val nCoarse = voronoiCrystalSignal(gx * 0.24f * freqMult, gy * 0.24f * freqMult, layerSeed + 67, crystalType, bleachedDyeCloud)

    val combined = nFine * envFine * 0.50f + nMed * envMed * (0.52f + clumping * 0.35f) + nCoarse * envFast * (0.34f + clumping * 0.42f)
    return (combined * 0.175f * grainAmt).coerceIn(-0.62f, 0.85f)
  }

  private fun sampleLatticeGaussian(fx: Float, fy: Float, seed: Int): Float {
    val ix = floor(fx).toInt()
    val iy = floor(fy).toInt()
    val tx = fx - ix
    val ty = fy - iy
    val g00 = gaussianHash(ix, iy, seed)
    val g10 = gaussianHash(ix + 1, iy, seed)
    val g01 = gaussianHash(ix, iy + 1, seed)
    val g11 = gaussianHash(ix + 1, iy + 1, seed)
    val v = (g00 * (1f - tx) + g10 * tx) * (1f - ty) + (g01 * (1f - tx) + g11 * tx) * ty
    val comp = 1.0f + 0.72f * (tx * (1f - tx) + ty * (1f - ty))
    return v * comp
  }

  private fun microCrystalField(
    filmX: Float,
    filmY: Float,
    seed: Int,
    exposure: Float,
    grainAmt: Float,
    clumping: Float,
    zoomFreq: Float,
    crystalType: CrystalType,
    bleachedDyeCloud: Boolean,
  ): Float {
    if (grainAmt <= 0.001f) return 0f
    val freqMult = when (crystalType) {
      CrystalType.TABULAR_T_GRAIN -> 0.82f
      CrystalType.CUBIC_CLASSIC -> 1.05f
      CrystalType.CORE_SHELL_DELTA -> 0.58f
    }
    val coarse = voronoiCrystalSignal(filmX * 0.55f * freqMult, filmY * 0.55f * freqMult, seed + 13, crystalType, bleachedDyeCloud)
    val medium = voronoiCrystalSignal(filmX * 1.15f * freqMult, filmY * 1.15f * freqMult, seed + 41, crystalType, bleachedDyeCloud)
    val fine = voronoiCrystalSignal(filmX * 2.25f * freqMult, filmY * 2.25f * freqMult, seed + 97, crystalType, bleachedDyeCloud)
    val shadowFactor = exp(-exposure * 4.5f)
    val midFactor = (exposure * 3.2f) * exp(-exposure * 1.3f)
    val highFactor = 1f - exp(-exposure * 1.6f)
    val rawField = coarse * (0.40f + shadowFactor * 0.52f + clumping * 0.25f) +
      medium * (0.48f + midFactor * 0.55f) +
      fine * (0.30f + highFactor * 0.34f)
    val zoomBoost = 0.88f + min(1.0f, zoomFreq / 10f) * 0.55f
    return (rawField * 0.30f * grainAmt * zoomBoost).coerceIn(-0.72f, 0.95f)
  }

  private fun smoothCrystalLayer(x: Float, y: Float, seed: Int): Float {
    val ix = floor(x).toInt()
    val iy = floor(y).toInt()
    val fx = x - ix
    val fy = y - iy
    val ux = fx * fx * (3f - 2f * fx)
    val uy = fy * fy * (3f - 2f * fy)
    val a = hashFloat(ix, iy, seed)
    val b = hashFloat(ix + 1, iy, seed)
    val c = hashFloat(ix, iy + 1, seed)
    val d = hashFloat(ix + 1, iy + 1, seed)
    val interp = (a * (1f - ux) + b * ux) * (1f - uy) + (c * (1f - ux) + d * ux) * uy
    return interp * 2f - 1f
  }

  private fun hashFloat(x: Int, y: Int, seed: Int): Float {
    var h = x * 374761393 + y * 668265263 + seed * 1442695041
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0x7FFFFFFF).toFloat() / 2147483647f
  }

  private fun gaussianHash(x: Int, y: Int, seed: Int): Float {
    val u1 = hashFloat(x, y, seed)
    val u2 = hashFloat(x + 19, y - 7, seed + 101)
    val u3 = hashFloat(x - 13, y + 23, seed + 211)
    return (u1 + u2 + u3 - 1.5f) * 2.0f
  }

  private fun sampleBilinear(img: LinearImage, fx: Float, fy: Float): Triple<Float, Float, Float> {
    val w = img.width
    val h = img.height
    val x0 = fx.toInt().coerceIn(0, w - 1)
    val y0 = fy.toInt().coerceIn(0, h - 1)
    val x1 = min(w - 1, x0 + 1)
    val y1 = min(h - 1, y0 + 1)
    val tx = fx - x0
    val ty = fy - y0
    val i00 = (y0 * w + x0) * 3; val i10 = (y0 * w + x1) * 3
    val i01 = (y1 * w + x0) * 3; val i11 = (y1 * w + x1) * 3
    val src = img.rgb
    val w00 = (1f - tx) * (1f - ty); val w10 = tx * (1f - ty); val w01 = (1f - tx) * ty; val w11 = tx * ty
    return Triple(
      src[i00] * w00 + src[i10] * w10 + src[i01] * w01 + src[i11] * w11,
      src[i00 + 1] * w00 + src[i10 + 1] * w10 + src[i01 + 1] * w01 + src[i11 + 1] * w11,
      src[i00 + 2] * w00 + src[i10 + 2] * w10 + src[i01 + 2] * w01 + src[i11 + 2] * w11,
    )
  }

  /**
   * Per-layer gelatin optical MTF diffusion (separable 3-tap [0.25, 0.50, 0.25]):
   * Bottom red emulsion layer diffuses slightly more than green, which diffuses more than top blue layer.
   */
  private suspend fun applyGelatinMtfDiffusionParallel(
    rgb: FloatArray,
    w: Int,
    h: Int,
    mtfSigma: Float,
    workers: Int,
  ) {
    val step = max(1, (max(w, h) / 2600f).roundToInt())
    val resScale = (max(w, h) / 2400f).coerceIn(0.22f, 1.0f)
    val alphaR = min(0.32f, mtfSigma * 0.28f) * resScale
    val alphaG = min(0.20f, mtfSigma * 0.16f) * resScale
    val alphaB = min(0.10f, mtfSigma * 0.07f) * resScale
    val temp = FloatArray(w * h * 3)

    parallelRows(h, workers) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val row = y * w
        for (x in 0 until w) {
          val xm = max(0, x - step)
          val xp = min(w - 1, x + step)
          val iL = (row + xm) * 3; val iC = (row + x) * 3; val iR = (row + xp) * 3
          temp[iC] = 0.25f * rgb[iL] + 0.50f * rgb[iC] + 0.25f * rgb[iR]
          temp[iC + 1] = 0.25f * rgb[iL + 1] + 0.50f * rgb[iC + 1] + 0.25f * rgb[iR + 1]
          temp[iC + 2] = 0.25f * rgb[iL + 2] + 0.50f * rgb[iC + 2] + 0.25f * rgb[iR + 2]
        }
      }
    }

    parallelRows(h, workers) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val ym = max(0, y - step)
        val yp = min(h - 1, y + step)
        for (x in 0 until w) {
          val iU = (ym * w + x) * 3; val iC = (y * w + x) * 3; val iD = (yp * w + x) * 3
          val bR = 0.25f * temp[iU] + 0.50f * temp[iC] + 0.25f * temp[iD]
          val bG = 0.25f * temp[iU + 1] + 0.50f * temp[iC + 1] + 0.25f * temp[iD + 1]
          val bB = 0.25f * temp[iU + 2] + 0.50f * temp[iC + 2] + 0.25f * temp[iD + 2]
          rgb[iC] = rgb[iC] * (1f - alphaR) + bR * alphaR
          rgb[iC + 1] = rgb[iC + 1] * (1f - alphaG) + bG * alphaG
          rgb[iC + 2] = rgb[iC + 2] * (1f - alphaB) + bB * alphaB
        }
      }
    }
  }

  private fun applyGelatinMtfDiffusionSync(rgb: FloatArray, w: Int, h: Int, mtfSigma: Float) {
    val step = max(1, (max(w, h) / 2600f).roundToInt())
    val resScale = (max(w, h) / 2400f).coerceIn(0.22f, 1.0f)
    val alphaR = min(0.32f, mtfSigma * 0.28f) * resScale
    val alphaG = min(0.20f, mtfSigma * 0.16f) * resScale
    val alphaB = min(0.10f, mtfSigma * 0.07f) * resScale
    val temp = FloatArray(w * h * 3)
    for (y in 0 until h) {
      val row = y * w
      for (x in 0 until w) {
        val xm = max(0, x - step); val xp = min(w - 1, x + step)
        val iL = (row + xm) * 3; val iC = (row + x) * 3; val iR = (row + xp) * 3
        temp[iC] = 0.25f * rgb[iL] + 0.50f * rgb[iC] + 0.25f * rgb[iR]
        temp[iC + 1] = 0.25f * rgb[iL + 1] + 0.50f * rgb[iC + 1] + 0.25f * rgb[iR + 1]
        temp[iC + 2] = 0.25f * rgb[iL + 2] + 0.50f * rgb[iC + 2] + 0.25f * rgb[iR + 2]
      }
    }
    for (y in 0 until h) {
      val ym = max(0, y - step); val yp = min(h - 1, y + step)
      for (x in 0 until w) {
        val iU = (ym * w + x) * 3; val iC = (y * w + x) * 3; val iD = (yp * w + x) * 3
        val bR = 0.25f * temp[iU] + 0.50f * temp[iC] + 0.25f * temp[iD]
        val bG = 0.25f * temp[iU + 1] + 0.50f * temp[iC + 1] + 0.25f * temp[iD + 1]
        val bB = 0.25f * temp[iU + 2] + 0.50f * temp[iC + 2] + 0.25f * temp[iD + 2]
        rgb[iC] = rgb[iC] * (1f - alphaR) + bR * alphaR
        rgb[iC + 1] = rgb[iC + 1] * (1f - alphaG) + bG * alphaG
        rgb[iC + 2] = rgb[iC + 2] * (1f - alphaB) + bB * alphaB
      }
    }
  }

  private suspend fun separableExponentialBlur3Pass(
    src: FloatArray,
    w: Int,
    h: Int,
    radius: Int,
    workers: Int,
  ): FloatArray {
    // 3-pass sliding-window blur converges to a smooth circular Gaussian-exponential PSF in O(N) time
    val p1 = boxBlurFast(src, w, h, radius, workers)
    val p2 = boxBlurFast(p1, w, h, max(1, (radius * 0.72f).roundToInt()), workers)
    return boxBlurFast(p2, w, h, max(1, (radius * 0.52f).roundToInt()), workers)
  }

  private fun boxBlur3PassSync(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    val p1 = boxBlurSync(src, w, h, radius)
    val p2 = boxBlurSync(p1, w, h, max(1, (radius * 0.72f).roundToInt()))
    return boxBlurSync(p2, w, h, max(1, (radius * 0.52f).roundToInt()))
  }

  private fun boxBlurSync(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    val r = max(1, radius)
    val inv = 1f / (2 * r + 1)
    val temp = FloatArray(w * h)
    val out = FloatArray(w * h)
    for (y in 0 until h) {
      val row = y * w
      var sum = src[row] * (r + 1)
      for (i in 1..r) sum += src[row + min(w - 1, i)]
      for (x in 0 until w) {
        temp[row + x] = sum * inv
        sum += src[row + min(w - 1, x + r + 1)] - src[row + max(0, x - r)]
      }
    }
    for (x in 0 until w) {
      var sum = temp[x] * (r + 1)
      for (i in 1..r) sum += temp[min(h - 1, i) * w + x]
      for (y in 0 until h) {
        out[y * w + x] = sum * inv
        sum += temp[min(h - 1, y + r + 1) * w + x] - temp[max(0, y - r) * w + x]
      }
    }
    return out
  }

  private suspend fun boxBlurFast(
    src: FloatArray,
    w: Int,
    h: Int,
    radius: Int,
    workers: Int,
  ): FloatArray = coroutineScope {
    val r = max(1, radius)
    val inv = 1f / (2 * r + 1)
    val temp = FloatArray(w * h)
    val out = FloatArray(w * h)

    parallelRows(h, workers) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val row = y * w
        var sum = src[row] * (r + 1)
        for (i in 1..r) sum += src[row + min(w - 1, i)]
        for (x in 0 until w) {
          temp[row + x] = sum * inv
          sum += src[row + min(w - 1, x + r + 1)] - src[row + max(0, x - r)]
        }
      }
    }

    parallelRows(w, workers) { xStart, xEnd ->
      for (x in xStart until xEnd) {
        var sum = temp[x] * (r + 1)
        for (i in 1..r) sum += temp[min(h - 1, i) * w + x]
        for (y in 0 until h) {
          out[y * w + x] = sum * inv
          sum += temp[min(h - 1, y + r + 1) * w + x] - temp[max(0, y - r) * w + x]
        }
      }
    }
    out
  }

  private suspend fun parallelRows(
    total: Int,
    workers: Int,
    block: (start: Int, end: Int) -> Unit,
  ) = coroutineScope {
    val count = min(workers, max(1, total))
    if (count <= 1) {
      block(0, total)
      return@coroutineScope
    }
    val chunk = (total + count - 1) / count
    (0 until count).map { i ->
      async(Dispatchers.Default) {
        val s = i * chunk
        val e = min(total, s + chunk)
        if (s < e) block(s, e)
      }
    }.awaitAll()
  }
}
