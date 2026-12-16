package com.halidelab.app.engine

import com.halidelab.app.model.CrystalTypeOverride
import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.FilmFormat
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.OpticalFilter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Cross-platform Golden Parity Test (v2):
 * Verifies BOTH per-pixel math across all 15 stocks AND full end-to-end 16x16 HDR frames
 * (3-pass halation + per-layer gelatin MTF + Eberhard adjacency + physical film-frame grain +
 * subtractive CMY DIR couplers + push/pull + optical filters) against Swift-generated golden vectors.
 */
class CrossPlatformParityTest {

  @Serializable
  private data class ParityRecipe(
    val exposureEv: Float,
    val pushPullStops: Float = 0f,
    val opticalFilter: OpticalFilter = OpticalFilter.NONE,
    val filmFormat: FilmFormat = FilmFormat.FULL_FRAME_35MM,
    val crystalOverride: CrystalTypeOverride = CrystalTypeOverride.STOCK_DEFAULT,
    val scanDensity: Float,
    val scanContrast: Float,
    val scanWarmth: Float,
    val scanTint: Float,
    val grainIntensity: Float,
  )

  @Serializable
  private data class ParityVector(
    val name: String,
    val x: Int,
    val y: Int,
    val frameW: Int,
    val frameH: Int,
    val rawRgb: List<Float>,
    val recipe: ParityRecipe,
  )

  @Serializable
  private data class ParityExpected(
    val vectorName: String,
    val linearRgb: List<Float>,
    val srgbBytes: List<Int>,
  )

  @Serializable
  private data class ParityStockSuite(
    val stockId: String,
    val cases: List<ParityExpected>,
  )

  @Serializable
  private data class FullFrameParityCase(
    val name: String,
    val stockId: String,
    val recipe: ParityRecipe,
    val expectedLinearRgb: List<Float>,
    val expectedSrgbBytes: List<Int>,
  )

  @Serializable
  private data class FullFrameParitySuite(
    val width: Int,
    val height: Int,
    val rawRgb: List<Float>,
    val cases: List<FullFrameParityCase>,
  )

  @Serializable
  private data class GoldenParityFile(
    val schemaVersion: Int,
    val toleranceLinear: Float,
    val maxSrgbByteDelta: Int,
    val vectors: List<ParityVector>,
    val stocks: List<ParityStockSuite>,
    val fullFrame: FullFrameParitySuite,
  )

  private val json = Json { ignoreUnknownKeys = true }

  private fun locateGoldenFile(): File {
    val candidates = listOf(
      File("shared/golden_parity.json"),
      File("../shared/golden_parity.json"),
      File("../../shared/golden_parity.json"),
    )
    return candidates.firstOrNull { it.isFile }
      ?: error("Could not locate shared/golden_parity.json from ${File(".").absolutePath}")
  }

  private fun toSettings(stock: FilmStock, r: ParityRecipe) = DevelopSettings(
    stock = stock,
    exposureEv = r.exposureEv,
    pushPullStops = r.pushPullStops,
    opticalFilter = r.opticalFilter,
    filmFormat = r.filmFormat,
    crystalOverride = r.crystalOverride,
    scanDensity = r.scanDensity,
    scanContrast = r.scanContrast,
    scanWarmth = r.scanWarmth,
    scanTint = r.scanTint,
    halationStrength = 1.0f,
    grainIntensity = r.grainIntensity,
  )

