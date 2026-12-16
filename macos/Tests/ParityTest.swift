import Foundation

struct ParityRecipeJSON: Codable {
  let exposureEv: Float
  let pushPullStops: Float
  let opticalFilter: OpticalFilter
  let filmFormat: FilmFormat
  let crystalOverride: CrystalTypeOverride?
  let scanDensity: Float
  let scanContrast: Float
  let scanWarmth: Float
  let scanTint: Float
  let grainIntensity: Float
}

struct ParityVectorJSON: Codable {
  let name: String
  let x: Int
  let y: Int
  let frameW: Int
  let frameH: Int
  let rawRgb: [Float]
  let recipe: ParityRecipeJSON
}

struct ParityExpectedJSON: Codable {
  let vectorName: String
  let linearRgb: [Float]
  let srgbBytes: [Int]
}

struct ParityStockSuiteJSON: Codable {
  let stockId: String
  let cases: [ParityExpectedJSON]
}

struct FullFrameParityCaseJSON: Codable {
  let name: String
  let stockId: String
  let recipe: ParityRecipeJSON
  let expectedLinearRgb: [Float]
  let expectedSrgbBytes: [Int]
}

struct FullFrameParitySuiteJSON: Codable {
  let width: Int
  let height: Int
  let rawRgb: [Float]
  let cases: [FullFrameParityCaseJSON]
}

struct GoldenParityFileJSON: Codable {
  let schemaVersion: Int
  let toleranceLinear: Float
  let maxSrgbByteDelta: Int
  let vectors: [ParityVectorJSON]
  let stocks: [ParityStockSuiteJSON]
  let fullFrame: FullFrameParitySuiteJSON
}

private let defaultRecipe = ParityRecipeJSON(
  exposureEv: 0.0,
  pushPullStops: 0.0,
  opticalFilter: .none,
  filmFormat: .fullFrame35,
  crystalOverride: .stockDefault,
  scanDensity: 0.0,
  scanContrast: 1.0,
  scanWarmth: 0.0,
  scanTint: 0.0,
  grainIntensity: 1.0
)

private let canonicalVectors: [ParityVectorJSON] = [
  ParityVectorJSON(name: "deep_shadow", x: 11, y: 29, frameW: 2400, frameH: 1600, rawRgb: [0.005, 0.005, 0.006], recipe: defaultRecipe),
  ParityVectorJSON(name: "shadow_zone3", x: 43, y: 17, frameW: 2400, frameH: 1600, rawRgb: [0.04, 0.035, 0.045], recipe: defaultRecipe),
  ParityVectorJSON(name: "middle_gray_18", x: 100, y: 100, frameW: 2400, frameH: 1600, rawRgb: [0.18, 0.18, 0.18], recipe: defaultRecipe),
  ParityVectorJSON(name: "skin_warm", x: 211, y: 88, frameW: 2400, frameH: 1600, rawRgb: [0.42, 0.24, 0.15], recipe: defaultRecipe),
  ParityVectorJSON(name: "emerald_foliage", x: 64, y: 192, frameW: 2400, frameH: 1600, rawRgb: [0.10, 0.36, 0.12], recipe: defaultRecipe),
  ParityVectorJSON(name: "bright_sky", x: 305, y: 42, frameW: 2400, frameH: 1600, rawRgb: [0.32, 0.56, 0.92], recipe: defaultRecipe),
  ParityVectorJSON(name: "hdr_specular", x: 17, y: 513, frameW: 2400, frameH: 1600, rawRgb: [3.50, 2.80, 1.90], recipe: defaultRecipe),
  ParityVectorJSON(
    name: "pushed_2_stops",
    x: 77, y: 123, frameW: 1560, frameH: 1040,
    rawRgb: [0.14, 0.11, 0.09],
    recipe: ParityRecipeJSON(
      exposureEv: 0.25, pushPullStops: 2.0, opticalFilter: .none, filmFormat: .halfFrame, crystalOverride: .cubicClassic,
      scanDensity: -0.15, scanContrast: 1.12, scanWarmth: 0.25, scanTint: -0.15, grainIntensity: 1.15
    )
  ),
  ParityVectorJSON(
    name: "filter_85b_medium_format",
    x: 185, y: 241, frameW: 6240, frameH: 4160,
    rawRgb: [0.26, 0.28, 0.34],
    recipe: ParityRecipeJSON(
      exposureEv: 0.0, pushPullStops: -0.5, opticalFilter: .warm85B, filmFormat: .mediumFormat67, crystalOverride: .tabularTGrain,
      scanDensity: 0.1, scanContrast: 1.0, scanWarmth: 0.0, scanTint: 0.0, grainIntensity: 1.0
    )
  ),
  ParityVectorJSON(
    name: "filter_red25_dramatic",
    x: 52, y: 99, frameW: 1560, frameH: 1040,
    rawRgb: [0.30, 0.22, 0.45],
    recipe: ParityRecipeJSON(
      exposureEv: 0.4, pushPullStops: 1.0, opticalFilter: .red25, filmFormat: .fullFrame35, crystalOverride: .coreShellDelta,
      scanDensity: 0.0, scanContrast: 1.08, scanWarmth: 0.0, scanTint: 0.0, grainIntensity: 1.0
    )
  ),
]

