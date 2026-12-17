package com.halidelab.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin Multiplatform (JVM + Kotlin/Wasm) Physics Engine v3.
 * Bit-for-bit aligned with Android SilverHalidePhysicsEngine.kt and macOS SilverHalideEngine.swift / MetalHalideEngine.swift.
 */
object SilverHalideCoreEngine {

  data class PushPullPhysics(
    val totalGain: Float,
    val effNegGamma: Float,
    val effToe: Float,
    val effGrainAmt: Float,
    val effClump: Float,
  )

  data class DevelopedFrame(
    val width: Int,
    val height: Int,
    val rgba: ByteArray,
    val linearRgb: FloatArray,
    val telemetry: DevelopTelemetryDto,
  )

  data class MicroscopeFrame(
    val width: Int,
    val height: Int,
    val rgba: ByteArray,
    val telemetry: MicroscopeTelemetryDto,
  )

  fun computePushPullPhysics(stock: FilmStock, recipe: DevelopRecipeDto): PushPullPhysics {
    val push = recipe.pushPullStops.coerceIn(-1.0f, 3.0f)
    val totalGain = 2.0.pow((recipe.exposureEv + push * 0.55f).toDouble()).toFloat()
    val effNegGamma = stock.negGamma * (1.0f + push * 0.14f)
    val effToe = stock.toeStrength * (1.0f + push * 0.12f)
    val pushGrainMult = 1.0f + max(0f, push) * 0.22f + min(0f, push) * 0.14f
    val effGrainAmt = stock.grainScale * recipe.grainIntensity * pushGrainMult
    val effClump = (stock.grainClumping + push * 0.08f).coerceIn(0.05f, 0.98f)
    return PushPullPhysics(totalGain, effNegGamma, effToe, effGrainAmt, effClump)
  }

  fun cropLinearBuffer(src: LinearBuffer, crop: AspectCrop): LinearBuffer {
    if (crop == AspectCrop.ORIGINAL || crop.ratioW <= 0f || crop.ratioH <= 0f) return src
    val w = src.width
    val h = src.height
    val isPortrait = h > w
    val targetAspect = if (isPortrait) crop.ratioH / crop.ratioW else crop.ratioW / crop.ratioH
    val srcAspect = w.toFloat() / h.toFloat()
    if (abs(srcAspect - targetAspect) < 0.01f) return src

    val outW: Int
    val outH: Int
    if (srcAspect > targetAspect) {
      outH = h
      outW = max(2, (h * targetAspect).roundToInt()).coerceAtMost(w)
    } else {
      outW = w
      outH = max(2, (w / targetAspect).roundToInt()).coerceAtMost(h)
    }
    val x0 = (w - outW) / 2
    val y0 = (h - outH) / 2
    val outRgb = FloatArray(outW * outH * 3)
    for (y in 0 until outH) {
      val srcOff = ((y + y0) * w + x0) * 3
      val dstOff = y * outW * 3
      src.rgb.copyInto(outRgb, dstOff, srcOff, srcOff + outW * 3)
    }
    return LinearBuffer(outW, outH, outRgb, src.isRaw, src.cameraModel)
  }

