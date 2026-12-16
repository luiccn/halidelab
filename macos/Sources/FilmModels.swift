import Foundation
import SwiftUI

enum StockCategory: String, CaseIterable, Identifiable {
  case cinema = "CINEMA · NO REMJET"
  case colorNeg = "COLOR NEGATIVE"
  case slideE6 = "SLIDE REVERSAL · E-6"
  case blackWhite = "BLACK & WHITE"
  var id: String { rawValue }
}

enum EmulsionProcess {
  case ecn2Print
  case c41Ra4Print
  case e6Slide
  case bwSilverPrint
}

enum MicroscopeChannel: String, CaseIterable, Identifiable {
  case composite = "Composite"
  case redCyan = "Red / Cyan"
  case greenMagenta = "Green / Mag"
  case blueYellow = "Blue / Yel"
  case rawLinear = "Linear RAW"
  var id: String { rawValue }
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
  let accentHex: UInt32

  // Datasheet-calibrated physical emulsion parameters
  let halThresh: Float
  let halInt: Float
  let halSpread: Float
  let grain: Float
  let clump: Float
  let shadowGrainSuppression: Float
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

  var accentColor: Color {
    let r = Double((accentHex >> 16) & 0xFF) / 255.0
    let g = Double((accentHex >> 8) & 0xFF) / 255.0
    let b = Double(accentHex & 0xFF) / 255.0
    return Color(red: r, green: g, blue: b)
  }