private func makeRecipe(stock: FilmStock, r: ParityRecipeJSON) -> DevelopRecipe {
  DevelopRecipe(
    stock: stock,
    exposureEv: r.exposureEv,
    pushPullStops: r.pushPullStops,
    opticalFilter: r.opticalFilter,
    filmFormat: r.filmFormat,
    crystalOverride: r.crystalOverride ?? .stockDefault,
    scanDensity: r.scanDensity,
    scanContrast: r.scanContrast,
    scanWarmth: r.scanWarmth,
    scanTint: r.scanTint,
    halationStrength: 1.0,
    grainIntensity: r.grainIntensity
  )
}

/// Deterministic 16x16 synthetic HDR frame with dark shadow region, midtone gradient, vivid swatches, and 4.0x specular lamp
private func buildSyntheticHdrFrame(w: Int, h: Int) -> [Float] {
  var rgb = [Float](repeating: 0, count: w * h * 3)
  for y in 0..<h {
    for x in 0..<w {
      let u = Float(x) / Float(max(1, w - 1))
      let v = Float(y) / Float(max(1, h - 1))
      var r = 0.02 + u * 0.42
      var g = 0.03 + (1.0 - v) * 0.36
      var b = 0.04 + (u * v) * 0.65
      // Bright HDR streetlamp at (11, 5) to trigger 3-pass halation + gelatin MTF + Eberhard edge
      let dx = Float(x - 11), dy = Float(y - 5)
      if dx * dx + dy * dy <= 2.2 {
        r = 4.2; g = 2.9; b = 1.4
      }
      let idx = (y * w + x) * 3
      rgb[idx] = r; rgb[idx + 1] = g; rgb[idx + 2] = b
    }
  }
  return rgb
}

@main
struct ParityTestRunner {
  static func main() throws {
    let args = CommandLine.arguments
    if args.count >= 3 && args[1] == "--generate" {
      let outPath = args[2]
      try generateGolden(to: URL(fileURLWithPath: outPath))
      return
    }
    let goldenPath = args.count >= 2 ? args[1] : "shared/golden_parity.json"
    try verifyGolden(at: URL(fileURLWithPath: goldenPath))
  }

