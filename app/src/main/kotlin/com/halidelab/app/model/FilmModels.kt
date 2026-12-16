package com.halidelab.app.model

import android.content.Context
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
enum class StockCategory(val title: String) {
  CINEMA("CINEMA · NO REMJET"),
  COLOR_NEGATIVE("COLOR NEGATIVE"),
  SLIDE_E6("SLIDE REVERSAL · E-6"),
  BLACK_WHITE("BLACK & WHITE"),
}

@Serializable
enum class EmulsionProcess {
  ECN2_PRINT,
  C41_RA4_PRINT,
  E6_SLIDE,
  BW_SILVER_PRINT,
}

@Serializable
enum class CrystalType(
  val shortLabel: String,
  val displayLabel: String,
  val intId: Int,
) {
  TABULAR_T_GRAIN("T-GRAIN", "Tabular T-Grain Platelets", 0),
  CUBIC_CLASSIC("CUBIC", "Classic 3D Cubic Silver", 1),
  CORE_SHELL_DELTA("DELTA", "Core-Shell Epitaxial Tabular", 2),
}

@Serializable
enum class CrystalTypeOverride(val shortLabel: String, val label: String) {
  STOCK_DEFAULT("AUTO", "Stock Default Crystal"),
  TABULAR_T_GRAIN("T-GRAIN", "Tabular T-Grain Platelets"),
  CUBIC_CLASSIC("CUBIC", "Classic 3D Cubic Silver"),
  CORE_SHELL_DELTA("DELTA", "Delta Core-Shell Tabular");

  fun resolve(stock: FilmStock): CrystalType = when (this) {
    STOCK_DEFAULT -> stock.crystalType
    TABULAR_T_GRAIN -> CrystalType.TABULAR_T_GRAIN
    CUBIC_CLASSIC -> CrystalType.CUBIC_CLASSIC
    CORE_SHELL_DELTA -> CrystalType.CORE_SHELL_DELTA
  }
}

@Serializable
enum class FilmAspectRatio(
  val label: String,
  val shortLabel: String,
  val landscapeBadge: String,
  val portraitBadge: String,
  val ratioLongToShort: Float?,
) {
  NATIVE("Native Sensor (4:3)", "4:3", "4:3", "3:4", null),
  CLASSIC_35MM("35mm Classic (3:2)", "3:2", "35MM · 3:2", "35MM · 2:3", 1.5f),
  SQUARE_6X6("Medium Format 6×6 (1:1)", "1:1", "6×6 · 1:1", "6×6 · 1:1", 1.0f),
  CINEMA_16_9("Widescreen (16:9)", "16:9", "CINE · 16:9", "VERT · 9:16", 16f / 9f),
  CINEMASCOPE_239("CinemaScope (2.39:1)", "2.39", "SCOPE · 2.39:1", "VERT · 1:2.39", 2.39f),
  XPAN_65_24("XPan Panoramic (65:24)", "XPAN", "XPAN · 65:24", "XPAN · 24:65", 65f / 24f);

  fun badgeFor(isHeldLandscape: Boolean, swapOrientation: Boolean): String {
    if (this == NATIVE) return if (isHeldLandscape) "4:3" else "3:4"
    if (this == SQUARE_6X6) return landscapeBadge
    val effectiveLandscape = if (swapOrientation) !isHeldLandscape else isHeldLandscape
    return if (effectiveLandscape) landscapeBadge else portraitBadge
  }
}

@Serializable
enum class FilmFormat(val label: String, val shortLabel: String, val refScale: Float) {
  HALF_FRAME_18X24("Half-Frame (18×24)", "HALF", 0.68f),
  FULL_FRAME_35MM("35mm (24×36)", "35MM", 1.00f),
  MEDIUM_FORMAT_6X7("Medium Format (6×7)", "120", 1.75f),
}

@Serializable
enum class OpticalFilter(
  val label: String,
  val shortLabel: String,
  val rgbR: Float,
  val rgbG: Float,
  val rgbB: Float,
) {
  NONE("No Filter", "NONE", 1.000f, 1.000f, 1.000f),
  WARM_85B("85B Warm (Day→Tungsten)", "85B", 1.340f, 0.960f, 0.640f),
  YELLOW_8("Yellow #8 (Sky Contrast)", "Y8", 1.120f, 1.080f, 0.480f),
  ORANGE_21("Orange #21 (Street B&W)", "O21", 1.420f, 0.940f, 0.160f),
  RED_25("Red #25A (Dramatic Sky)", "R25", 1.920f, 0.420f, 0.060f),
  GREEN_11("Green #11 (Foliage/Skin)", "G11", 0.760f, 1.380f, 0.640f),
}