  static let all: [FilmStock] = [
    FilmStock(
      id: "LIMINAL_640T", name: "Liminal 640T", shortCode: "640T",
      category: .cinema, process: .ecn2Print, iso: 640,
      datasheetRef: "Vision3 500T H-1-5219 · RMS 9.5",
      balanceLabel: "3200K TUNGSTEN · NO REMJET",
      description: "Tungsten cinema color negative without remjet backing. Iconic crimson halation around specular highlights, DLT fine shadow grain, and cool teal shadows.",
      isMono: false, accentHex: 0xE87A45,
      halThresh: 0.72, halInt: 1.05, halSpread: 0.016,
      grain: 0.88, clump: 0.36, shadowGrainSuppression: 0.35,
      negGamma: 0.64, paperGamma: 1.92, toe: 0.22, shoulder: 1.08,
      sat: 1.08, adj: 0.26, floor: 0.0038,
      spec: [0.92, 0.08, 0.01,  0.03, 0.96, 0.05,  0.00, 0.06, 1.14],
      scan: [1.12, -0.07, -0.03,  -0.04, 1.06, -0.01,  -0.03, 0.05, 0.97],
      toeCh: [0.92, 1.00, 1.12], gamCh: [1.03, 1.00, 0.96],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "IMPOSSIBLE_640T", name: "Impossible 640T", shortCode: "IMP 640T",
      category: .cinema, process: .ecn2Print, iso: 640,
      datasheetRef: "Vision3 500T Pushed +1.5 · RMS 13",
      balanceLabel: "3200K PUSHED +1.5 · HIGH HALATION",
      description: "Pushed experimental tungsten cinema stock with heightened crimson-amber halation, punchier shadows, electric cyan highlights, and expressive grain.",
      isMono: false, accentHex: 0xE0485A,
      halThresh: 0.58, halInt: 1.48, halSpread: 0.022,
      grain: 1.24, clump: 0.54, shadowGrainSuppression: 0.15,
      negGamma: 0.72, paperGamma: 2.04, toe: 0.28, shoulder: 0.96,
      sat: 1.18, adj: 0.30, floor: 0.0030,
      spec: [0.95, 0.06, -0.02,  0.02, 0.94, 0.08,  -0.01, 0.08, 1.24],
      scan: [1.20, -0.11, -0.04,  -0.06, 1.08, 0.02,  -0.05, 0.08, 1.02],
      toeCh: [0.88, 1.00, 1.16], gamCh: [1.06, 1.00, 0.94],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "KODAK_PORTRA_400", name: "Kodak Portra 400", shortCode: "PORTRA 400",
      category: .colorNeg, process: .c41Ra4Print, iso: 400,
      datasheetRef: "Kodak E-4050 · PGI 46 · Endura RA-4",
      balanceLabel: "5500K DAYLIGHT · FINE T-GRAIN",
      description: "Calibrated from Kodak E-4050 onto Endura RA-4 paper. Ultra-fine T-grain, deep natural blacks, +4-stop pastel highlight latitude, and warm golden skin harmony.",
      isMono: false, accentHex: 0xE6B67A,
      halThresh: 1.40, halInt: 0.12, halSpread: 0.008,
      grain: 0.62, clump: 0.22, shadowGrainSuppression: 0.40,
      negGamma: 0.58, paperGamma: 2.06, toe: 0.20, shoulder: 1.28,
      sat: 0.96, adj: 0.20, floor: 0.0042,
      spec: [1.04, 0.05, -0.02,  0.02, 0.97, 0.03,  -0.01, 0.04, 0.94],
      scan: [1.05, 0.02, -0.02,  0.01, 0.99, 0.01,  -0.01, 0.04, 0.95],
      toeCh: [0.96, 1.00, 1.06], gamCh: [0.98, 1.00, 0.96],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "KODAK_GOLD_200", name: "Kodak Gold 200", shortCode: "GOLD 200",
      category: .colorNeg, process: .c41Ra4Print, iso: 200,
      datasheetRef: "Kodak E-7022 · PGI 44 · RA-4",
      balanceLabel: "5500K DAYLIGHT · WARM GOLDEN",
      description: "Sunlit consumer negative with rich honey-amber midtones, saturated warm reds and yellows, crisp RA-4 shadows, and nostalgic medium grain.",
      isMono: false, accentHex: 0xF2C14E,
      halThresh: 1.30, halInt: 0.16, halSpread: 0.009,
      grain: 0.78, clump: 0.36, shadowGrainSuppression: 0.22,
      negGamma: 0.64, paperGamma: 2.08, toe: 0.24, shoulder: 1.06,
      sat: 1.15, adj: 0.24, floor: 0.0036,
      spec: [1.08, 0.07, -0.04,  0.04, 0.98, -0.01,  -0.03, 0.03, 0.90],
      scan: [1.12, 0.02, -0.05,  0.02, 1.03, -0.03,  -0.04, 0.02, 0.94],
      toeCh: [0.90, 0.98, 1.14], gamCh: [1.04, 1.01, 0.93],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "FUJI_SUPERIA_400", name: "Fuji Superia 400", shortCode: "SUPERIA",
      category: .colorNeg, process: .c41Ra4Print, iso: 400,
      datasheetRef: "Fuji AF3-067E · 4th Color Layer",
      balanceLabel: "5500K DAYLIGHT · 4TH CYAN-GREEN",
      description: "Cult street negative featuring Fujifilm's 4th cyan-green layer—lush emerald foliage, cool-mint shadow depth, punchy reds, and lively medium grain.",
      isMono: false, accentHex: 0x4BB583,
      halThresh: 1.32, halInt: 0.14, halSpread: 0.009,
      grain: 0.84, clump: 0.38, shadowGrainSuppression: 0.20,
      negGamma: 0.66, paperGamma: 2.05, toe: 0.25, shoulder: 1.02,
      sat: 1.12, adj: 0.28, floor: 0.0034,
      spec: [1.02, -0.02, 0.03,  -0.02, 1.07, 0.04,  0.01, 0.04, 1.02],
      scan: [1.08, -0.04, 0.02,  -0.03, 1.09, -0.01,  0.01, 0.03, 1.01],
      toeCh: [1.06, 0.92, 1.04], gamCh: [1.01, 1.04, 0.98],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "FUJI_VELVIA_50", name: "Fujichrome Velvia 50", shortCode: "VELVIA 50",
      category: .slideE6, process: .e6Slide, iso: 50,
      datasheetRef: "Fuji AF3-096E · RMS 9 · 160 lp/mm",
      balanceLabel: "5500K E-6 SLIDE · HYPER CHROMA",
      description: "Iconic landscape reversal film calibrated from AF3-096E. Razor-fine RMS 9 micro-grain, punchy E-6 transmittance, velvety blacks, and jewel-toned emeralds.",
      isMono: false, accentHex: 0xD9539B,
      halThresh: 1.55, halInt: 0.09, halSpread: 0.007,
      grain: 0.45, clump: 0.16, shadowGrainSuppression: 0.45,
      negGamma: 1.32, paperGamma: 1.00, toe: 0.42, shoulder: 0.78,
      sat: 1.28, adj: 0.36, floor: 0.0020,
      spec: [1.14, -0.08, 0.05,  -0.06, 1.13, -0.02,  0.04, -0.05, 1.10],
      scan: [1.24, -0.14, 0.03,  -0.09, 1.20, -0.06,  0.02, -0.08, 1.16],
      toeCh: [0.98, 0.96, 1.04], gamCh: [1.05, 1.04, 1.02],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "KODAK_EKTACHROME_E100", name: "Ektachrome E100", shortCode: "E100",
      category: .slideE6, process: .e6Slide, iso: 100,
      datasheetRef: "Kodak E-4000 · RMS 8 · E-6 Slide",
      balanceLabel: "5500K E-6 SLIDE · CRISP NEUTRAL",
      description: "Modern daylight transparency film with virtually grainless RMS 8 detail, cool azure skies, clean neutral whites, and crisp cinematic slide contrast.",
      isMono: false, accentHex: 0x5FA8E6,
      halThresh: 1.55, halInt: 0.09, halSpread: 0.007,
      grain: 0.42, clump: 0.15, shadowGrainSuppression: 0.48,
      negGamma: 1.22, paperGamma: 1.00, toe: 0.34, shoulder: 0.86,
      sat: 1.18, adj: 0.32, floor: 0.0024,
      spec: [1.04, -0.02, 0.00,  -0.01, 1.02, 0.01,  0.00, 0.02, 1.08],
      scan: [1.10, -0.05, -0.01,  -0.02, 1.06, -0.02,  -0.02, 0.02, 1.09],
      toeCh: [1.02, 1.00, 0.96], gamCh: [1.01, 1.00, 1.04],
      pan: [0.3, 0.59, 0.11], paper: [1, 1, 1]
    ),
    FilmStock(
      id: "KODAK_TRIX_400", name: "Kodak Tri-X 400", shortCode: "TRI-X 400",
      category: .blackWhite, process: .bwSilverPrint, iso: 400,
      datasheetRef: "Kodak F-4017 · D-76 CI 0.56 · RMS 17",
      balanceLabel: "PANCHROMATIC · CUBIC GRAIN · GRADE 3",
      description: "Photojournalism legend calibrated from Kodak F-4017 (D-76 1:1). Gritty RMS 17 cubic grain, dramatic blacks, fierce Eberhard edge acutance, and warm fiber tone.",
      isMono: true, accentHex: 0xE3DAC9,
      halThresh: 1.20, halInt: 0.18, halSpread: 0.009,
      grain: 1.34, clump: 0.62, shadowGrainSuppression: 0.10,
      negGamma: 0.62, paperGamma: 2.22, toe: 0.34, shoulder: 0.90,
      sat: 0.0, adj: 0.56, floor: 0.0030,
      spec: [1,0,0, 0,1,0, 0,0,1], scan: [1,0,0, 0,1,0, 0,0,1],
      toeCh: [1, 1, 1], gamCh: [1, 1, 1],
      pan: [0.38, 0.51, 0.11], paper: [1.018, 1.000, 0.962]
    ),
    FilmStock(
      id: "ILFORD_HP5_400", name: "Ilford HP5 Plus", shortCode: "HP5+ 400",
      category: .blackWhite, process: .bwSilverPrint, iso: 400,
      datasheetRef: "Ilford HP5+ · ID-11 G-bar 0.62 · RMS 16",
      balanceLabel: "PANCHROMATIC · WIDE LATITUDE · BARYTA",
      description: "Classic British documentary silver film calibrated onto Grade 2 baryta paper—deep neutral blacks, open shadow curl detail, creamy midtones, and RMS 16 grain.",
      isMono: true, accentHex: 0xAEBAC6,
      halThresh: 1.30, halInt: 0.14, halSpread: 0.008,
      grain: 1.12, clump: 0.46, shadowGrainSuppression: 0.18,
      negGamma: 0.58, paperGamma: 1.98, toe: 0.20, shoulder: 1.16,
      sat: 0.0, adj: 0.36, floor: 0.0040,
      spec: [1,0,0, 0,1,0, 0,0,1], scan: [1,0,0, 0,1,0, 0,0,1],
      toeCh: [1, 1, 1], gamCh: [1, 1, 1],
      pan: [0.31, 0.56, 0.13], paper: [1.006, 1.000, 0.990]
    ),
    FilmStock(
      id: "TECHNOIR_BW", name: "Technoir BW", shortCode: "NOIR 800",
      category: .blackWhite, process: .bwSilverPrint, iso: 800,
      datasheetRef: "High-Speed Cinema B&W · RMS 15 · Selenium",
      balanceLabel: "ISO 800 CINEMA · SELENIUM SILVER",
      description: "High-speed panchromatic cinema monochrome with tabular silver halide crystals, obsidian noir shadows, subtle specular bloom, and selenium-cooled highlights.",
      isMono: true, accentHex: 0x8FA7BD,
      halThresh: 0.80, halInt: 0.40, halSpread: 0.011,
      grain: 1.20, clump: 0.50, shadowGrainSuppression: 0.15,
      negGamma: 0.64, paperGamma: 2.12, toe: 0.28, shoulder: 0.94,
      sat: 0.0, adj: 0.48, floor: 0.0028,
      spec: [1,0,0, 0,1,0, 0,0,1], scan: [1,0,0, 0,1,0, 0,0,1],
      toeCh: [1, 1, 1], gamCh: [1, 1, 1],
      pan: [0.28, 0.56, 0.16], paper: [0.968, 0.994, 1.038]
    ),
  ]

  static let defaultStock: FilmStock = all.first(where: { $0.id == "KODAK_PORTRA_400" })!
}

struct DevelopRecipe: Equatable {
  var stock: FilmStock = .defaultStock
  var exposureEv: Float = 0.0
  var scanDensity: Float = 0.0
  var scanContrast: Float = 1.0
  var scanWarmth: Float = 0.0
  var scanTint: Float = 0.0
  var halationStrength: Float = 1.0
  var grainIntensity: Float = 1.0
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