  @Test
  fun kotlinEngineMatchesGoldenParityAcrossAllStocksAndFullHdrFrames() {
    val golden = json.decodeFromString(GoldenParityFile.serializer(), locateGoldenFile().readText())
    val vectorMap = golden.vectors.associateBy { it.name }

    val kotlinIds = FilmStock.entries.map { it.id }
    val goldenIds = golden.stocks.map { it.stockId }
    assertEquals("Catalog stock IDs must match golden parity file", goldenIds, kotlinIds)

    var maxFloatDiff = 0f
    var maxByteDiff = 0
    var pixelChannels = 0

    for (suite in golden.stocks) {
      val stock = FilmStock.byId(suite.stockId)
      for (expected in suite.cases) {
        val vec = vectorMap[expected.vectorName] ?: error("Missing vector ${expected.vectorName}")
        val (r, g, b) = SilverHalidePhysicsEngine.developSinglePixelForParity(
          x = vec.x, y = vec.y, frameW = vec.frameW, frameH = vec.frameH,
          rawR = vec.rawRgb[0], rawG = vec.rawRgb[1], rawB = vec.rawRgb[2],
          settings = toSettings(stock, vec.recipe),
        )
        val actualLin = listOf(r, g, b)
        val actualSrgb = listOf(
          LinearImage.linearToSrgbByte(r),
          LinearImage.linearToSrgbByte(g),
          LinearImage.linearToSrgbByte(b),
        )
        for (c in 0 until 3) {
          val fDiff = abs(actualLin[c] - expected.linearRgb[c])
          val bDiff = abs(actualSrgb[c] - expected.srgbBytes[c])
          if (fDiff > maxFloatDiff) maxFloatDiff = fDiff
          if (bDiff > maxByteDiff) maxByteDiff = bDiff
          pixelChannels++
          assertTrue(
            "Pixel linear mismatch [${suite.stockId}/${expected.vectorName} ch=$c]: kotlin=${actualLin[c]} vs golden=${expected.linearRgb[c]} (diff=$fDiff)",
            fDiff <= golden.toleranceLinear,
          )
          assertTrue(
            "Pixel sRGB mismatch [${suite.stockId}/${expected.vectorName} ch=$c]: kotlin=${actualSrgb[c]} vs golden=${expected.srgbBytes[c]}",
            bDiff <= golden.maxSrgbByteDelta,
          )
        }
      }
    }

    // Full end-to-end 16x16 HDR frame verification (Halation + Gelatin MTF + Eberhard + Grain + CMY DIR)
    val ff = golden.fullFrame
    val rawArr = ff.rawRgb.toFloatArray()
    var frameChannels = 0
    for (fc in ff.cases) {
      val stock = FilmStock.byId(fc.stockId)
      val actual = SilverHalidePhysicsEngine.developFrameSyncForParity(
        w = ff.width, h = ff.height, rawRgb = rawArr, settings = toSettings(stock, fc.recipe),
      )
      assertEquals(fc.expectedLinearRgb.size, actual.size)
      for (i in actual.indices) {
        val fDiff = abs(actual[i] - fc.expectedLinearRgb[i])
        val bDiff = abs(LinearImage.linearToSrgbByte(actual[i]) - fc.expectedSrgbBytes[i])
        if (fDiff > maxFloatDiff) maxFloatDiff = fDiff
        if (bDiff > maxByteDiff) maxByteDiff = bDiff
        frameChannels++
        assertTrue(
          "Full-frame linear mismatch [${fc.name} idx=$i]: kotlin=${actual[i]} vs golden=${fc.expectedLinearRgb[i]} (diff=$fDiff)",
          fDiff <= golden.toleranceLinear,
        )
        assertTrue(
          "Full-frame sRGB mismatch [${fc.name} idx=$i]: kotlin=${LinearImage.linearToSrgbByte(actual[i])} vs golden=${fc.expectedSrgbBytes[i]}",
          bDiff <= golden.maxSrgbByteDelta,
        )
      }
    }

    println(
      "Kotlin Golden Parity PASSED: ${golden.stocks.size} stocks x ${golden.vectors.size} vectors ($pixelChannels ch) + " +
        "${ff.cases.size} full ${ff.width}x${ff.height} HDR frames ($frameChannels ch) | max linear delta = $maxFloatDiff | max sRGB diff = $maxByteDiff",
    )
  }
}