  static func generateGolden(to url: URL) throws {
    let stocks = FilmStock.all
    var suites: [ParityStockSuiteJSON] = []
    for stock in stocks {
      var cases: [ParityExpectedJSON] = []
      for vec in canonicalVectors {
        let recipe = makeRecipe(stock: stock, r: vec.recipe)
        let (r, g, b) = SilverHalideEngine.developSinglePixelForParity(
          x: vec.x, y: vec.y, frameW: vec.frameW, frameH: vec.frameH,
          rawR: vec.rawRgb[0], rawG: vec.rawRgb[1], rawB: vec.rawRgb[2],
          recipe: recipe
        )
        cases.append(ParityExpectedJSON(
          vectorName: vec.name,
          linearRgb: [r, g, b],
          srgbBytes: [
            Int(SilverHalideEngine.linToSrgbByte(r)),
            Int(SilverHalideEngine.linToSrgbByte(g)),
            Int(SilverHalideEngine.linToSrgbByte(b)),
          ]
        ))
      }
      suites.append(ParityStockSuiteJSON(stockId: stock.id, cases: cases))
    }

    let fw = 16, fh = 16
    let hdrRaw = buildSyntheticHdrFrame(w: fw, h: fh)
    let fullSpecs: [(String, String, ParityRecipeJSON)] = [
      ("cinema_halation_85b", "LIMINAL_640T", ParityRecipeJSON(exposureEv: 0, pushPullStops: 0, opticalFilter: .warm85B, filmFormat: .fullFrame35, crystalOverride: .tabularTGrain, scanDensity: 0, scanContrast: 1.0, scanWarmth: 0, scanTint: 0, grainIntensity: 1.0)),
      ("portra_medium_format", "KODAK_PORTRA_400", ParityRecipeJSON(exposureEv: 0.2, pushPullStops: 0, opticalFilter: .none, filmFormat: .mediumFormat67, crystalOverride: .stockDefault, scanDensity: 0, scanContrast: 1.0, scanWarmth: 0, scanTint: 0, grainIntensity: 1.0)),
      ("velvia_e6_dir", "FUJI_VELVIA_50", defaultRecipe),
      ("trix_red25_push2", "KODAK_TRIX_400", ParityRecipeJSON(exposureEv: 0, pushPullStops: 2.0, opticalFilter: .red25, filmFormat: .halfFrame, crystalOverride: .cubicClassic, scanDensity: 0, scanContrast: 1.05, scanWarmth: 0, scanTint: 0, grainIntensity: 1.0)),
      ("delta3200_coreshell", "ILFORD_DELTA_3200", ParityRecipeJSON(exposureEv: 0, pushPullStops: 0.5, opticalFilter: .none, filmFormat: .fullFrame35, crystalOverride: .coreShellDelta, scanDensity: 0, scanContrast: 1.0, scanWarmth: 0, scanTint: 0, grainIntensity: 1.0)),
    ]

    var fullCases: [FullFrameParityCaseJSON] = []
    for (name, stockId, rJson) in fullSpecs {
      let stock = FilmStock.byId(stockId)!
      let outRgb = SilverHalideEngine.developFrameForParity(w: fw, h: fh, rawRgb: hdrRaw, recipe: makeRecipe(stock: stock, r: rJson))
      let outSrgb = outRgb.map { Int(SilverHalideEngine.linToSrgbByte($0)) }
      fullCases.append(FullFrameParityCaseJSON(
        name: name, stockId: stockId, recipe: rJson,
        expectedLinearRgb: outRgb, expectedSrgbBytes: outSrgb
      ))
    }

    let payload = GoldenParityFileJSON(
      schemaVersion: 2,
      toleranceLinear: 1e-4,
      maxSrgbByteDelta: 0,
      vectors: canonicalVectors,
      stocks: suites,
      fullFrame: FullFrameParitySuiteJSON(width: fw, height: fh, rawRgb: hdrRaw, cases: fullCases)
    )
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
    let data = try encoder.encode(payload)
    try data.write(to: url)
    print("Generated golden parity v2 at \(url.path) (\(stocks.count) stocks x \(canonicalVectors.count) pixel vectors + \(fullCases.count) full \(fw)x\(fh) HDR frames)")
  }

