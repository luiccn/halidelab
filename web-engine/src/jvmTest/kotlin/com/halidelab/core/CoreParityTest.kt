package com.halidelab.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CoreParityTest {
  @Test
  fun catalogLoadsAll15StocksAndDevelopsCleanly() {
    val catalogFile = File("../shared/film_stocks.json")
    assertTrue("shared/film_stocks.json must exist", catalogFile.exists())
    val count = FilmStockCatalog.loadFromJson(catalogFile.readText())
    assertEquals(15, count)

    val w = 16
    val h = 16
    val rgb = FloatArray(w * h * 3) { i -> 0.18f + (i % 7) * 0.04f }
    val frame = SilverHalideCoreEngine.develop(
      LinearBuffer(w, h, rgb, isRaw = true, cameraModel = "TestCam"),
      DevelopRecipeDto(stockId = "KODAK_PORTRA_400", crystalOverride = "TABULAR_T_GRAIN"),
    )
    assertEquals(w * h * 4, frame.rgba.size)
    assertEquals(64, frame.telemetry.rHist.size)
  }
}
