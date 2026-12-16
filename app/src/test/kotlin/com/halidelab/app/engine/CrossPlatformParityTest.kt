package com.halidelab.app.engine

import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.FilmStock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Cross-platform Golden Parity Test:
 * Verifies that the Android Kotlin SilverHalidePhysicsEngine matches the macOS Swift
 * SilverHalideEngine to within 1e-4 linear float precision and 0-diff 8-bit sRGB across
 * all 10 film stocks loaded from shared/film_stocks.json.
 */
class CrossPlatformParityTest {

  @Serializable
  private data class ParityRecipe(
    val exposureEv: Float,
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
  private data class GoldenParityFile(
    val schemaVersion: Int,
    val toleranceLinear: Float,
    val maxSrgbByteDelta: Int,
    val vectors: List<ParityVector>,
    val stocks: List<ParityStockSuite>,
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

  @Test
  fun kotlinEngineMatchesGoldenParityAcrossAllTenStocks() {
    val goldenFile = locateGoldenFile()
    val golden = json.decodeFromString(GoldenParityFile.serializer(), goldenFile.readText())
    val vectorMap = golden.vectors.associateBy { it.name }

    // 1. Ensure exact stock inventory parity with shared/film_stocks.json
    val kotlinIds = FilmStock.entries.map { it.id }
    val goldenIds = golden.stocks.map { it.stockId }
    assertEquals("Catalog stock IDs must match golden parity file", goldenIds, kotlinIds)

    var maxFloatDiff = 0f
    var maxByteDiff = 0
    var totalChannels = 0

    // 2. Verify every stock x every test vector against the Swift-generated golden values
    for (suite in golden.stocks) {
      val stock = FilmStock.byId(suite.stockId)
      for (expected in suite.cases) {
        val vec = vectorMap[expected.vectorName]
          ?: error("Missing vector ${expected.vectorName}")
        val settings = DevelopSettings(
          stock = stock,
          exposureEv = vec.recipe.exposureEv,
          scanDensity = vec.recipe.scanDensity,
          scanContrast = vec.recipe.scanContrast,
          scanWarmth = vec.recipe.scanWarmth,
          scanTint = vec.recipe.scanTint,
          halationStrength = 1.0f,
          grainIntensity = vec.recipe.grainIntensity,
        )

        val (r, g, b) = SilverHalidePhysicsEngine.developSinglePixelForParity(
          x = vec.x,
          y = vec.y,
          rawR = vec.rawRgb[0],
          rawG = vec.rawRgb[1],
          rawB = vec.rawRgb[2],
          settings = settings,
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
          totalChannels++

          assertTrue(
            "Linear mismatch [${suite.stockId} / ${expected.vectorName} ch=$c]: " +
              "kotlin=${actualLin[c]} vs golden=${expected.linearRgb[c]} (diff=$fDiff > ${golden.toleranceLinear})",
            fDiff <= golden.toleranceLinear,
          )
          assertTrue(
            "sRGB byte mismatch [${suite.stockId} / ${expected.vectorName} ch=$c]: " +
              "kotlin=${actualSrgb[c]} vs golden=${expected.srgbBytes[c]} (diff=$bDiff > ${golden.maxSrgbByteDelta})",
            bDiff <= golden.maxSrgbByteDelta,
          )
        }
      }
    }

    println(
      "Kotlin Golden Parity PASSED: ${golden.stocks.size} stocks x ${golden.vectors.size} vectors " +
        "($totalChannels channels) | max linear delta = $maxFloatDiff | max sRGB byte diff = $maxByteDiff",
    )
  }
}
