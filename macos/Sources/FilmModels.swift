import Foundation
import SwiftUI

enum StockCategory: String, CaseIterable, Identifiable {
  case cinema = "CINEMA · NO REMJET"
  case colorNeg = "COLOR NEGATIVE"
  case slideE6 = "SLIDE REVERSAL · E-6"
  case blackWhite = "BLACK & WHITE"
  var id: String { rawValue }

  init(catalogKey: String) {
    switch catalogKey {
    case "CINEMA": self = .cinema
    case "COLOR_NEGATIVE": self = .colorNeg
    case "SLIDE_E6": self = .slideE6
    case "BLACK_WHITE", "BLACK_AND_WHITE": self = .blackWhite
    default: self = .colorNeg
    }
  }
}

enum EmulsionProcess: String {
  case ecn2Print = "ECN2_PRINT"
  case c41Ra4Print = "C41_RA4_PRINT"
  case e6Slide = "E6_SLIDE"
  case bwSilverPrint = "BW_SILVER_PRINT"
}

enum CrystalType: String, CaseIterable, Identifiable, Codable {
  case tabularTGrain = "TABULAR_T_GRAIN"
  case cubicClassic = "CUBIC_CLASSIC"
  case coreShellDelta = "CORE_SHELL_DELTA"

  var id: String { rawValue }

  var intId: UInt32 {
    switch self {
    case .tabularTGrain: return 0
    case .cubicClassic: return 1
    case .coreShellDelta: return 2
    }
  }

  var shortLabel: String {
    switch self {
    case .tabularTGrain: return "T-GRAIN"
    case .cubicClassic: return "CUBIC"
    case .coreShellDelta: return "DELTA"
    }
  }

  var displayLabel: String {
    switch self {
    case .tabularTGrain: return "Tabular T-Grain Platelets"
    case .cubicClassic: return "Classic 3D Cubic Silver"
    case .coreShellDelta: return "Delta Core-Shell Tabular"
    }
  }
}

enum CrystalTypeOverride: String, CaseIterable, Identifiable, Codable {
  case stockDefault = "STOCK_DEFAULT"
  case tabularTGrain = "TABULAR_T_GRAIN"
  case cubicClassic = "CUBIC_CLASSIC"
  case coreShellDelta = "CORE_SHELL_DELTA"

  var id: String { rawValue }

  var shortLabel: String {
    switch self {
    case .stockDefault: return "Auto"
    case .tabularTGrain: return "T-Grain"
    case .cubicClassic: return "Cubic"
    case .coreShellDelta: return "Delta"
    }
  }

  func resolve(for stock: FilmStock) -> CrystalType {
    switch self {
    case .stockDefault: return stock.crystalType
    case .tabularTGrain: return .tabularTGrain
    case .cubicClassic: return .cubicClassic
    case .coreShellDelta: return .coreShellDelta
    }
  }
}

enum FilmFormat: String, CaseIterable, Identifiable, Codable {
  case halfFrame = "HALF_FRAME_18X24"
  case fullFrame35 = "FULL_FRAME_35MM"
  case mediumFormat67 = "MEDIUM_FORMAT_6X7"

  var id: String { rawValue }

  var shortLabel: String {
    switch self {
    case .halfFrame: return "Half 18×24"
    case .fullFrame35: return "35mm"
    case .mediumFormat67: return "120 (6×7)"
    }
  }

  var refScale: Float {
    switch self {
    case .halfFrame: return 0.68
    case .fullFrame35: return 1.00
    case .mediumFormat67: return 1.75
    }
  }
}

enum OpticalFilter: String, CaseIterable, Identifiable, Codable {
  case none = "NONE"
  case warm85B = "WARM_85B"
  case yellow8 = "YELLOW_8"
  case orange21 = "ORANGE_21"
  case red25 = "RED_25"
  case green11 = "GREEN_11"

  var id: String { rawValue }

  var shortLabel: String {
    switch self {
    case .none: return "None"
    case .warm85B: return "85B"
    case .yellow8: return "Y8"
    case .orange21: return "O21"
    case .red25: return "R25"
    case .green11: return "G11"
    }
  }

  var fullLabel: String {
    switch self {
    case .none: return "No Optical Filter"
    case .warm85B: return "85B Warm (5500K → 3200K)"
    case .yellow8: return "Yellow #8 (Sky Separation)"
    case .orange21: return "Orange #21 (Street B&W)"
    case .red25: return "Red #25A (Dramatic Sky)"
    case .green11: return "Green #11 (Foliage & Skin)"
    }
  }

  var rgbMultiplier: (Float, Float, Float) {
    switch self {
    case .none: return (1.000, 1.000, 1.000)
    case .warm85B: return (1.340, 0.960, 0.640)
    case .yellow8: return (1.120, 1.080, 0.480)
    case .orange21: return (1.420, 0.940, 0.160)
    case .red25: return (1.920, 0.420, 0.060)
    case .green11: return (0.760, 1.380, 0.640)
    }
  }
}

