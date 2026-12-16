package com.halidelab.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class EmulsionProcess {
  ECN2_PRINT,
  C41_RA4_PRINT,
  E6_SLIDE,
  BW_SILVER_PRINT;

  companion object {
    fun fromKey(key: String): EmulsionProcess = entries.firstOrNull { it.name == key } ?: C41_RA4_PRINT
  }
}

enum class CrystalType(val shortLabel: String) {
  TABULAR_T_GRAIN("T-GRAIN"),
  CUBIC_CLASSIC("CUBIC"),
  CORE_SHELL_DELTA("DELTA");

  companion object {
    fun fromKey(key: String?): CrystalType = entries.firstOrNull { it.name == key } ?: TABULAR_T_GRAIN
  }
}

enum class CrystalTypeOverride {
  AUTO,
  TABULAR_T_GRAIN,
  CUBIC_CLASSIC,
  CORE_SHELL_DELTA;

  fun resolve(stock: FilmStock): CrystalType = when (this) {
    AUTO -> stock.crystalType
    TABULAR_T_GRAIN -> CrystalType.TABULAR_T_GRAIN
    CUBIC_CLASSIC -> CrystalType.CUBIC_CLASSIC
    CORE_SHELL_DELTA -> CrystalType.CORE_SHELL_DELTA
  }

  companion object {
    fun fromKey(key: String?): CrystalTypeOverride = when (key?.uppercase()) {
      "TABULAR_T_GRAIN" -> TABULAR_T_GRAIN
      "CUBIC_CLASSIC" -> CUBIC_CLASSIC
      "CORE_SHELL_DELTA" -> CORE_SHELL_DELTA
      else -> AUTO
    }
  }
}

enum class FilmFormat(val refScale: Float) {
  HALF_FRAME_18X24(0.68f),
  FULL_FRAME_35MM(1.00f),
  MEDIUM_FORMAT_6X7(1.75f);

  companion object {
    fun fromKey(key: String?): FilmFormat = entries.firstOrNull { it.name == key } ?: FULL_FRAME_35MM
  }
}

enum class OpticalFilter(val r: Float, val g: Float, val b: Float) {
  NONE(1.000f, 1.000f, 1.000f),
  WARM_85B(1.340f, 0.960f, 0.640f),
  YELLOW_8(1.120f, 1.080f, 0.480f),
  ORANGE_21(1.420f, 0.940f, 0.160f),
  RED_25(1.920f, 0.420f, 0.060f),
  GREEN_11(0.760f, 1.380f, 0.640f);

  companion object {
    fun fromKey(key: String?): OpticalFilter = entries.firstOrNull { it.name == key } ?: NONE
  }
}

enum class AspectCrop(val ratioW: Float, val ratioH: Float) {
  ORIGINAL(0f, 0f),
  RATIO_4_3(4f, 3f),
  RATIO_3_2(3f, 2f),
  RATIO_1_1(1f, 1f),
  RATIO_16_9(16f, 9f),
  RATIO_239(2.39f, 1f),
  XPAN_65_24(65f, 24f);

  companion object {
    fun fromKey(key: String?): AspectCrop = entries.firstOrNull { it.name == key } ?: ORIGINAL
  }
}

enum class MicroscopeChannel {
  COMPOSITE,
  RED_CYAN,
  GREEN_MAGENTA,
  BLUE_YELLOW,
  RAW_LINEAR;

  companion object {
    fun fromKey(key: String?): MicroscopeChannel = entries.firstOrNull { it.name == key } ?: COMPOSITE
  }
}

@Serializable
data class FilmStockDto(
  val id: String,
  val displayName: String,
  val shortCode: String,
  val category: String,
  val process: String,
  val isoRating: Int,
  val datasheetRef: String = "",
  val balanceLabel: String = "",
  val description: String = "",
  val isMonochrome: Boolean = false,
  val halationThreshold: Float = 1.2f,
  val halationIntensity: Float = 0.15f,
  val halationSpreadFraction: Float = 0.01f,
  val grainScale: Float = 0.8f,
  val grainClumping: Float = 0.35f,
  val shadowGrainSuppression: Float = 0.0f,
  val dirCouplerStrength: Float = 0.24f,
  val mtfBlurSigma: Float = 0.45f,
  val negGamma: Float = 0.62f,
  val paperGamma: Float = 2.0f,
  val toeStrength: Float = 0.24f,
  val shoulderStrength: Float = 1.0f,
  val saturationBoost: Float = 1.0f,
  val adjacencyStrength: Float = 0.28f,
  val baseFloor: Float = 0.0035f,
  val spectralMatrix: List<Float>,
  val scannerMatrix: List<Float>,
  val channelToe: List<Float>,
  val channelGamma: List<Float>,
  val monochromeWeights: List<Float>,
  val monochromePaperTone: List<Float>,
  val shadowTintRgb: List<Float> = listOf(0f, 0f, 0f),
  val highlightTintRgb: List<Float> = listOf(0f, 0f, 0f),
  val crystalType: String = "TABULAR_T_GRAIN",
  val bleachedDyeCloud: Boolean = true,
)

