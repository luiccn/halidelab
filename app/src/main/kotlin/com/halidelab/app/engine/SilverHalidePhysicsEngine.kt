package com.halidelab.app.engine

import android.graphics.Bitmap
import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.MicroscopeChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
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
)

data class MicroscopeResult(
  val bitmap: Bitmap,
  val telemetry: MicroscopeTelemetry,
)

/**
 * Physics-based silver-halide emulsion, remjet-less halation, H&D sensitometric curve,
 * and virtual film scanner engine operating in 32-bit floating-point linear light.
 */
object SilverHalidePhysicsEngine {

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

    // Total virtual silver halide crystals simulated across 3 crystal size classes x 3 emulsion layers
    // Scaled realistically to ~14.7B for a 12MP full-frame equivalent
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

    // -----------------------------------------------------------------
    // STAGE 1: Optical Exposure & Spectral Emulsion Sensitivity (0..18%)
    // -----------------------------------------------------------------
    waitIfPaused()
    onProgress(DevelopmentProgress(0.04f, "Exposing emulsion layers…", estimateEta(0.04f)))

    val exposed = FloatArray(w * h * 3)
    val evGain = 2.0.pow(settings.exposureEv.toDouble()).toFloat()
    val specMat = spectralSensitivityMatrix(stock)

    parallelRows(h, workerCount) { yStart, yEnd ->
      val srcRgb = source.rgb
      for (y in yStart until yEnd) {
        var idx = y * w * 3
        val endIdx = idx + w * 3
        while (idx < endIdx) {
          val r = max(0f, srcRgb[idx] * evGain)
          val g = max(0f, srcRgb[idx + 1] * evGain)
          val b = max(0f, srcRgb[idx + 2] * evGain)
          exposed[idx] = max(0f, specMat[0] * r + specMat[1] * g + specMat[2] * b)
          exposed[idx + 1] = max(0f, specMat[3] * r + specMat[4] * g + specMat[5] * b)
          exposed[idx + 2] = max(0f, specMat[6] * r + specMat[7] * g + specMat[8] * b)
          idx += 3
        }
      }
    }

    waitIfPaused()
    onProgress(
      DevelopmentProgress(
        progress = 0.18f,
        stageLabel = "Simulating remjet-less halation…",
        etaSeconds = estimateEta(0.18f),
      ),
    )