enum MicroscopeChannel: String, CaseIterable, Identifiable {
  case composite = "Composite"
  case redCyan = "Red / Cyan"
  case greenMagenta = "Green / Mag"
  case blueYellow = "Blue / Yel"
  case rawLinear = "Linear RAW"
  var id: String { rawValue }
}

private struct FilmCatalogJSON: Decodable {
  let schemaVersion: Int
  let defaultStockId: String
  let macosDefaultStockId: String?
  let stocks: [FilmStockJSON]
}

private struct FilmStockJSON: Decodable {
  let id: String
  let displayName: String
  let shortCode: String
  let category: String
  let process: String
  let isoRating: Int
  let datasheetRef: String
  let balanceLabel: String
  let description: String
  let isMonochrome: Bool
  let tungstenBalanced: Bool?
  let crystalType: String?
  let bleachedDyeCloud: Bool?
  let accentHex: String
  let halationThreshold: Float
  let halationIntensity: Float
  let halationSpreadFraction: Float
  let grainScale: Float
  let grainClumping: Float
  let shadowGrainSuppression: Float
  let dirCouplerStrength: Float?
  let mtfBlurSigma: Float?
  let negGamma: Float
  let paperGamma: Float
  let toeStrength: Float
  let shoulderStrength: Float
  let saturationBoost: Float
  let adjacencyStrength: Float
  let baseFloor: Float
  let spectralMatrix: [Float]
  let scannerMatrix: [Float]
  let channelToe: [Float]
  let channelGamma: [Float]
  let monochromeWeights: [Float]
  let monochromePaperTone: [Float]
  let shadowTintRgb: [Float]
  let highlightTintRgb: [Float]
}

struct FilmStock: Identifiable, Hashable {
  let id: String
  let name: String
  let shortCode: String
  let category: StockCategory
  let process: EmulsionProcess
  let iso: Int
  let datasheetRef: String
  let balanceLabel: String
  let description: String
  let isMono: Bool
  let tungstenBalanced: Bool
  let crystalType: CrystalType
  let bleachedDyeCloud: Bool
  let accentHex: UInt32

  // Datasheet-calibrated physical emulsion parameters loaded from shared/film_stocks.json
  let halThresh: Float
  let halInt: Float
  let halSpread: Float
  let grain: Float
  let clump: Float
  let shadowGrainSuppression: Float
  let dirCouplerStrength: Float
  let mtfBlurSigma: Float
  let negGamma: Float
  let paperGamma: Float
  let toe: Float
  let shoulder: Float
  let sat: Float
  let adj: Float
  let floor: Float
  let spec: [Float]
  let scan: [Float]
  let toeCh: [Float]
  let gamCh: [Float]
  let pan: [Float]
  let paper: [Float]
  let shadowTintRgb: [Float]
  let highlightTintRgb: [Float]

  var accentColor: Color {
    let r = Double((accentHex >> 16) & 0xFF) / 255.0
    let g = Double((accentHex >> 8) & 0xFF) / 255.0
    let b = Double(accentHex & 0xFF) / 255.0
    return Color(red: r, green: g, blue: b)
  }

  private static let loadedCatalog: (stocks: [FilmStock], defaultId: String) = {
    let url = locateCatalogURL()
    do {
      let data = try Data(contentsOf: url)
      let decoded = try JSONDecoder().decode(FilmCatalogJSON.self, from: data)
      let mapped = decoded.stocks.map { s -> FilmStock in
        let hexClean = s.accentHex.trimmingCharacters(in: CharacterSet(charactersIn: "#"))
        let hexVal = UInt32(hexClean, radix: 16) ?? 0xE87A45
        return FilmStock(
          id: s.id,
          name: s.displayName,
          shortCode: s.shortCode,
          category: StockCategory(catalogKey: s.category),
          process: EmulsionProcess(rawValue: s.process) ?? .c41Ra4Print,
          iso: s.isoRating,
          datasheetRef: s.datasheetRef,
          balanceLabel: s.balanceLabel,
          description: s.description,
          isMono: s.isMonochrome,
          tungstenBalanced: s.tungstenBalanced ?? false,
          crystalType: CrystalType(rawValue: s.crystalType ?? "") ?? .tabularTGrain,
          bleachedDyeCloud: s.bleachedDyeCloud ?? !s.isMonochrome,
          accentHex: hexVal,
          halThresh: s.halationThreshold,
          halInt: s.halationIntensity,
          halSpread: s.halationSpreadFraction,
          grain: s.grainScale,
          clump: s.grainClumping,
          shadowGrainSuppression: s.shadowGrainSuppression,
          dirCouplerStrength: s.dirCouplerStrength ?? 0.24,
          mtfBlurSigma: s.mtfBlurSigma ?? 0.45,
          negGamma: s.negGamma,
          paperGamma: s.paperGamma,
          toe: s.toeStrength,
          shoulder: s.shoulderStrength,
          sat: s.saturationBoost,
          adj: s.adjacencyStrength,
          floor: s.baseFloor,
          spec: s.spectralMatrix,
          scan: s.scannerMatrix,
          toeCh: s.channelToe,
          gamCh: s.channelGamma,
          pan: s.monochromeWeights,
          paper: s.monochromePaperTone,
          shadowTintRgb: s.shadowTintRgb,
          highlightTintRgb: s.highlightTintRgb
        )
      }
      precondition(!mapped.isEmpty, "film_stocks.json contains no stocks")
      return (mapped, decoded.macosDefaultStockId ?? decoded.defaultStockId)
    } catch {
      fatalError("HalideLab failed to decode film_stocks.json at \(url.path): \(error)")
    }
  }()