@Serializable
data class FilmCatalogDto(
  val schemaVersion: Int = 3,
  val defaultStockId: String = "KODAK_PORTRA_400",
  val stocks: List<FilmStockDto>,
)

data class FilmStock(
  val id: String,
  val displayName: String,
  val shortCode: String,
  val category: String,
  val process: EmulsionProcess,
  val isoRating: Int,
  val isMonochrome: Boolean,
  val halationThreshold: Float,
  val halationIntensity: Float,
  val halationSpreadFraction: Float,
  val grainScale: Float,
  val grainClumping: Float,
  val shadowGrainSuppression: Float,
  val dirCouplerStrength: Float,
  val mtfBlurSigma: Float,
  val negGamma: Float,
  val paperGamma: Float,
  val toeStrength: Float,
  val shoulderStrength: Float,
  val saturationBoost: Float,
  val adjacencyStrength: Float,
  val baseFloor: Float,
  val spectralMatrix: FloatArray,
  val scannerMatrix: FloatArray,
  val channelToe: FloatArray,
  val channelGamma: FloatArray,
  val monochromeWeights: FloatArray,
  val monochromePaperTone: FloatArray,
  val shadowTintRgb: FloatArray,
  val highlightTintRgb: FloatArray,
  val crystalType: CrystalType,
  val bleachedDyeCloud: Boolean,
)

object FilmStockCatalog {
  private val json = Json { ignoreUnknownKeys = true }
  private var stocksById: Map<String, FilmStock> = emptyMap()
  private var orderedStocks: List<FilmStock> = emptyList()

  fun loadFromJson(rawJson: String): Int {
    val dto = json.decodeFromString<FilmCatalogDto>(rawJson)
    orderedStocks = dto.stocks.map { s ->
      FilmStock(
        id = s.id,
        displayName = s.displayName,
        shortCode = s.shortCode,
        category = s.category,
        process = EmulsionProcess.fromKey(s.process),
        isoRating = s.isoRating,
        isMonochrome = s.isMonochrome,
        halationThreshold = s.halationThreshold,
        halationIntensity = s.halationIntensity,
        halationSpreadFraction = s.halationSpreadFraction,
        grainScale = s.grainScale,
        grainClumping = s.grainClumping,
        shadowGrainSuppression = s.shadowGrainSuppression,
        dirCouplerStrength = s.dirCouplerStrength,
        mtfBlurSigma = s.mtfBlurSigma,
        negGamma = s.negGamma,
        paperGamma = s.paperGamma,
        toeStrength = s.toeStrength,
        shoulderStrength = s.shoulderStrength,
        saturationBoost = s.saturationBoost,
        adjacencyStrength = s.adjacencyStrength,
        baseFloor = s.baseFloor,
        spectralMatrix = s.spectralMatrix.toFloatArray(),
        scannerMatrix = s.scannerMatrix.toFloatArray(),
        channelToe = s.channelToe.toFloatArray(),
        channelGamma = s.channelGamma.toFloatArray(),
        monochromeWeights = s.monochromeWeights.toFloatArray(),
        monochromePaperTone = s.monochromePaperTone.toFloatArray(),
        shadowTintRgb = s.shadowTintRgb.toFloatArray(),
        highlightTintRgb = s.highlightTintRgb.toFloatArray(),
        crystalType = CrystalType.fromKey(s.crystalType),
        bleachedDyeCloud = s.bleachedDyeCloud,
      )
    }
    stocksById = orderedStocks.associateBy { it.id }
    return orderedStocks.size
  }

  fun all(): List<FilmStock> = orderedStocks

  fun byId(id: String): FilmStock =
    stocksById[id] ?: stocksById["KODAK_PORTRA_400"] ?: orderedStocks.first()
}

@Serializable
data class DevelopRecipeDto(
  val stockId: String = "KODAK_PORTRA_400",
  val exposureEv: Float = 0.0f,
  val pushPullStops: Float = 0.0f,
  val halationStrength: Float = 1.0f,
  val grainIntensity: Float = 1.0f,
  val scanDensity: Float = 0.0f,
  val scanContrast: Float = 1.0f,
  val scanWarmth: Float = 0.0f,
  val scanTint: Float = 0.0f,
  val opticalFilter: String = "NONE",
  val filmFormat: String = "FULL_FRAME_35MM",
  val crystalOverride: String = "AUTO",
  val aspectCrop: String = "ORIGINAL",
  val showClippingOverlay: Boolean = false,
)

data class LinearBuffer(
  val width: Int,
  val height: Int,
  val rgb: FloatArray,
  val isRaw: Boolean = false,
  val cameraModel: String = "",
)

@Serializable
data class DevelopTelemetryDto(
  val outWidth: Int,
  val outHeight: Int,
  val rHist: List<Int>,
  val gHist: List<Int>,
  val bHist: List<Int>,
)

@Serializable
data class MicroscopeTelemetryDto(
  val zoneLabel: String,
  val densityPercent: Int,
  val meanGrainMicrons: Float,
  val halationEnergy: Float,
  val crystalLabel: String,
)