@Serializable
internal data class FilmStockCatalogFile(
  val schemaVersion: Int = 1,
  val defaultStockId: String = "LIMINAL_640T",
  val macosDefaultStockId: String = "KODAK_PORTRA_400",
  val stocks: List<FilmStockDto>,
)

@Serializable
internal data class FilmStockDto(
  val id: String,
  val displayName: String,
  val shortCode: String,
  val category: StockCategory,
  val process: EmulsionProcess,
  val isoRating: Int,
  val datasheetRef: String,
  val balanceLabel: String,
  val description: String,
  val isMonochrome: Boolean,
  val tungstenBalanced: Boolean = false,
  val crystalType: CrystalType = CrystalType.TABULAR_T_GRAIN,
  val bleachedDyeCloud: Boolean = true,
  val accentHex: String,
  val tungstenKelvin: Float,
  val halationThreshold: Float,
  val halationIntensity: Float,
  val halationSpreadFraction: Float,
  val grainScale: Float,
  val grainClumping: Float,
  val shadowGrainSuppression: Float,
  val dirCouplerStrength: Float = 0.24f,
  val mtfBlurSigma: Float = 0.45f,
  val negGamma: Float,
  val paperGamma: Float,
  val toeStrength: Float,
  val shoulderStrength: Float,
  val saturationBoost: Float,
  val adjacencyStrength: Float,
  val baseFloor: Float,
  val spectralMatrix: List<Float>,
  val scannerMatrix: List<Float>,
  val channelToe: List<Float>,
  val channelGamma: List<Float>,
  val monochromeWeights: List<Float>,
  val monochromePaperTone: List<Float>,
  val shadowTintRgb: List<Float>,
  val highlightTintRgb: List<Float>,
) {
  fun toModel(): FilmStock {
    val hexClean = accentHex.removePrefix("#")
    val parsedColor = (0xFF000000L or hexClean.toLong(16))
    return FilmStock(
      id = id,
      displayName = displayName,
      shortCode = shortCode,
      category = category,
      process = process,
      isoRating = isoRating,
      datasheetRef = datasheetRef,
      balanceLabel = balanceLabel,
      description = description,
      isMonochrome = isMonochrome,
      tungstenBalanced = tungstenBalanced,
      crystalType = crystalType,
      bleachedDyeCloud = bleachedDyeCloud,
      accentHex = parsedColor,
      tungstenKelvin = tungstenKelvin,
      halationThreshold = halationThreshold,
      halationIntensity = halationIntensity,
      halationSpreadFraction = halationSpreadFraction,
      grainScale = grainScale,
      grainClumping = grainClumping,
      shadowGrainSuppression = shadowGrainSuppression,
      dirCouplerStrength = dirCouplerStrength,
      mtfBlurSigma = mtfBlurSigma,
      negGamma = negGamma,
      paperGamma = paperGamma,
      toeStrength = toeStrength,
      shoulderStrength = shoulderStrength,
      saturationBoost = saturationBoost,
      adjacencyStrength = adjacencyStrength,
      baseFloor = baseFloor,
      spectralMatrix = spectralMatrix.toFloatArray(),
      scannerMatrix = scannerMatrix.toFloatArray(),
      channelToe = channelToe.toFloatArray(),
      channelGamma = channelGamma.toFloatArray(),
      monochromeWeights = monochromeWeights.toFloatArray(),
      monochromePaperTone = monochromePaperTone.toFloatArray(),
      shadowTintRgb = shadowTintRgb.toFloatArray(),
      highlightTintRgb = highlightTintRgb.toFloatArray(),
    )
  }
}

/**
 * Film stock model loaded directly from `shared/film_stocks.json`.
 * Serializes as its string ID (e.g. "KODAK_PORTRA_400") for backward-compatible frame storage.
 */
@Serializable(with = FilmStockIdSerializer::class)
data class FilmStock(
  val id: String,
  val displayName: String,
  val shortCode: String,
  val category: StockCategory,
  val process: EmulsionProcess,
  val isoRating: Int,
  val datasheetRef: String,
  val balanceLabel: String,
  val description: String,
  val isMonochrome: Boolean,
  val tungstenBalanced: Boolean,
  val crystalType: CrystalType,
  val bleachedDyeCloud: Boolean,
  val accentHex: Long,
  val tungstenKelvin: Float,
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
) {
  override fun equals(other: Any?): Boolean = (other as? FilmStock)?.id == id
  override fun hashCode(): Int = id.hashCode()

  companion object {
    val entries: List<FilmStock>
      get() = FilmStockCatalog.all

    val defaultStock: FilmStock
      get() = FilmStockCatalog.defaultStock

    fun byId(id: String): FilmStock = FilmStockCatalog.byId(id)
  }
}

object FilmStockCatalog {
  private val json = Json { ignoreUnknownKeys = true }

  @Volatile
  private var loaded: List<FilmStock>? = null