  fun develop(source: LinearBuffer, recipe: DevelopRecipeDto): DevelopedFrame {
    val crop = AspectCrop.fromKey(recipe.aspectCrop)
    val work = cropLinearBuffer(source, crop)
    val w = work.width
    val h = work.height
    val stock = FilmStockCatalog.byId(recipe.stockId)
    val pp = computePushPullPhysics(stock, recipe)
    val filter = OpticalFilter.fromKey(recipe.opticalFilter)
    val filmFormat = FilmFormat.fromKey(recipe.filmFormat)
    val crystalType = CrystalTypeOverride.fromKey(recipe.crystalOverride).resolve(stock)
    val sm = stock.spectralMatrix

    // Stage 1: Optical Lens Filter, Exposure Gain & 3x3 Spectral Sensitivity Matrix
    val exposed = FloatArray(w * h * 3)
    val totalPixels = w * h
    var idx = 0
    for (p in 0 until totalPixels) {
      val r = max(0f, work.rgb[idx] * pp.totalGain * filter.r)
      val g = max(0f, work.rgb[idx + 1] * pp.totalGain * filter.g)
      val b = max(0f, work.rgb[idx + 2] * pp.totalGain * filter.b)
      exposed[idx] = max(0f, sm[0] * r + sm[1] * g + sm[2] * b)
      exposed[idx + 1] = max(0f, sm[3] * r + sm[4] * g + sm[5] * b)
      exposed[idx + 2] = max(0f, sm[6] * r + sm[7] * g + sm[8] * b)
      idx += 3
    }

    // Stage 2A: 3-Pass Radial-Approximating Exponential Halation Backscatter
    val halAmt = stock.halationIntensity * recipe.halationStrength
    var halationMask: FloatArray? = null
    var hw = 0
    var hh = 0
    if (halAmt > 0.01f && w >= 8 && h >= 8) {
      hw = max(8, w / 2)
      hh = max(8, h / 2)
      val exc = FloatArray(hw * hh)
      for (hy in 0 until hh) {
        val sy = min(h - 1, hy * 2)
        val row = sy * w * 3
        for (hx in 0 until hw) {
          val sx = min(w - 1, hx * 2)
          val sIdx = row + sx * 3
          val en = 0.58f * exposed[sIdx] + 0.34f * exposed[sIdx + 1] + 0.08f * exposed[sIdx + 2]
          val ov = max(0f, en - stock.halationThreshold)
          exc[hy * hw + hx] = if (ov > 0f) ov / (1f + ov * 0.28f) else 0f
        }
      }
      if (recipe.showClippingOverlay) halationMask = exc
      val diag = sqrt((hw * hw + hh * hh).toFloat())
      val rCore = min(40, max(2, (diag * stock.halationSpreadFraction * 0.38f).roundToInt()))
      val rWide = min(110, max(5, (diag * stock.halationSpreadFraction * 1.45f).roundToInt()))
      val coreHalo = boxBlur3Pass(exc, hw, hh, rCore)
      val wideHalo = boxBlur3Pass(exc, hw, hh, rWide)

      for (y in 0 until h) {
        val fy = min((hh - 1).toFloat(), y * 0.5f)
        val y0 = fy.toInt()
        val y1 = min(hh - 1, y0 + 1)
        val ty = fy - y0
        for (x in 0 until w) {
          val fx = min((hw - 1).toFloat(), x * 0.5f)
          val x0 = fx.toInt()
          val x1 = min(hw - 1, x0 + 1)
          val tx = fx - x0
          val cVal = (coreHalo[y0 * hw + x0] * (1f - tx) + coreHalo[y0 * hw + x1] * tx) * (1f - ty) +
            (coreHalo[y1 * hw + x0] * (1f - tx) + coreHalo[y1 * hw + x1] * tx) * ty
          val wVal = (wideHalo[y0 * hw + x0] * (1f - tx) + wideHalo[y0 * hw + x1] * tx) * (1f - ty) +
            (wideHalo[y1 * hw + x0] * (1f - tx) + wideHalo[y1 * hw + x1] * tx) * ty
          val sc = (cVal * 0.72f + wVal * 0.58f) * halAmt
          val dIdx = (y * w + x) * 3
          if (stock.isMonochrome) {
            exposed[dIdx] += sc * 0.35f
            exposed[dIdx + 1] += sc * 0.35f
            exposed[dIdx + 2] += sc * 0.35f
          } else {
            exposed[dIdx] += sc * 1.45f
            exposed[dIdx + 1] += sc * 0.26f
            exposed[dIdx + 2] += sc * 0.04f
          }
        }
      }
    }

    // Stage 2B: Per-Layer Gelatin Optical MTF Diffusion
    if (stock.mtfBlurSigma > 0.05f && min(w, h) >= 8) {
      applyGelatinMtfDiffusion(exposed, w, h, stock.mtfBlurSigma)
    }

    // Eberhard local luminance map
    val lumaMap = FloatArray(totalPixels)
    for (p in 0 until totalPixels) {
      val s = p * 3
      lumaMap[p] = 0.25f * exposed[s] + 0.62f * exposed[s + 1] + 0.13f * exposed[s + 2]
    }
    val localAvg = boxBlur(lumaMap, w, h, max(1, min(w, h) / 360))

    // Stage 3 & 4: Voronoi AgX Crystals + Two-Stage H&D + Subtractive CMY DIR + Scanner Grade
    val coordScale = (2400f * filmFormat.refScale) / max(1f, max(w, h).toFloat())
    val densityGain = 2.0.pow((recipe.scanDensity * 0.84f).toDouble()).toFloat()
    val contrastPow = recipe.scanContrast
    val warmthR = 1.0f + recipe.scanWarmth * 0.16f
    val warmthB = 1.0f - recipe.scanWarmth * 0.16f
    val tintG = 1.0f - recipe.scanTint * 0.12f

    val scannedRgb = FloatArray(w * h * 3)
    val rgba = ByteArray(w * h * 4)
    val rHist = IntArray(64)
    val gHist = IntArray(64)
    val bHist = IntArray(64)
    val outPixel = FloatArray(3)

    for (y in 0 until h) {
      val row = y * w
      val gy = y * coordScale
      for (x in 0 until w) {
        val p = row + x
        val sIdx = p * 3
        val diff = (lumaMap[p] - localAvg[p]).coerceIn(-0.45f, 0.45f)
        val adjBoost = 1.0f + diff * stock.adjacencyStrength

        developExposedPixel(
          gx = x * coordScale,
          gy = gy,
          eR = exposed[sIdx],
          eG = exposed[sIdx + 1],
          eB = exposed[sIdx + 2],
          adjBoost = adjBoost,
          stock = stock,
          crystalType = crystalType,
          pp = pp,
          densityGain = densityGain,
          contrastPow = contrastPow,
          warmthR = warmthR,
          tintG = tintG,
          warmthB = warmthB,
          out = outPixel,
        )

        val dR = outPixel[0]
        val dG = outPixel[1]
        val dB = outPixel[2]
        scannedRgb[sIdx] = dR
        scannedRgb[sIdx + 1] = dG
        scannedRgb[sIdx + 2] = dB

        var rByte = linToSrgbByte(dR)
        var gByte = linToSrgbByte(dG)
        var bByte = linToSrgbByte(dB)

        rHist[rByte ushr 2]++
        gHist[gByte ushr 2]++
        bHist[bByte ushr 2]++

        if (recipe.showClippingOverlay) {
          if (dR >= 0.995f || dG >= 0.995f || dB >= 0.995f) {
            if (((x + y) and 3) < 2) {
              rByte = 255; gByte = 58; bByte = 58
            }
          } else if (halationMask != null) {
            val hx = min(hw - 1, x ushr 1)
            val hy = min(hh - 1, y ushr 1)
            if (halationMask[hy * hw + hx] > 0.08f && ((x - y) and 3) == 0) {
              rByte = 255; gByte = 158; bByte = 42
            }
          }
        }

        val oIdx = p * 4
        rgba[oIdx] = rByte.toByte()
        rgba[oIdx + 1] = gByte.toByte()
        rgba[oIdx + 2] = bByte.toByte()
        rgba[oIdx + 3] = 255.toByte()
      }
    }

    val telemetry = DevelopTelemetryDto(
      outWidth = w,
      outHeight = h,
      rHist = rHist.toList(),
      gHist = gHist.toList(),
      bHist = bHist.toList(),
    )
    return DevelopedFrame(w, h, rgba, scannedRgb, telemetry)
  }