  private static func locateCatalogURL() -> URL {
    if let bundled = Bundle.main.url(forResource: "film_stocks", withExtension: "json") {
      return bundled
    }
    let fm = FileManager.default
    let cwd = URL(fileURLWithPath: fm.currentDirectoryPath)
    let candidates: [URL] = [
      cwd.appendingPathComponent("shared/film_stocks.json"),
      cwd.appendingPathComponent("../shared/film_stocks.json"),
      cwd.appendingPathComponent("../../shared/film_stocks.json"),
      Bundle.main.bundleURL.appendingPathComponent("Contents/Resources/film_stocks.json"),
      Bundle.main.bundleURL.deletingLastPathComponent().appendingPathComponent("shared/film_stocks.json"),
      Bundle.main.bundleURL.deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("shared/film_stocks.json"),
    ]
    for candidate in candidates {
      let std = candidate.standardizedFileURL
      if fm.fileExists(atPath: std.path) {
        return std
      }
    }
    fatalError("HalideLab could not locate shared/film_stocks.json in bundle or workspace.")
  }

  static var all: [FilmStock] { loadedCatalog.stocks }

  static var defaultStock: FilmStock {
    loadedCatalog.stocks.first(where: { $0.id == loadedCatalog.defaultId }) ?? loadedCatalog.stocks[0]
  }

  static func byId(_ id: String) -> FilmStock? {
    loadedCatalog.stocks.first(where: { $0.id == id })
  }
}

struct DevelopRecipe: Equatable {
  var stock: FilmStock = .defaultStock
  var exposureEv: Float = 0.0
  var pushPullStops: Float = 0.0
  var opticalFilter: OpticalFilter = .none
  var filmFormat: FilmFormat = .fullFrame35
  var crystalOverride: CrystalTypeOverride = .stockDefault
  var scanDensity: Float = 0.0
  var scanContrast: Float = 1.0
  var scanWarmth: Float = 0.0
  var scanTint: Float = 0.0
  var halationStrength: Float = 1.0
  var grainIntensity: Float = 1.0
}

struct SidecarRecipeJSON: Codable {
  let stockId: String
  let exposureEv: Float
  let pushPullStops: Float
  let opticalFilter: OpticalFilter
  let filmFormat: FilmFormat
  let crystalOverride: CrystalTypeOverride?
  let scanDensity: Float
  let scanContrast: Float
  let scanWarmth: Float
  let scanTint: Float
  let halationStrength: Float
  let grainIntensity: Float

  init(from recipe: DevelopRecipe) {
    self.stockId = recipe.stock.id
    self.exposureEv = recipe.exposureEv
    self.pushPullStops = recipe.pushPullStops
    self.opticalFilter = recipe.opticalFilter
    self.filmFormat = recipe.filmFormat
    self.crystalOverride = recipe.crystalOverride
    self.scanDensity = recipe.scanDensity
    self.scanContrast = recipe.scanContrast
    self.scanWarmth = recipe.scanWarmth
    self.scanTint = recipe.scanTint
    self.halationStrength = recipe.halationStrength
    self.grainIntensity = recipe.grainIntensity
  }

  func toRecipe() -> DevelopRecipe {
    DevelopRecipe(
      stock: FilmStock.byId(stockId) ?? .defaultStock,
      exposureEv: exposureEv,
      pushPullStops: pushPullStops,
      opticalFilter: opticalFilter,
      filmFormat: filmFormat,
      crystalOverride: crystalOverride ?? .stockDefault,
      scanDensity: scanDensity,
      scanContrast: scanContrast,
      scanWarmth: scanWarmth,
      scanTint: scanTint,
      halationStrength: halationStrength,
      grainIntensity: grainIntensity
    )
  }
}

struct LoadedNegative: Identifiable, Hashable {
  let id: UUID
  let url: URL
  let fileName: String
  let fileExtension: String
  var thumbnail: NSImage?
  var fullWidth: Int
  var fullHeight: Int
  var cameraModel: String?

  func hash(into hasher: inout Hasher) {
    hasher.combine(id)
  }

  static func == (lhs: LoadedNegative, rhs: LoadedNegative) -> Bool {
    lhs.id == rhs.id
  }
}