  @Volatile
  private var defaultId: String = "LIMINAL_640T"

  val all: List<FilmStock>
    get() = loaded ?: loadFromFallbackFilesystem()

  val defaultStock: FilmStock
    get() = byId(defaultId)

  fun initialize(context: Context) {
    if (loaded != null) return
    val text = context.assets.open("film_stocks.json").bufferedReader().use { it.readText() }
    parseAndStore(text)
  }

  fun initializeFromJson(jsonText: String) {
    parseAndStore(jsonText)
  }

  fun byId(id: String): FilmStock {
    val list = all
    return list.firstOrNull { it.id == id } ?: list.first()
  }

  private fun parseAndStore(jsonText: String) {
    val parsed = json.decodeFromString<FilmStockCatalogFile>(jsonText)
    defaultId = parsed.defaultStockId
    loaded = parsed.stocks.map { it.toModel() }
  }

  private fun loadFromFallbackFilesystem(): List<FilmStock> {
    // Supports JVM unit tests running from either repo root or app/ module directory
    val candidates = listOf(
      File("../shared/film_stocks.json"),
      File("shared/film_stocks.json"),
      File("app/src/main/assets/film_stocks.json"),
    )
    val file = candidates.firstOrNull { it.exists() }
      ?: error("Unable to locate shared/film_stocks.json (call FilmStockCatalog.initialize(context) on Android)")
    parseAndStore(file.readText())
    return loaded!!
  }
}

object FilmStockIdSerializer : KSerializer<FilmStock> {
  override val descriptor: SerialDescriptor =
    PrimitiveSerialDescriptor("FilmStock", PrimitiveKind.STRING)

  override fun serialize(encoder: Encoder, value: FilmStock) {
    encoder.encodeString(value.id)
  }

  override fun deserialize(decoder: Decoder): FilmStock {
    return FilmStockCatalog.byId(decoder.decodeString())
  }
}

@Serializable
data class DevelopSettings(
  val stock: FilmStock = FilmStock.defaultStock,
  val exposureEv: Float = 0.0f,
  val pushPullStops: Float = 0.0f,
  val opticalFilter: OpticalFilter = OpticalFilter.NONE,
  val filmFormat: FilmFormat = FilmFormat.FULL_FRAME_35MM,
  val aspectRatio: FilmAspectRatio = FilmAspectRatio.NATIVE,
  val swapAspectOrientation: Boolean = false,
  val crystalOverride: CrystalTypeOverride = CrystalTypeOverride.STOCK_DEFAULT,
  val scanDensity: Float = 0.0f,
  val scanContrast: Float = 1.0f,
  val scanWarmth: Float = 0.0f,
  val scanTint: Float = 0.0f,
  val halationStrength: Float = 1.0f,
  val grainIntensity: Float = 1.0f,
)

@Serializable
enum class SourceType {
  CAMERA_RAW,
  CAMERA_JPEG,
  IMPORTED_DNG,
  IMPORTED_IMAGE,
  SYNTHETIC_RAW,
}

@Serializable
enum class FrameStatus {
  QUEUED,
  DEVELOPING,
  PAUSED,
  READY,
  FAILED,
}

@Serializable
data class FilmFrame(
  val id: String,
  val createdAtMs: Long,
  val title: String,
  val sourceType: SourceType,
  val rawFileName: String,
  val developedFileName: String? = null,
  val previewFileName: String? = null,
  val originalPreviewFileName: String? = null,
  val width: Int = 0,
  val height: Int = 0,
  val iso: Int? = null,
  val shutterNs: Long? = null,
  val evBias: Float = 0f,
  val focalLengthEq35Mm: Int? = null,
  val cropZoomFactor: Float = 1.0f,
  val cameraModel: String? = null,
  val isRawNegative: Boolean = false,
  val settings: DevelopSettings = DevelopSettings(),
  val status: FrameStatus = FrameStatus.QUEUED,
  val progress: Float = 0f,
  val stageLabel: String = "Queued for darkroom",
  val etaSeconds: Int = 0,
  val fastDevelop: Boolean = false,
  val errorMessage: String? = null,
  val parentFrameId: String? = null,
  val simulatedCrystalsMillions: Long = 0L,
) {
  val isFinished: Boolean
    get() = status == FrameStatus.READY && developedFileName != null

  val isInQueue: Boolean
    get() = status == FrameStatus.QUEUED || status == FrameStatus.DEVELOPING || status == FrameStatus.PAUSED
}

enum class MicroscopeChannel(val label: String) {
  COMPOSITE("Composite"),
  RED_CYAN("Red / Cyan Dye"),
  GREEN_MAGENTA("Green / Mag Dye"),
  BLUE_YELLOW("Blue / Yel Dye"),
  RAW_NEGATIVE("Linear RAW"),
}