  fun renderMicroscope(
    source: LinearBuffer,
    recipe: DevelopRecipeDto,
    normX: Float,
    normY: Float,
    outSize: Int,
    zoomFactor: Float,
    channel: MicroscopeChannel,
  ): MicroscopeFrame {
    val stock = FilmStockCatalog.byId(recipe.stockId)
    val pp = computePushPullPhysics(stock, recipe)
    val filter = OpticalFilter.fromKey(recipe.opticalFilter)
    val filmFormat = FilmFormat.fromKey(recipe.filmFormat)
    val crystalType = CrystalTypeOverride.fromKey(recipe.crystalOverride).resolve(stock)
    val sm = stock.spectralMatrix
    val densityGain = 2.0.pow((recipe.scanDensity * 0.84f).toDouble()).toFloat()
    val contrastPow = recipe.scanContrast
    val warmthR = 1.0f + recipe.scanWarmth * 0.16f
    val warmthB = 1.0f - recipe.scanWarmth * 0.16f
    val tintG = 1.0f - recipe.scanTint * 0.12f

    val w = source.width
    val h = source.height
    val cx = normX.coerceIn(0f, 1f) * (w - 1)
    val cy = normY.coerceIn(0f, 1f) * (h - 1)
    val patchSpan = max(8f, min(w, h) / max(2f, zoomFactor))
    val halfSpan = patchSpan * 0.5f

    val rgba = ByteArray(outSize * outSize * 4)
    var sumLuma = 0.0
    var sumDensity = 0.0
    var sumHalation = 0.0
    val dyeCloud = stock.bleachedDyeCloud

    for (y in 0 until outSize) {
      val sy = (cy - halfSpan + (y.toFloat() / max(1, outSize - 1)) * patchSpan).coerceIn(0f, (h - 1).toFloat())
      val y0 = sy.toInt()
      val y1 = min(h - 1, y0 + 1)
      val ty = sy - y0
      val filmY = y * 0.18f
      for (x in 0 until outSize) {
        val sx = (cx - halfSpan + (x.toFloat() / max(1, outSize - 1)) * patchSpan).coerceIn(0f, (w - 1).toFloat())
        val x0 = sx.toInt()
        val x1 = min(w - 1, x0 + 1)
        val tx = sx - x0
        val filmX = x * 0.18f

        fun sampleCh(ch: Int): Float {
          val v00 = source.rgb[(y0 * w + x0) * 3 + ch]
          val v10 = source.rgb[(y0 * w + x1) * 3 + ch]
          val v01 = source.rgb[(y1 * w + x0) * 3 + ch]
          val v11 = source.rgb[(y1 * w + x1) * 3 + ch]
          return (v00 * (1f - tx) + v10 * tx) * (1f - ty) + (v01 * (1f - tx) + v11 * tx) * ty
        }

        val rawR = max(0f, sampleCh(0) * pp.totalGain * filter.r)
        val rawG = max(0f, sampleCh(1) * pp.totalGain * filter.g)
        val rawB = max(0f, sampleCh(2) * pp.totalGain * filter.b)

        val eR = max(1e-5f, sm[0] * rawR + sm[1] * rawG + sm[2] * rawB)
        val eG = max(1e-5f, sm[3] * rawR + sm[4] * rawG + sm[5] * rawB)
        val eB = max(1e-5f, sm[6] * rawR + sm[7] * rawG + sm[8] * rawB)
        val luma = 0.25f * eR + 0.62f * eG + 0.13f * eB
        sumLuma += luma
        sumHalation += max(0f, (0.58f * eR + 0.34f * eG + 0.08f * eB) - stock.halationThreshold)

        var oR: Float
        var oG: Float
        var oB: Float

        if (channel == MicroscopeChannel.RAW_LINEAR) {
          oR = rawR / (1f + rawR * 0.22f)
          oG = rawG / (1f + rawG * 0.22f)
          oB = rawB / (1f + rawB * 0.22f)
          sumDensity += (oR + oG + oB) / 3.0
        } else if (stock.isMonochrome) {
          val panE = max(1e-5f, stock.monochromeWeights[0] * eR + stock.monochromeWeights[1] * eG + stock.monochromeWeights[2] * eB)
          val cM = microCrystalField(filmX, filmY, 11, panE, pp.effGrainAmt, pp.effClump, crystalType, dyeCloud)
          val dev = developCurve(panE * (1f + cM * 1.15f), stock, pp.effNegGamma, pp.effToe, 1f, 1f)
          sumDensity += dev
          val t = applyScannerGrade(dev, densityGain, contrastPow, stock.baseFloor)
          oR = t * stock.monochromePaperTone[0] * warmthR
          oG = t * stock.monochromePaperTone[1] * tintG
          oB = t * stock.monochromePaperTone[2] * warmthB
        } else {
          val sh = microCrystalField(filmX, filmY, 7, luma, pp.effGrainAmt, pp.effClump, crystalType, dyeCloud) * 0.42f
          val cR = sh + microCrystalField(filmX, filmY, 11, eR, pp.effGrainAmt, pp.effClump, crystalType, dyeCloud) * 0.72f
          val cG = sh + microCrystalField(filmX, filmY, 29, eG, pp.effGrainAmt, pp.effClump, crystalType, dyeCloud) * 0.64f
          val cB = sh + microCrystalField(filmX, filmY, 47, eB, pp.effGrainAmt, pp.effClump, crystalType, dyeCloud) * 0.80f
          val hR = developCurve(eR * (1f + cR), stock, pp.effNegGamma, pp.effToe, stock.channelToe[0], stock.channelGamma[0])
          val hG = developCurve(eG * (1f + cG), stock, pp.effNegGamma, pp.effToe, stock.channelToe[1], stock.channelGamma[1])
          val hB = developCurve(eB * (1f + cB), stock, pp.effNegGamma, pp.effToe, stock.channelToe[2], stock.channelGamma[2])
          sumDensity += (hR + hG + hB) / 3.0

          val dC = -log10(max(0.002f, hR))
          val dM = -log10(max(0.002f, hG))
          val dY = -log10(max(0.002f, hB))
          val dAvg = (dC + dM + dY) * 0.33333334f
          val dirBoost = 1.0f + stock.dirCouplerStrength * max(0f, stock.saturationBoost - 0.65f)
          val kR = 10.0.pow((-max(0f, dAvg + (dC - dAvg) * dirBoost)).toDouble()).toFloat()
          val kG = 10.0.pow((-max(0f, dAvg + (dM - dAvg) * dirBoost)).toDouble()).toFloat()
          val kB = 10.0.pow((-max(0f, dAvg + (dY - dAvg) * dirBoost)).toDouble()).toFloat()

          val sc = stock.scannerMatrix
          var mR = max(0f, sc[0] * kR + sc[1] * kG + sc[2] * kB)
          var mG = max(0f, sc[3] * kR + sc[4] * kG + sc[5] * kB)
          var mB = max(0f, sc[6] * kR + sc[7] * kG + sc[8] * kB)
          val residSat = 1.0f + (stock.saturationBoost - 1.0f) * 0.45f
          if (abs(residSat - 1f) >= 0.001f) {
            val lm = 0.2126f * mR + 0.7152f * mG + 0.0722f * mB
            mR = max(0f, lm + (mR - lm) * residSat)
            mG = max(0f, lm + (mG - lm) * residSat)
            mB = max(0f, lm + (mB - lm) * residSat)
          }
          val bR = applyScannerGrade(mR, densityGain, contrastPow, stock.baseFloor) * warmthR
          val bG = applyScannerGrade(mG, densityGain, contrastPow, stock.baseFloor) * tintG
          val bB = applyScannerGrade(mB, densityGain, contrastPow, stock.baseFloor) * warmthB

          val outLuma = (0.2126f * bR + 0.7152f * bG + 0.0722f * bB).coerceIn(0f, 1.2f)
          val smask = exp(-outLuma * 14.0f)
          val hmask = (((outLuma - 0.35f) / 0.65f).coerceIn(0f, 1f)).pow(1.5f)
          oR = max(0f, bR + smask * stock.shadowTintRgb[0] + hmask * stock.highlightTintRgb[0])
          oG = max(0f, bG + smask * stock.shadowTintRgb[1] + hmask * stock.highlightTintRgb[1])
          oB = max(0f, bB + smask * stock.shadowTintRgb[2] + hmask * stock.highlightTintRgb[2])
        }

        when (channel) {
          MicroscopeChannel.RED_CYAN -> { oG = oR * 0.22f; oB = oR * 0.18f }
          MicroscopeChannel.GREEN_MAGENTA -> { oR = oG * 0.18f; oB = oG * 0.24f }
          MicroscopeChannel.BLUE_YELLOW -> { oR = oB * 0.16f; oG = oB * 0.28f }
          else -> Unit
        }

        val pIdx = (y * outSize + x) * 4
        rgba[pIdx] = linToSrgbByte(oR).toByte()
        rgba[pIdx + 1] = linToSrgbByte(oG).toByte()
        rgba[pIdx + 2] = linToSrgbByte(oB).toByte()
        rgba[pIdx + 3] = 255.toByte()
      }
    }

    val total = (outSize * outSize).toDouble()
    val avgL = (sumLuma / total).toFloat()
    val avgD = (sumDensity / total).toFloat().coerceIn(0f, 1f)
    val zone = when {
      avgL < 0.025f -> "SHADOW · Zone II"
      avgL < 0.075f -> "SHADOW · Zone III"
      avgL < 0.145f -> "LOW MID · Zone IV"
      avgL < 0.26f -> "MIDTONE · Zone V"
      avgL < 0.45f -> "HIGH MID · Zone VI"
      avgL < 0.78f -> "HIGHLIGHT · Zone VII"
      avgL < 1.35f -> "BRIGHT · Zone VIII"
      else -> "SPECULAR · Zone IX+"
    }
    val microns = ((1.65f - avgD * 0.92f) * pp.effGrainAmt / max(0.5f, filmFormat.refScale)).coerceIn(0.42f, 2.1f)
    val cLabel = "${crystalType.shortLabel} · ${if (dyeCloud) "DYE CLOUD" else "METALLIC Ag"}"
    return MicroscopeFrame(
      width = outSize,
      height = outSize,
      rgba = rgba,
      telemetry = MicroscopeTelemetryDto(
        zoneLabel = zone,
        densityPercent = (avgD * 100f).roundToInt(),
        meanGrainMicrons = microns,
        halationEnergy = (sumHalation / total).toFloat(),
        crystalLabel = cLabel,
      ),
    )
  }