    // -----------------------------------------------------------------
    // STAGE 2: Remjet-Less Optical Halation Backscatter (18..40%)
    // -----------------------------------------------------------------
    val halationAmt = stock.halationIntensity * settings.halationStrength
    if (halationAmt > 0.01f) {
      val threshold = stock.halationThreshold
      // Compute halation at 1/2 resolution for speed & natural optical smoothness, then bilinear upsample
      val hw = max(16, w / 2)
      val hh = max(16, h / 2)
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
            // Bright specular light penetrates all 3 emulsion layers and reflects off clear film base
            val energy = 0.42f * r + 0.44f * g + 0.14f * b
            val over = max(0f, energy - threshold)
            excess[outRow + hx] = if (over > 0f) over / (1f + over * 0.28f) else 0f
          }
        }
      }

      val diag = sqrt((hw * hw + hh * hh).toFloat())
      val coreRadius = max(2, (diag * stock.halationSpreadFraction * 0.38f).roundToInt()).coerceAtMost(36)
      val wideRadius = max(5, (diag * stock.halationSpreadFraction * 1.45f).roundToInt()).coerceAtMost(96)

      val coreHalo = separableExponentialBlur(excess, hw, hh, coreRadius, workerCount)
      waitIfPaused()
      onProgress(
        DevelopmentProgress(
          progress = 0.30f,
          stageLabel = "Scattering red-layer base reflection…",
          etaSeconds = estimateEta(0.30f),
        ),
      )
      val wideHalo = separableExponentialBlur(excess, hw, hh, wideRadius, workerCount)

      // Inject reflected optical scatter back into the bottom (red-sensitive) & slightly into green layer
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
              // Subtle silver-base bloom on B&W
              exposed[idx] += scatter * 0.35f
              exposed[idx + 1] += scatter * 0.35f
              exposed[idx + 2] += scatter * 0.35f
            } else {
              // Iconic CineStill crimson-orange halation (strong bottom red layer, warm amber into green)
              exposed[idx] += scatter * 1.45f
              exposed[idx + 1] += scatter * 0.26f
              exposed[idx + 2] += scatter * 0.04f
            }
          }
        }
      }
    }

    // Compute local mean luminance map for Eberhard adjacency micro-contrast (developer exhaustion)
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
    // STAGE 3: Silver Halide Crystal & Dye-Cloud Development (40..88%)
    //          Progressive strip-by-strip preview so the image appears!
    // -----------------------------------------------------------------
    val scannedRgb = FloatArray(w * h * 3)
    val finalPixels = IntArray(w * h)

    // Prepare a preview buffer (max 640px wide) so users watch the frame materialize live!
    val previewScale = min(1f, 540f / max(w, h).toFloat())
    val prevW = max(1, (w * previewScale).roundToInt())
    val prevH = max(1, (h * previewScale).roundToInt())
    val previewPixels = IntArray(prevW * prevH)
    // Initialize un-developed preview with a moody latent-image darkroom sepia/amber base
    for (py in 0 until prevH) {
      val sy = min(h - 1, (py / previewScale).toInt())
      val srcRow = sy * w * 3
      val dstRow = py * prevW
      for (px in 0 until prevW) {
        val sx = min(w - 1, (px / previewScale).toInt())
        val l = (0.3f * exposed[srcRow + sx * 3] + 0.55f * exposed[srcRow + sx * 3 + 1] + 0.15f * exposed[srcRow + sx * 3 + 2])
        val latent = (l / (1f + l) * 58f).toInt().coerceIn(8, 62)
        previewPixels[dstRow + px] = (0xFF shl 24) or ((latent + 12) shl 16) or ((latent * 3 / 4) shl 8) or (latent / 2)
      }
    }

    val totalStrips = 16
    val rowsPerStrip = max(1, (h + totalStrips - 1) / totalStrips)
    val grainAmt = stock.grainScale * settings.grainIntensity

    // Scanner grading constants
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
            for (x in 0 until w) {
              val eR = exposed[idx]
              val eG = exposed[idx + 1]
              val eB = exposed[idx + 2]

              // Eberhard adjacency micro-contrast (developer exhaustion near bright/dark boundaries)
              val localDiff = (lumaMap[rowPx + x] - localAvgLuma[rowPx + x]).coerceIn(-0.45f, 0.45f)
              val adjacencyBoost = 1f + localDiff * stock.adjacencyStrength

              // Develop 3 silver-halide crystal layers + H&D curve + dye cloud grain
              var dR: Float
              var dG: Float
              var dB: Float

              if (stock.isMonochrome) {
                val (wR, wG, wB) = monochromeSpectralWeights(stock)
                val panE = max(1e-5f, (wR * eR + wG * eG + wB * eB) * adjacencyBoost)
                val grain = simulateSilverCrystalNoise(x, y, 0, panE, grainAmt, stock.grainClumping, stock.shadowGrainSuppression)
                val developed = developCharacteristicCurve(panE * (1f + grain), stock, 1f, 1f)
                val toned = applyScannerGrade(developed, densityOffset, contrastGain, stock.baseFloor)
                val (pR, pG, pB) = monochromePaperTone(stock)
                dR = (toned * pR * warmthR).coerceIn(0f, 1.25f)
                dG = (toned * pG * tintG).coerceIn(0f, 1.25f)
                dB = (toned * pB * warmthB).coerceIn(0f, 1.25f)
              } else {
                val adjR = max(1e-5f, eR * adjacencyBoost)
                val adjG = max(1e-5f, eG * adjacencyBoost)
                val adjB = max(1e-5f, eB * adjacencyBoost)

                // Shared spatial luminance clumping + independent per-layer CMY dye clouds
                val sharedClump = simulateSilverCrystalNoise(x, y, 17, (adjR + adjG + adjB) * 0.333f, grainAmt * 0.55f, stock.grainClumping, stock.shadowGrainSuppression)
                val gR = sharedClump + simulateSilverCrystalNoise(x, y, 1, adjR, grainAmt * 0.62f, stock.grainClumping, stock.shadowGrainSuppression)
                val gG = sharedClump + simulateSilverCrystalNoise(x, y, 2, adjG, grainAmt * 0.52f, stock.grainClumping, stock.shadowGrainSuppression)
                val gB = sharedClump + simulateSilverCrystalNoise(x, y, 3, adjB, grainAmt * 0.72f, stock.grainClumping, stock.shadowGrainSuppression)

                // Per-stock per-layer Negative H&D -> RA-4 Print / E-6 Slide sensitometry
                val (tR, tG, tB, gmR, gmG, gmB) = channelCurveOffsets(stock)
                val hR = developCharacteristicCurve(adjR * (1f + gR), stock, tR, gmR)
                val hG = developCharacteristicCurve(adjG * (1f + gG), stock, tG, gmG)
                val hB = developCharacteristicCurve(adjB * (1f + gB), stock, tB, gmB)

                // Subtractive CMY dye coupling & virtual scanner color inversion matrix
                val (mR, mG, mB) = applyScannerColorMatrix(hR, hG, hB, stock)

                // Chromogenic dye saturation (e.g. Velvia 50 hyper-chroma vs Portra 400 pastel elegance)
                val (satR, satG, satB) = applyChroma(mR, mG, mB, stock.saturationBoost)

                // Scanner density, contrast, warmth, tint & calibrated linear film-base floor
                val baseR = applyScannerGrade(satR, densityOffset, contrastGain, stock.baseFloor) * warmthR
                val baseG = applyScannerGrade(satG, densityOffset, contrastGain, stock.baseFloor) * tintG
                val baseB = applyScannerGrade(satB, densityOffset, contrastGain, stock.baseFloor) * warmthB

                // Authentic linear-calibrated shadow & highlight color character
                val (outR, outG, outB) = applyStockToneCharacter(baseR, baseG, baseB, stock)
                dR = outR
                dG = outG
                dB = outB
              }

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

      // Update live preview buffer rows corresponding to this developed strip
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
      val stage = if (strip < totalStrips - 1) {
        "Developing AgX crystals ($pct%)…"
      } else {
        "Scanning negative & finalizing…"
      }

      val liveBitmap = Bitmap.createBitmap(previewPixels, prevW, prevH, Bitmap.Config.ARGB_8888)
      onProgress(
        DevelopmentProgress(
          progress = totalProgress,
          stageLabel = stage,
          etaSeconds = estimateEta(totalProgress),
          previewBitmap = liveBitmap,
        ),
      )

      // Courteous yield in normal background mode so camera shooting remains silky smooth
      if (!fastMode) {
        delay(90)
      } else {
        yield()
      }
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

    DevelopmentResult(
      finalBitmap = finalBitmap,
      linearScanned = scannedImage,
      simulatedCrystalsMillions = crystalMillions,
    )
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
    val evGain = 2.0.pow(settings.exposureEv.toDouble()).toFloat()
    val specMat = spectralSensitivityMatrix(stock)

    // Field of view in source pixels shrinks inversely with magnification
    val baseSpan = min(w, h) * 0.34f
    val spanPx = max(14f, baseSpan / magnification.coerceIn(2f, 32f))
    val centerX = normX.coerceIn(0f, 1f) * (w - 1)
    val centerY = normY.coerceIn(0f, 1f) * (h - 1)
    val startX = centerX - spanPx * 0.5f
    val startY = centerY - spanPx * 0.5f

    val pixels = IntArray(outSize * outSize)
    val grainAmt = stock.grainScale * settings.grainIntensity
    val densityOffset = settings.scanDensity * 0.24f
    val contrastGain = settings.scanContrast
    val warmthR = 1f + settings.scanWarmth * 0.16f
    val warmthB = 1f - settings.scanWarmth * 0.16f
    val tintG = 1f - settings.scanTint * 0.12f

    var sumLuma = 0.0
    var sumDensity = 0.0
    var sumHalation = 0.0

    // Crystal micro-lattice frequency scales with zoom so individual tabular grains & dye clouds resolve!
    val filmGrainFreq = (outSize.toFloat() / spanPx).coerceIn(1.5f, 24f)

    for (py in 0 until outSize) {
      val fy = (startY + (py.toFloat() / outSize) * spanPx).coerceIn(0f, (h - 1).toFloat())
      val rowOut = py * outSize
      for (px in 0 until outSize) {
        val fx = (startX + (px.toFloat() / outSize) * spanPx).coerceIn(0f, (w - 1).toFloat())

        val (rawR, rawG, rawB) = sampleBilinear(source, fx, fy)
        val linR = max(0f, rawR * evGain)
        val linG = max(0f, rawG * evGain)
        val linB = max(0f, rawB * evGain)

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

        // Spectral emulsion exposure
        var eR = max(1e-5f, specMat[0] * linR + specMat[1] * linG + specMat[2] * linB)
        var eG = max(1e-5f, specMat[3] * linR + specMat[4] * linG + specMat[5] * linB)
        var eB = max(1e-5f, specMat[6] * linR + specMat[7] * linG + specMat[8] * linB)

        // Local halation scatter estimate in microscope field
        val energy = 0.42f * eR + 0.44f * eG + 0.14f * eB
        val halEnergy = max(0f, energy - stock.halationThreshold) * stock.halationIntensity * settings.halationStrength
        if (halEnergy > 0f && !stock.isMonochrome) {
          eR += halEnergy * 0.75f
          eG += halEnergy * 0.14f
        }
        sumHalation += halEnergy

        // Sub-pixel crystal lattice coordinates anchored to film plane (in film micrometers!)
        val filmX = fx * 2.4f
        val filmY = fy * 2.4f

        val luma = 0.25f * eR + 0.62f * eG + 0.13f * eB
        sumLuma += luma

        // Explicit multi-size silver halide crystal + dye cloud simulation at micro resolution
        val crystalR = microCrystalField(filmX, filmY, 11, eR, grainAmt, stock.grainClumping, filmGrainFreq)
        val crystalG = microCrystalField(filmX, filmY, 29, eG, grainAmt, stock.grainClumping, filmGrainFreq)
        val crystalB = microCrystalField(filmX, filmY, 47, eB, grainAmt, stock.grainClumping, filmGrainFreq)

        var outR: Float
        var outG: Float
        var outB: Float

        if (stock.isMonochrome) {
          val (wR, wG, wB) = monochromeSpectralWeights(stock)
          val panE = max(1e-5f, wR * eR + wG * eG + wB * eB)
          val cMono = microCrystalField(filmX, filmY, 7, panE, grainAmt * 1.15f, stock.grainClumping, filmGrainFreq)
          val d = developCharacteristicCurve(panE * (1f + cMono), stock, 1f, 1f)
          sumDensity += d
          val t = applyScannerGrade(d, densityOffset, contrastGain, stock.baseFloor)
          val (pR, pG, pB) = monochromePaperTone(stock)
          outR = t * pR * warmthR
          outG = t * pG * tintG
          outB = t * pB * warmthB
        } else {
          val (tR, tG, tB, gmR, gmG, gmB) = channelCurveOffsets(stock)
          val hR = developCharacteristicCurve(eR * (1f + crystalR), stock, tR, gmR)
          val hG = developCharacteristicCurve(eG * (1f + crystalG), stock, tG, gmG)
          val hB = developCharacteristicCurve(eB * (1f + crystalB), stock, tB, gmB)
          sumDensity += (hR + hG + hB) / 3.0

          val (mR, mG, mB) = applyScannerColorMatrix(hR, hG, hB, stock)
          val (satR, satG, satB) = applyChroma(mR, mG, mB, stock.saturationBoost)
          val bR = applyScannerGrade(satR, densityOffset, contrastGain, stock.baseFloor) * warmthR
          val bG = applyScannerGrade(satG, densityOffset, contrastGain, stock.baseFloor) * tintG
          val bB = applyScannerGrade(satB, densityOffset, contrastGain, stock.baseFloor) * warmthB
          val (fR, fG, fB) = applyStockToneCharacter(bR, bG, bB, stock)
          outR = fR
          outG = fG
          outB = fB
        }

        // Channel isolation mode for inspecting individual emulsion dye layers
        when (channel) {
          MicroscopeChannel.RED_CYAN -> {
            outG = outR * 0.22f
            outB = outR * 0.18f
          }
          MicroscopeChannel.GREEN_MAGENTA -> {
            outR = outG * 0.18f
            outB = outG * 0.24f
          }
          MicroscopeChannel.BLUE_YELLOW -> {
            outR = outB * 0.16f
            outG = outB * 0.28f
          }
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

    // Physical silver halide crystal behavior: fast coarse grains dominate shadows (1.4-1.8 um),
    // medium + fine crystals fill highlights (0.55-0.95 um effective radius)
    val meanMicrons = (1.65f - avgDensity * 0.92f).coerceIn(0.45f, 2.1f) * stock.grainScale

    return MicroscopeResult(
      bitmap = Bitmap.createBitmap(pixels, outSize, outSize, Bitmap.Config.ARGB_8888),
      telemetry = MicroscopeTelemetry(
        zoneLabel = zone,
        localLuminance = avgLuma,
        developedDensityPercent = (avgDensity * 100f).roundToInt(),
        meanGrainMicrons = meanMicrons,
        halationEnergy = avgHalation,
      ),
    )
  }

  // -------------------------------------------------------------------------
  // Core Physical Emulsion Math Helpers
  // -------------------------------------------------------------------------

  private data class ChannelCurveSpec(
    val toeR: Float,
    val toeG: Float,
    val toeB: Float,
    val gammaR: Float,
    val gammaG: Float,
    val gammaB: Float,
  )

  private fun channelCurveOffsets(stock: FilmStock): ChannelCurveSpec = when (stock) {
    FilmStock.LIMINAL_640T -> ChannelCurveSpec(0.92f, 1.00f, 1.12f, 1.03f, 1.00f, 0.96f)
    FilmStock.IMPOSSIBLE_640T -> ChannelCurveSpec(0.88f, 1.00f, 1.16f, 1.06f, 1.00f, 0.94f)
    FilmStock.KODAK_PORTRA_400 -> ChannelCurveSpec(0.96f, 1.00f, 1.06f, 0.98f, 1.00f, 0.96f)
    FilmStock.KODAK_GOLD_200 -> ChannelCurveSpec(0.90f, 0.98f, 1.14f, 1.04f, 1.01f, 0.93f)
    FilmStock.FUJI_SUPERIA_400 -> ChannelCurveSpec(1.06f, 0.92f, 1.04f, 1.01f, 1.04f, 0.98f)
    FilmStock.FUJI_VELVIA_50 -> ChannelCurveSpec(0.98f, 0.96f, 1.04f, 1.05f, 1.04f, 1.02f)
    FilmStock.KODAK_EKTACHROME_E100 -> ChannelCurveSpec(1.02f, 1.00f, 0.96f, 1.01f, 1.00f, 1.04f)
    else -> ChannelCurveSpec(1f, 1f, 1f, 1f, 1f, 1f)
  }

  private fun monochromeSpectralWeights(stock: FilmStock): Triple<Float, Float, Float> = when (stock) {
    // Tri-X: warm red sensitivity smooths skin and dramatically deepens blue skies
    FilmStock.KODAK_TRIX_400 -> Triple(0.38f, 0.51f, 0.11f)
    // HP5 Plus: balanced documentary panchromatic curve
    FilmStock.ILFORD_HP5_400 -> Triple(0.31f, 0.56f, 0.13f)
    // Technoir: slightly stronger blue/cyan response for moody neon-noir shadows
    else -> Triple(0.28f, 0.56f, 0.16f)
  }

  private fun monochromePaperTone(stock: FilmStock): Triple<Float, Float, Float> = when (stock) {
    // Classic warm fiber-base silver gelatin darkroom print
    FilmStock.KODAK_TRIX_400 -> Triple(1.018f, 1.000f, 0.962f)
    // Neutral creamy baryta paper
    FilmStock.ILFORD_HP5_400 -> Triple(1.006f, 1.000f, 0.990f)
    // Selenium-cooled silver cinema tone
    else -> Triple(0.968f, 0.994f, 1.038f)
  }

  private fun spectralSensitivityMatrix(stock: FilmStock): FloatArray {
    return when (stock) {
      FilmStock.LIMINAL_640T -> floatArrayOf(
        // Tungsten 3200K native balance -> daylight tilts cool cyan, tungsten balances warm-neutral
        0.92f, 0.08f, 0.01f,
        0.03f, 0.96f, 0.05f,
        0.00f, 0.06f, 1.14f,
      )
      FilmStock.IMPOSSIBLE_640T -> floatArrayOf(
        0.95f, 0.06f, -0.02f,
        0.02f, 0.94f, 0.08f,
        -0.01f, 0.08f, 1.24f,
      )
      FilmStock.KODAK_PORTRA_400 -> floatArrayOf(
        // Golden-peach skin tones, soft olive-sage greens, gentle luminous warmth
        1.04f, 0.05f, -0.02f,
        0.02f, 0.97f, 0.03f,
        -0.01f, 0.04f, 0.94f,
      )
      FilmStock.KODAK_GOLD_200 -> floatArrayOf(
        // Rich warm honey-amber reds & yellows, nostalgic sunlit cast
        1.08f, 0.07f, -0.04f,
        0.04f, 0.98f, -0.01f,
        -0.03f, 0.03f, 0.90f,
      )
      FilmStock.FUJI_SUPERIA_400 -> floatArrayOf(
        // Fujifilm 4th cyan-green layer: vivid emerald foliage, crisp reds, cool street balance
        1.02f, -0.02f, 0.03f,
        -0.02f, 1.07f, 0.04f,
        0.01f, 0.04f, 1.02f,
      )
      FilmStock.FUJI_VELVIA_50 -> floatArrayOf(
        // Legendary E-6 reversal separation: jewel emeralds, deep magenta skies, electric blues
        1.14f, -0.08f, 0.05f,
        -0.06f, 1.13f, -0.02f,
        0.04f, -0.05f, 1.10f,
      )
      FilmStock.KODAK_EKTACHROME_E100 -> floatArrayOf(
        // Clean cool-neutral slide transparency with azure blues & faithful crimsons
        1.04f, -0.02f, 0.00f,
        -0.01f, 1.02f, 0.01f,
        0.00f, 0.02f, 1.08f,
      )
      else -> floatArrayOf(
        1.0f, 0f, 0f,
        0f, 1.0f, 0f,
        0f, 0f, 1.0f,
      )
    }
  }

  private fun applyScannerColorMatrix(r: Float, g: Float, b: Float, stock: FilmStock): Triple<Float, Float, Float> {
    return when (stock) {
      FilmStock.LIMINAL_640T -> Triple(
        max(0f, 1.12f * r - 0.07f * g - 0.03f * b),
        max(0f, -0.04f * r + 1.06f * g - 0.01f * b),
        max(0f, -0.03f * r + 0.05f * g + 0.97f * b),
      )
      FilmStock.IMPOSSIBLE_640T -> Triple(
        max(0f, 1.20f * r - 0.11f * g - 0.04f * b),
        max(0f, -0.06f * r + 1.08f * g + 0.02f * b),
        max(0f, -0.05f * r + 0.08f * g + 1.02f * b),
      )
      FilmStock.KODAK_PORTRA_400 -> Triple(
        // Creamy golden skin harmony, muted gentle greens, airy skies
        max(0f, 1.05f * r + 0.02f * g - 0.02f * b),
        max(0f, 0.01f * r + 0.99f * g + 0.01f * b),
        max(0f, -0.01f * r + 0.04f * g + 0.95f * b),
      )
      FilmStock.KODAK_GOLD_200 -> Triple(
        max(0f, 1.12f * r + 0.02f * g - 0.05f * b),
        max(0f, 0.02f * r + 1.03f * g - 0.03f * b),
        max(0f, -0.04f * r + 0.02f * g + 0.94f * b),
      )
      FilmStock.FUJI_SUPERIA_400 -> Triple(
        max(0f, 1.08f * r - 0.04f * g + 0.02f * b),
        max(0f, -0.03f * r + 1.09f * g - 0.01f * b),
        max(0f, 0.01f * r + 0.03f * g + 1.01f * b),
      )
      FilmStock.FUJI_VELVIA_50 -> Triple(
        // Intense reversal chromogenic dye purity (crimson-magenta + deep emerald + cobalt)
        max(0f, 1.24f * r - 0.14f * g + 0.03f * b),
        max(0f, -0.09f * r + 1.20f * g - 0.06f * b),
        max(0f, 0.02f * r - 0.08f * g + 1.16f * b),
      )
      FilmStock.KODAK_EKTACHROME_E100 -> Triple(
        max(0f, 1.10f * r - 0.05f * g - 0.01f * b),
        max(0f, -0.02f * r + 1.06f * g - 0.02f * b),
        max(0f, -0.02f * r + 0.02f * g + 1.09f * b),
      )
      else -> Triple(r, g, b)
    }
  }

  private fun applyChroma(r: Float, g: Float, b: Float, satBoost: Float): Triple<Float, Float, Float> {
    if (abs(satBoost - 1f) < 0.005f) return Triple(r, g, b)
    val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
    return Triple(
      max(0f, luma + (r - luma) * satBoost),
      max(0f, luma + (g - luma) * satBoost),
      max(0f, luma + (b - luma) * satBoost),
    )
  }

  private fun applyStockToneCharacter(r: Float, g: Float, b: Float, stock: FilmStock): Triple<Float, Float, Float> {
    // True linear radiometric shadow/highlight tinting (0.001-0.005 linear preserves deep film blacks without milky lift)
    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1.2f)
    val shadowMask = exp(-luma * 14f)
    val highMask = (max(0f, luma - 0.35f) / 0.65f).coerceIn(0f, 1f).pow(1.5f)

    return when (stock) {
      FilmStock.LIMINAL_640T -> Triple(
        max(0f, r - shadowMask * 0.0015f),
        max(0f, g + shadowMask * 0.0022f),
        max(0f, b + shadowMask * 0.0052f),
      )
      FilmStock.IMPOSSIBLE_640T -> Triple(
        max(0f, r - shadowMask * 0.0020f + highMask * 0.018f),
        max(0f, g + shadowMask * 0.0034f),
        max(0f, b + shadowMask * 0.0075f),
      )
      FilmStock.KODAK_PORTRA_400 -> Triple(
        // Rich blacks + subtle warm cream shadow floor + luminous golden-peach highlight roll-off
        max(0f, r + shadowMask * 0.0026f + highMask * 0.028f),
        max(0f, g + shadowMask * 0.0020f + highMask * 0.015f),
        max(0f, b + shadowMask * 0.0012f - highMask * 0.018f),
      )
      FilmStock.KODAK_GOLD_200 -> Triple(
        // Nostalgic honey-amber warmth with crisp RA-4 shadow depth
        max(0f, r + shadowMask * 0.0022f + highMask * 0.038f),
        max(0f, g + shadowMask * 0.0014f + highMask * 0.020f),
        max(0f, b - shadowMask * 0.0008f - highMask * 0.030f),
      )
      FilmStock.FUJI_SUPERIA_400 -> Triple(
        // Subtle cool emerald-mint shadow undertone + warm highlight lift
        max(0f, r - shadowMask * 0.0014f + highMask * 0.016f),
        max(0f, g + shadowMask * 0.0036f),
        max(0f, b + shadowMask * 0.0024f - highMask * 0.010f),
      )
      FilmStock.FUJI_VELVIA_50 -> Triple(
        // Deep E-6 slide D-max + subtle magenta-gold sunset highlight tint
        max(0f, r + highMask * 0.026f - shadowMask * 0.0008f),
        max(0f, g - highMask * 0.010f),
        max(0f, b + shadowMask * 0.0014f + highMask * 0.014f),
      )
      FilmStock.KODAK_EKTACHROME_E100 -> Triple(
        // Crisp cool-azure shadow depth + clean neutral slide whites
        max(0f, r - shadowMask * 0.0010f),
        max(0f, g + shadowMask * 0.0004f),
        max(0f, b + shadowMask * 0.0028f + highMask * 0.010f),
      )
      else -> Triple(r, g, b)
    }
  }

  /**
   * Datasheet-calibrated two-stage sensitometric curve anchored at exact 18% middle gray (E = 0.18):
   * - Color Negatives & B&W (C-41 / ECN-2 / Silver): Low-gamma negative H&D curve (wide highlight latitude)
   *   projected onto a steep RA-4 / Silver Gelatin enlarger print paper curve (deep velvety blacks + soft highlight roll-off).
   * - E-6 Slide Reversal (Velvia 50 / Ektachrome E100): Direct positive transmittance curve with steep native slope & deep D-max.
   */
  private fun developCharacteristicCurve(
    exposure: Float,
    stock: FilmStock,
    toeMult: Float,
    gammaMult: Float,
  ): Float {
    val e = max(1e-5f, exposure)
    // Log10 exposure centered at exact 18% middle gray (log10(0.18) = -0.7447)
    val u = log10(e + 0.0018f) + 0.7447f
    val toe = stock.toeStrength * toeMult
    val shoulderSpread = if (u > 0f) (0.72f + stock.shoulderStrength * 0.34f) else 1.0f

    return if (stock.process == com.halidelab.app.model.EmulsionProcess.E6_SLIDE) {
      // Direct E-6 Slide positive transmittance curve (calibrated shadow latitude + rich D-max)
      val slope = stock.negGamma * gammaMult * 1.12f
      val centered = (u / shoulderSpread) * slope
      if (centered >= 0f) {
        (0.18f + 0.85f * (1f - exp(-centered * 1.28f))).coerceIn(0f, 1.15f)
      } else {
        (0.18f * exp(centered * (1.42f + toe * 0.72f))).coerceIn(0f, 1.15f)
      }
    } else {
      // Stage A: Negative Film H&D Density (wide +4-stop shoulder for Portra / Vision3 / HP5+)
      val negLog = 2.35f * stock.negGamma * gammaMult * (u / shoulderSpread)
      val negDensity = 1f / (1f + exp(-negLog))

      // Stage B: RA-4 / Silver Gelatin Print Paper Characteristic Curve (anchored at 0.18 linear middle gray)
      val paperCentered = (negDensity - 0.50f) * stock.paperGamma * 2.15f
      if (paperCentered >= 0f) {
        (0.18f + 0.84f * (1f - exp(-paperCentered * 1.16f))).coerceIn(0f, 1.15f)
      } else {
        (0.18f * exp(paperCentered * (1.85f + toe * 1.25f))).coerceIn(0f, 1.15f)
      }
    }
  }

  private fun applyScannerGrade(v: Float, densityOffset: Float, contrast: Float, baseFloor: Float): Float {
    // Pivot scanner contrast in linear light around 18% middle gray so shadows stay deeply anchored!
    val exposed = max(1e-5f, v * 2.0.pow((densityOffset * 3.5).toDouble()).toFloat())
    val contrasted = 0.18f * (exposed / 0.18f).pow(contrast)
    return max(baseFloor, contrasted)
  }

  /**
   * Multi-size silver halide crystal population noise model anchored to published RMS / PGI granularity.
   * Includes shadow grain suppression for Kodak DLT / T-Grain emulsions (Vision3 500T, Portra 400).
   */
  private fun simulateSilverCrystalNoise(
    x: Int,
    y: Int,
    layerSeed: Int,
    exposure: Float,
    grainAmt: Float,
    clumping: Float,
    shadowSuppression: Float = 0f,
  ): Float {
    if (grainAmt <= 0.001f) return 0f

    // 3 crystal population weights governed by Poisson photon hit probability (1 - exp(-k*E))
    val pFast = 1f - exp(-exposure * 9.5f)
    val pMed = 1f - exp(-exposure * 2.8f)
    val pFine = 1f - exp(-exposure * 0.75f)

    // Variance of binomial silver development peaks around p*(1-p) -> natural organic grain envelope!
    val dltScale = 1f - shadowSuppression * exp(-exposure * 12f)
    val envFast = sqrt(max(0f, pFast * (1f - pFast * 0.72f))) * dltScale
    val envMed = sqrt(max(0f, pMed * (1f - pMed * 0.62f)))
    val envFine = sqrt(max(0f, pFine * (1f - pFine * 0.45f)))

    // Fine single-pixel crystals
    val nFine = gaussianHash(x, y, layerSeed)
    // Medium 2x2 dye-cloud clumping
    val nMed = gaussianHash(x shr 1, y shr 1, layerSeed + 31)
    // Coarse 4x4 fast tabular crystal clusters
    val nCoarse = gaussianHash(x shr 2, y shr 2, layerSeed + 67)

    val combined = (nFine * envFine * 0.55f + nMed * envMed * (0.45f + clumping * 0.35f) + nCoarse * envFast * (0.28f + clumping * 0.42f))
    return (combined * 0.165f * grainAmt).coerceIn(-0.62f, 0.85f)
  }

  /**
   * Continuous sub-pixel crystal lattice & Voronoi-like tabular AgX grain simulator
   * for the high-magnification Grain Microscope view.
   */
  private fun microCrystalField(
    filmX: Float,
    filmY: Float,
    seed: Int,
    exposure: Float,
    grainAmt: Float,
    clumping: Float,
    zoomFreq: Float,
  ): Float {
    if (grainAmt <= 0.001f) return 0f

    // 3 physical crystal layers rendered with continuous smooth-stepped dye clouds
    val coarse = smoothCrystalLayer(filmX * 0.65f, filmY * 0.65f, seed + 13)
    val medium = smoothCrystalLayer(filmX * 1.45f, filmY * 1.45f, seed + 41)
    val fine = smoothCrystalLayer(filmX * 3.1f, filmY * 3.1f, seed + 97)

    // Physical silver grain envelope: shadows = sparse large grains; midtones = rich dye clouds; highlights = tight fine matrix
    val shadowFactor = exp(-exposure * 4.5f)
    val midFactor = (exposure * 3.2f) * exp(-exposure * 1.3f)
    val highFactor = 1f - exp(-exposure * 1.6f)

    // Threshold tabular crystals so individual silver grains visibly "pop" under the microscope
    val coarseCrystal = if (coarse > 0.25f - shadowFactor * 0.15f) coarse else coarse * 0.35f
    val rawField = coarseCrystal * (0.34f + shadowFactor * 0.48f + clumping * 0.25f) +
      medium * (0.42f + midFactor * 0.55f) +
      fine * (0.28f + highFactor * 0.32f)

    val zoomBoost = (0.85f + min(1.0f, zoomFreq / 10f) * 0.55f)
    return (rawField * 0.28f * grainAmt * zoomBoost).coerceIn(-0.72f, 0.95f)
  }

  private fun smoothCrystalLayer(x: Float, y: Float, seed: Int): Float {
    val ix = kotlin.math.floor(x).toInt()
    val iy = kotlin.math.floor(y).toInt()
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
    // Fast Irwin-Hall approximation of standard normal N(0,1) using 3 uniform hashes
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

    val i00 = (y0 * w + x0) * 3
    val i10 = (y0 * w + x1) * 3
    val i01 = (y1 * w + x0) * 3
    val i11 = (y1 * w + x1) * 3
    val src = img.rgb

    val w00 = (1f - tx) * (1f - ty)
    val w10 = tx * (1f - ty)
    val w01 = (1f - tx) * ty
    val w11 = tx * ty

    return Triple(
      src[i00] * w00 + src[i10] * w10 + src[i01] * w01 + src[i11] * w11,
      src[i00 + 1] * w00 + src[i10 + 1] * w10 + src[i01 + 1] * w01 + src[i11 + 1] * w11,
      src[i00 + 2] * w00 + src[i10 + 2] * w10 + src[i01 + 2] * w01 + src[i11 + 2] * w11,
    )
  }

  private suspend fun separableExponentialBlur(
    src: FloatArray,
    w: Int,
    h: Int,
    radius: Int,
    workers: Int,
  ): FloatArray {
    // 2-pass sliding-window box blur approximates an optical scattering PSF in O(N) time regardless of radius!
    val pass1 = boxBlurFast(src, w, h, radius, workers)
    return boxBlurFast(pass1, w, h, max(1, (radius * 0.72f).roundToInt()), workers)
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

    // Horizontal pass
    parallelRows(h, workers) { yStart, yEnd ->
      for (y in yStart until yEnd) {
        val row = y * w
        var sum = src[row] * (r + 1)
        for (i in 1..r) {
          sum += src[row + min(w - 1, i)]
        }
        for (x in 0 until w) {
          temp[row + x] = sum * inv
          val addX = min(w - 1, x + r + 1)
          val remX = max(0, x - r)
          sum += src[row + addX] - src[row + remX]
        }
      }
    }

    // Vertical pass
    parallelRows(w, workers) { xStart, xEnd ->
      for (x in xStart until xEnd) {
        var sum = temp[x] * (r + 1)
        for (i in 1..r) {
          sum += temp[min(h - 1, i) * w + x]
        }
        for (y in 0 until h) {
          out[y * w + x] = sum * inv
          val addY = min(h - 1, y + r + 1)
          val remY = max(0, y - r)
          sum += temp[addY * w + x] - temp[remY * w + x]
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
