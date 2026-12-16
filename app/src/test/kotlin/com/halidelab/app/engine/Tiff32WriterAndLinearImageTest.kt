package com.halidelab.app.engine

import com.halidelab.app.model.FilmAspectRatio
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.StockCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Tiff32WriterAndLinearImageTest {

  @Test
  fun allFilmStocksCoverExpectedFamiliesAndValidPhysics() {
    assertEquals(15, FilmStock.entries.size)
    assertTrue(FilmStock.entries.any { it.id == "KODAK_PORTRA_400" })
    assertTrue(FilmStock.entries.any { it.id == "KODAK_EKTAR_100" })
    assertTrue(FilmStock.entries.any { it.id == "KODAK_VISION3_250D" })
    assertTrue(FilmStock.entries.any { it.id == "FUJI_PRO_400H" })
    assertTrue(FilmStock.entries.any { it.id == "FUJI_VELVIA_50" })
    assertTrue(FilmStock.entries.any { it.id == "KODAK_DOUBLE_X_5222" })
    assertTrue(FilmStock.entries.any { it.id == "KODAK_TRIX_400" })
    assertTrue(FilmStock.entries.any { it.id == "ILFORD_HP5_400" })
    assertTrue(FilmStock.entries.any { it.id == "ILFORD_DELTA_3200" })
    StockCategory.entries.forEach { cat ->
      assertTrue("Category $cat should have stocks", FilmStock.entries.any { it.category == cat })
    }
    FilmStock.entries.forEach { stock ->
      assertTrue(stock.negGamma > 0.4f)
      assertTrue(stock.paperGamma >= 1.0f)
      assertTrue(stock.grainScale > 0.2f)
      assertTrue(stock.baseFloor in 0.001f..0.01f)
    }
  }

  @Test
  fun panoramicXpanAndSquareAspectCropsMaximizeSensorUsageAndAllowSwap() {
    val portrait = LinearImage(120, 160, FloatArray(120 * 160 * 3) { 0.18f })
    // Default (MAX SENSOR): aligns XPan long side with portrait 160px long edge -> 59x160 (+78% pixels!)
    val xpanMaxFromPortrait = portrait.centerCropAspectRatio(FilmAspectRatio.XPAN_65_24, swapOrientation = false)
    assertEquals(59, xpanMaxFromPortrait.width)
    assertEquals(160, xpanMaxFromPortrait.height)

    // Explicit swap (CROSS-CROP): horizontal XPan strip from vertical capture -> 120x44
    val xpanCrossFromPortrait = portrait.centerCropAspectRatio(FilmAspectRatio.XPAN_65_24, swapOrientation = true)
    assertEquals(120, xpanCrossFromPortrait.width)
    assertEquals(44, xpanCrossFromPortrait.height)

    // Landscape capture (MAX SENSOR): aligns XPan long side with 160px wide edge -> 160x59
    val landscape = LinearImage(160, 120, FloatArray(160 * 120 * 3) { 0.18f })
    val xpanMaxFromLandscape = landscape.centerCropAspectRatio(FilmAspectRatio.XPAN_65_24, swapOrientation = false)
    assertEquals(160, xpanMaxFromLandscape.width)
    assertEquals(59, xpanMaxFromLandscape.height)

    val square = portrait.centerCropAspectRatio(FilmAspectRatio.SQUARE_6X6)
    assertEquals(120, square.width)
    assertEquals(120, square.height)
  }

  @Test
  fun syntheticNeonNegativePreservesHdrHeadroom() {
    val img = LinearImage.createSyntheticNeonNegative(120, 160)
    assertEquals(120, img.width)
    assertEquals(160, img.height)
    assertTrue(img.isRaw)
    val maxVal = img.rgb.maxOrNull() ?: 0f
    // Specular lamps & neon tubes should exceed 1.5 linear radiance to trigger halation
    assertTrue("Expected HDR specular > 1.5, got $maxVal", maxVal > 1.5f)
  }

  @Test
  fun tiff32WriterProducesValidIeeeFloat32HeaderAndPixels() {
    val rgb = floatArrayOf(
      0.5f, 0.25f, 0.125f,
      1.5f, 0.75f, 0.0f,
      0.0f, 1.0f, 2.0f,
      0.18f, 0.18f, 0.18f,
    )
    val img = LinearImage(2, 2, rgb)
    val tmp = File.createTempFile("halide_test_", ".tiff")
    try {
      Tiff32Writer.writeFloat32Tiff(img, tmp)
      val bytes = tmp.readBytes()
      // Header 'II', magic 42
      assertEquals('I'.code.toByte(), bytes[0])
      assertEquals('I'.code.toByte(), bytes[1])
      val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      assertEquals(42.toShort(), bb.getShort(2))
      // Total file size >= header + 2*2*3*4 bytes
      assertTrue(bytes.size >= 200 + 48)
      // Check first float pixel at offset 200
      assertEquals(0.5f, bb.getFloat(200), 1e-6f)
      assertEquals(0.25f, bb.getFloat(204), 1e-6f)
      assertEquals(0.125f, bb.getFloat(208), 1e-6f)
    } finally {
      tmp.delete()
    }
  }
}