  // MARK: - Core Pixel Math (Exact Parity with Android/Swift/Metal)

  fun developExposedPixel(
    gx: Float,
    gy: Float,
    eR: Float,
    eG: Float,
    eB: Float,
    adjBoost: Float,
    stock: FilmStock,
    crystalType: CrystalType,
    pp: PushPullPhysics,
    densityGain: Float,
    contrastPow: Float,
    warmthR: Float,
    tintG: Float,
    warmthB: Float,
    out: FloatArray,
  ) {
    val dyeCloud = stock.bleachedDyeCloud
    if (stock.isMonochrome) {
      val panE = max(1e-5f, (stock.monochromeWeights[0] * eR + stock.monochromeWeights[1] * eG + stock.monochromeWeights[2] * eB) * adjBoost)
      val gr = simCrystalNoisePhysical(gx, gy, 0, panE, pp.effGrainAmt, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val dev = developCurve(panE * (1.0f + gr), stock, pp.effNegGamma, pp.effToe, 1.0f, 1.0f)
      val toned = applyScannerGrade(dev, densityGain, contrastPow, stock.baseFloor)
      out[0] = (toned * stock.monochromePaperTone[0] * warmthR).coerceIn(0f, 1.25f)
      out[1] = (toned * stock.monochromePaperTone[1] * tintG).coerceIn(0f, 1.25f)
      out[2] = (toned * stock.monochromePaperTone[2] * warmthB).coerceIn(0f, 1.25f)
    } else {
      val adjR = max(1e-5f, eR * adjBoost)
      val adjG = max(1e-5f, eG * adjBoost)
      val adjB = max(1e-5f, eB * adjBoost)
      val sh = simCrystalNoisePhysical(gx, gy, 17, (adjR + adjG + adjB) * 0.333f, pp.effGrainAmt * 0.55f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val gR = sh + simCrystalNoisePhysical(gx, gy, 1, adjR, pp.effGrainAmt * 0.62f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val gG = sh + simCrystalNoisePhysical(gx, gy, 2, adjG, pp.effGrainAmt * 0.52f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)
      val gB = sh + simCrystalNoisePhysical(gx, gy, 3, adjB, pp.effGrainAmt * 0.72f, pp.effClump, stock.shadowGrainSuppression, crystalType, dyeCloud)

      val hR = developCurve(adjR * (1.0f + gR), stock, pp.effNegGamma, pp.effToe, stock.channelToe[0], stock.channelGamma[0])
      val hG = developCurve(adjG * (1.0f + gG), stock, pp.effNegGamma, pp.effToe, stock.channelToe[1], stock.channelGamma[1])
      val hB = developCurve(adjB * (1.0f + gB), stock, pp.effNegGamma, pp.effToe, stock.channelToe[2], stock.channelGamma[2])

      val dC = -log10(max(0.004f, hR))
      val dM = -log10(max(0.004f, hG))
      val dY = -log10(max(0.004f, hB))
      val dAvg = (dC + dM + dY) * 0.33333334f
      val dirBoost = 1.0f + stock.dirCouplerStrength * max(0.0f, stock.saturationBoost - 0.65f)
      val cR = 10.0.pow((-max(0.0f, dAvg + ((dC - dAvg) * dirBoost).coerceIn(-1.15f, 1.15f))).toDouble()).toFloat()
      val cG = 10.0.pow((-max(0.0f, dAvg + ((dM - dAvg) * dirBoost).coerceIn(-1.15f, 1.15f))).toDouble()).toFloat()
      val cB = 10.0.pow((-max(0.0f, dAvg + ((dY - dAvg) * dirBoost).coerceIn(-1.15f, 1.15f))).toDouble()).toFloat()

      val sc = stock.scannerMatrix
      var mR = max(0f, sc[0] * cR + sc[1] * cG + sc[2] * cB)
      var mG = max(0f, sc[3] * cR + sc[4] * cG + sc[5] * cB)
      var mB = max(0f, sc[6] * cR + sc[7] * cG + sc[8] * cB)

      val residSat = 1.0f + (stock.saturationBoost - 1.0f) * 0.45f
      if (abs(residSat - 1.0f) >= 0.001f) {
        val lm = 0.2126f * mR + 0.7152f * mG + 0.0722f * mB
        mR = max(0f, lm + (mR - lm) * residSat)
        mG = max(0f, lm + (mG - lm) * residSat)
        mB = max(0f, lm + (mB - lm) * residSat)
      }

      val bR = applyScannerGrade(mR, densityGain, contrastPow, stock.baseFloor) * warmthR
      val bG = applyScannerGrade(mG, densityGain, contrastPow, stock.baseFloor) * tintG
      val bB = applyScannerGrade(mB, densityGain, contrastPow, stock.baseFloor) * warmthB

      val outLuma = (0.2126f * bR + 0.7152f * bG + 0.0722f * bB).coerceIn(0f, 1.2f)
      val smask = exp(-outLuma * 14.0f)
      val hmask = (((outLuma - 0.35f) / 0.65f).coerceIn(0f, 1f)).pow(1.5f)
      out[0] = max(0f, bR + smask * stock.shadowTintRgb[0] + hmask * stock.highlightTintRgb[0])
      out[1] = max(0f, bG + smask * stock.shadowTintRgb[1] + hmask * stock.highlightTintRgb[1])
      out[2] = max(0f, bB + smask * stock.shadowTintRgb[2] + hmask * stock.highlightTintRgb[2])
    }
  }

  fun developCurve(
    exposure: Float,
    stock: FilmStock,
    effNegGamma: Float,
    effToeBase: Float,
    toeMult: Float,
    gamMult: Float,
  ): Float {
    val e = max(1e-5f, exposure)
    val u = log10(e + 0.0018f) + 0.7447f
    val toe = effToeBase * toeMult
    val shoulderSpread = if (u > 0f) (0.72f + stock.shoulderStrength * 0.34f) else 1.0f

    return if (stock.process == EmulsionProcess.E6_SLIDE) {
      val slope = effNegGamma * gamMult * 1.12f
      val centered = (u / shoulderSpread) * slope
      if (centered >= 0f) {
        (0.18f + 0.85f * (1.0f - exp(-centered * 1.28f))).coerceIn(0f, 1.15f)
      } else {
        (0.18f * exp(centered * (1.42f + toe * 0.72f))).coerceIn(0f, 1.15f)
      }
    } else {
      val negLog = 2.35f * effNegGamma * gamMult * (u / shoulderSpread)
      val negDensity = 1.0f / (1.0f + exp(-negLog))
      val paperCentered = (negDensity - 0.50f) * stock.paperGamma * 2.15f
      if (paperCentered >= 0f) {
        (0.18f + 0.84f * (1.0f - exp(-paperCentered * 1.16f))).coerceIn(0f, 1.15f)
      } else {
        (0.18f * exp(paperCentered * (1.85f + toe * 1.25f))).coerceIn(0f, 1.15f)
      }
    }
  }

  fun applyScannerGrade(v: Float, densityGain: Float, contrastPow: Float, baseFloor: Float): Float {
    val expV = max(1e-5f, v * densityGain)
    val cV = 0.18f * (expV / 0.18f).pow(contrastPow)
    return max(baseFloor, cV)
  }

  fun hashFloat(x: Int, y: Int, seed: Int): Float {
    var h = x * 374761393 + y * 668265263 + seed * 1442695041
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0x7FFFFFFF).toFloat() / 2147483647.0f
  }

  fun gaussianHash(x: Int, y: Int, seed: Int): Float =
    (hashFloat(x, y, seed) + hashFloat(x + 19, y - 7, seed + 101) + hashFloat(x - 13, y + 23, seed + 211) - 1.5f) * 2.0f

  fun sampleLatticeGaussian(fx: Float, fy: Float, seed: Int): Float {
    val ix = floor(fx).toInt()
    val iy = floor(fy).toInt()
    val tx = fx - ix
    val ty = fy - iy
    val g00 = gaussianHash(ix, iy, seed)
    val g10 = gaussianHash(ix + 1, iy, seed)
    val g01 = gaussianHash(ix, iy + 1, seed)
    val g11 = gaussianHash(ix + 1, iy + 1, seed)
    val v = (g00 * (1f - tx) + g10 * tx) * (1f - ty) + (g01 * (1f - tx) + g11 * tx) * ty
    val comp = 1f + 0.72f * (tx * (1f - tx) + ty * (1f - ty))
    return v * comp
  }

  private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
  }

  fun voronoiCrystalSignal(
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
        val px = cxCell + 0.14f + 0.72f * hashFloat(cxCell, cyCell, seed)
        val py = cyCell + 0.14f + 0.72f * hashFloat(cxCell, cyCell, seed + 53)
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
        val platelet = smoothstep(0f, 0.24f, edgeDist) * (1f - smoothstep(0.46f, 0.78f, d1))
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
          val shape = speck * 0.82f + (1f - smoothstep(0f, 0.42f, d1)) * 0.35f
          bestVal * shape * 1.65f
        }
      }
      CrystalType.CORE_SHELL_DELTA -> {
        val core = exp(-minD1Sq * 5.0f)
        val shell = smoothstep(0f, 0.22f, edgeDist) * (1f - smoothstep(0.50f, 0.85f, d1))
        val shape = if (bleachedDyeCloud) (core * 0.55f + shell * 0.45f) else (core * 0.65f + shell * 0.55f)
        bestVal * shape * 1.48f
      }
    }
  }

  fun simCrystalNoisePhysical(
    gx: Float,
    gy: Float,
    seed: Int,
    exposure: Float,
    grainAmt: Float,
    clump: Float,
    shadowSup: Float,
    crystalType: CrystalType,
    bleachedDyeCloud: Boolean,
  ): Float {
    if (grainAmt <= 0.001f) return 0f
    val pF = 1f - exp(-exposure * 9.5f)
    val pM = 1f - exp(-exposure * 2.8f)
    val pS = 1f - exp(-exposure * 0.75f)
    val dlt = 1f - shadowSup * exp(-exposure * 12.0f)
    val eF = sqrt(max(0f, pF * (1f - pF * 0.72f))) * dlt
    val eM = sqrt(max(0f, pM * (1f - pM * 0.62f)))
    val eS = sqrt(max(0f, pS * (1f - pS * 0.45f)))

    val freqMult = when (crystalType) {
      CrystalType.TABULAR_T_GRAIN -> 0.78f
      CrystalType.CUBIC_CLASSIC -> 0.95f
      CrystalType.CORE_SHELL_DELTA -> 0.56f
    }
    val nFine = if (bleachedDyeCloud) {
      sampleLatticeGaussian(gx * 0.85f, gy * 0.85f, seed) * 0.72f
    } else {
      val grit = if (crystalType == CrystalType.CUBIC_CLASSIC) 1.12f else 0.92f
      sampleLatticeGaussian(gx, gy, seed) * grit
    }
    val nMed = voronoiCrystalSignal(gx * 0.48f * freqMult, gy * 0.48f * freqMult, seed + 31, crystalType, bleachedDyeCloud)
    val nCoarse = voronoiCrystalSignal(gx * 0.24f * freqMult, gy * 0.24f * freqMult, seed + 67, crystalType, bleachedDyeCloud)
    val comb = nFine * eS * 0.50f + nMed * eM * (0.52f + clump * 0.35f) + nCoarse * eF * (0.34f + clump * 0.42f)
    return (comb * 0.175f * grainAmt).coerceIn(-0.62f, 0.85f)
  }

  private fun microCrystalField(
    filmX: Float,
    filmY: Float,
    seed: Int,
    exposure: Float,
    grainAmt: Float,
    clump: Float,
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
    val med = voronoiCrystalSignal(filmX * 1.15f * freqMult, filmY * 1.15f * freqMult, seed + 41, crystalType, bleachedDyeCloud)
    val fine = voronoiCrystalSignal(filmX * 2.25f * freqMult, filmY * 2.25f * freqMult, seed + 97, crystalType, bleachedDyeCloud)
    val sF = exp(-exposure * 4.5f)
    val mF = (exposure * 3.2f) * exp(-exposure * 1.3f)
    val hF = 1f - exp(-exposure * 1.6f)
    val raw = coarse * (0.34f + sF * 0.48f + clump * 0.25f) + med * (0.42f + mF * 0.55f) + fine * (0.28f + hF * 0.32f)
    return (raw * 0.34f * grainAmt).coerceIn(-0.75f, 0.95f)
  }

  fun linToSrgbByte(v: Float): Int {
    val c = v.coerceIn(0f, 1f)
    val enc = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1.0f / 2.4f) - 0.055f
    return (enc * 255f).roundToInt().coerceIn(0, 255)
  }

  /**
   * Converts display-referred sRGB (JPEG / embedded preview) into scene-referred linear light.
   * Gently relaxes baked-in camera S-curve contrast around 18% gray so applying a second film
   * H&D x RA-4 curve does not double-crush shadows or clip highlights.
   */
  fun srgbToLinear(u8: Int): Float {
    val s = (u8 and 0xFF) / 255.0f
    val lin = if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
    // Relax baked-in JPEG contrast (~gamma 0.84 around 0.18 middle gray)
    val relaxed = if (lin > 1e-5f) 0.18f * (lin / 0.18f).pow(0.84f) else 0f
    // Smooth highlight headroom reconstruction above 0.78 for natural film shoulder & halation
    return if (relaxed > 0.78f) {
      val t = (relaxed - 0.78f) / 0.22f
      0.78f + 0.22f * t + 0.75f * t * t * t
    } else relaxed
  }

  private fun applyGelatinMtfDiffusion(rgb: FloatArray, w: Int, h: Int, mtfSigma: Float) {
    val step = max(1, (max(w, h) / 2600f).roundToInt())
    val resScale = (max(w, h).toFloat() / 2400f).coerceIn(0.22f, 1.0f)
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

  private fun boxBlur3Pass(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    val r = max(1, (radius * 0.62f).roundToInt())
    val p1 = boxBlur(src, w, h, r)
    val p2 = boxBlur(p1, w, h, r)
    return boxBlur(p2, w, h, r)
  }

  private fun boxBlur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    val r = max(1, radius)
    val inv = 1.0f / (2 * r + 1)
    val tmp = FloatArray(w * h)
    val out = FloatArray(w * h)
    for (y in 0 until h) {
      val row = y * w
      var sum = src[row] * (r + 1)
      for (i in 1..r) sum += src[row + min(w - 1, i)]
      for (x in 0 until w) {
        tmp[row + x] = sum * inv
        sum += src[row + min(w - 1, x + r + 1)] - src[row + max(0, x - r)]
      }
    }
    for (x in 0 until w) {
      var sum = tmp[x] * (r + 1)
      for (i in 1..r) sum += tmp[min(h - 1, i) * w + x]
      for (y in 0 until h) {
        out[y * w + x] = sum * inv
        sum += tmp[min(h - 1, y + r + 1) * w + x] - tmp[max(0, y - r) * w + x]
      }
    }
    return out
  }
}