  static func verifyGolden(at url: URL) throws {
    let data = try Data(contentsOf: url)
    let golden = try JSONDecoder().decode(GoldenParityFileJSON.self, from: data)
    let vectorMap = Dictionary(uniqueKeysWithValues: golden.vectors.map { ($0.name, $0) })

    let catalogIds = FilmStock.all.map { $0.id }
    let goldenIds = golden.stocks.map { $0.stockId }
    guard catalogIds == goldenIds else {
      fputs("ERROR: Stock ID list mismatch! Catalog=\(catalogIds) vs Golden=\(goldenIds)\n", stderr)
      exit(1)
    }

    var totalPixelChannels = 0
    var maxFloatDiff: Float = 0
    var maxByteDiff = 0
    var failures = 0

    for suite in golden.stocks {
      guard let stock = FilmStock.byId(suite.stockId) else {
        fputs("ERROR: Missing stock \(suite.stockId) in Swift catalog\n", stderr)
        exit(1)
      }
      for expected in suite.cases {
        guard let vec = vectorMap[expected.vectorName] else {
          fputs("ERROR: Missing vector \(expected.vectorName)\n", stderr)
          exit(1)
        }
        let (r, g, b) = SilverHalideEngine.developSinglePixelForParity(
          x: vec.x, y: vec.y, frameW: vec.frameW, frameH: vec.frameH,
          rawR: vec.rawRgb[0], rawG: vec.rawRgb[1], rawB: vec.rawRgb[2],
          recipe: makeRecipe(stock: stock, r: vec.recipe)
        )
        let actualLin = [r, g, b]
        let actualSrgb = [
          Int(SilverHalideEngine.linToSrgbByte(r)),
          Int(SilverHalideEngine.linToSrgbByte(g)),
          Int(SilverHalideEngine.linToSrgbByte(b)),
        ]
        for c in 0..<3 {
          totalPixelChannels += 1
          let fDiff = abs(actualLin[c] - expected.linearRgb[c])
          let bDiff = abs(actualSrgb[c] - expected.srgbBytes[c])
          maxFloatDiff = max(maxFloatDiff, fDiff)
          maxByteDiff = max(maxByteDiff, bDiff)
          if fDiff > golden.toleranceLinear || bDiff > golden.maxSrgbByteDelta {
            fputs("FAIL pixel [\(suite.stockId)/\(expected.vectorName) ch=\(c)]\n", stderr)
            failures += 1
          }
        }
      }
    }

    // Full-frame end-to-end verification (CPU + Metal GPU when available)
    var totalFrameChannels = 0
    var maxMetalDiff: Float = 0
    var maxMetalByteDiff = 0
    var metalTested = false
    let ff = golden.fullFrame
    for fc in ff.cases {
      let stock = FilmStock.byId(fc.stockId)!
      let recipe = makeRecipe(stock: stock, r: fc.recipe)
      let actual = SilverHalideEngine.developFrameForParity(w: ff.width, h: ff.height, rawRgb: ff.rawRgb, recipe: recipe)
      for i in 0..<actual.count {
        totalFrameChannels += 1
        let fDiff = abs(actual[i] - fc.expectedLinearRgb[i])
        let bDiff = abs(Int(SilverHalideEngine.linToSrgbByte(actual[i])) - fc.expectedSrgbBytes[i])
        maxFloatDiff = max(maxFloatDiff, fDiff)
        maxByteDiff = max(maxByteDiff, bDiff)
        if fDiff > golden.toleranceLinear || bDiff > golden.maxSrgbByteDelta {
          fputs("FAIL CPU frame [\(fc.name) idx=\(i)]: \(actual[i]) vs \(fc.expectedLinearRgb[i])\n", stderr)
          failures += 1
        }
      }

      if MetalHalideEngine.shared.isAvailable {
        metalTested = true
        let buf = LinearBuffer(width: ff.width, height: ff.height, rgb: ff.rawRgb, fullWidth: ff.width, fullHeight: ff.height, cameraModel: nil, safeExifMetadata: nil)
        let gpuOut = MetalHalideEngine.shared.develop(buffer: buf, recipe: recipe, showClippingOverlay: false).linearScanned.rgb
        for i in 0..<gpuOut.count {
          let fDiff = abs(gpuOut[i] - fc.expectedLinearRgb[i])
          let bDiff = abs(Int(SilverHalideEngine.linToSrgbByte(gpuOut[i])) - fc.expectedSrgbBytes[i])
          maxMetalDiff = max(maxMetalDiff, fDiff)
          maxMetalByteDiff = max(maxMetalByteDiff, bDiff)
          if fDiff > 5e-4 || bDiff > 1 {
            fputs("FAIL Metal GPU frame [\(fc.name) idx=\(i)]: gpu=\(gpuOut[i]) vs cpu=\(fc.expectedLinearRgb[i])\n", stderr)
            failures += 1
          }
        }
      }
    }

    if failures > 0 {
      fputs("Swift Golden Parity FAILED with \(failures) mismatches.\n", stderr)
      exit(1)
    }
    let metalNote = metalTested
      ? String(format: " | Metal GPU max delta = %.2e (sRGB diff = %d)", maxMetalDiff, maxMetalByteDiff)
      : " | Metal GPU skipped (no GPU in environment)"
    print(String(format: "Swift Golden Parity PASSED: %d stocks x %d vectors (%d ch) + %d full %dx%d HDR frames (%d ch) | CPU max delta = %.2e (sRGB diff = %d)%@",
                 golden.stocks.count, golden.vectors.count, totalPixelChannels,
                 ff.cases.count, ff.width, ff.height, totalFrameChannels, maxFloatDiff, maxByteDiff, metalNote))
  }
}
