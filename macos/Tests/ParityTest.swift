import Foundation

struct ParityRecipeJSON: Codable {
  let exposureEv: Float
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

struct GoldenParityFileJSON: Codable {
  let schemaVersion: Int
  let toleranceLinear: Float
  let maxSrgbByteDelta: Int
  let vectors: [ParityVectorJSON]
  let stocks: [ParityStockSuiteJSON]
}

private let defaultRecipe = ParityRecipeJSON(
  exposureEv: 0.0,
  scanDensity: 0.0,
  scanContrast: 1.0,
  scanWarmth: 0.0,
  scanTint: 0.0,
  grainIntensity: 1.0
)

private let canonicalVectors: [ParityVectorJSON] = [
  ParityVectorJSON(name: "deep_shadow", x: 11, y: 29, rawRgb: [0.005, 0.005, 0.006], recipe: defaultRecipe),
  ParityVectorJSON(name: "shadow_zone3", x: 43, y: 17, rawRgb: [0.04, 0.035, 0.045], recipe: defaultRecipe),
  ParityVectorJSON(name: "middle_gray_18", x: 100, y: 100, rawRgb: [0.18, 0.18, 0.18], recipe: defaultRecipe),
  ParityVectorJSON(name: "skin_warm", x: 211, y: 88, rawRgb: [0.42, 0.24, 0.15], recipe: defaultRecipe),
  ParityVectorJSON(name: "emerald_foliage", x: 64, y: 192, rawRgb: [0.10, 0.36, 0.12], recipe: defaultRecipe),
  ParityVectorJSON(name: "bright_sky", x: 305, y: 42, rawRgb: [0.32, 0.56, 0.92], recipe: defaultRecipe),
  ParityVectorJSON(name: "hdr_specular", x: 17, y: 513, rawRgb: [3.50, 2.80, 1.90], recipe: defaultRecipe),
  ParityVectorJSON(
    name: "pushed_graded",
    x: 77,
    y: 123,
    rawRgb: [0.22, 0.18, 0.14],
    recipe: ParityRecipeJSON(
      exposureEv: 0.65,
      scanDensity: -0.25,
      scanContrast: 1.18,
      scanWarmth: 0.35,
      scanTint: -0.20,
      grainIntensity: 1.25
    )
  ),
]

private func makeRecipe(stock: FilmStock, r: ParityRecipeJSON) -> DevelopRecipe {
  DevelopRecipe(
    stock: stock,
    exposureEv: r.exposureEv,
    scanDensity: r.scanDensity,
    scanContrast: r.scanContrast,
    scanWarmth: r.scanWarmth,
    scanTint: r.scanTint,
    halationStrength: 1.0,
    grainIntensity: r.grainIntensity
  )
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
          x: vec.x, y: vec.y,
          rawR: vec.rawRgb[0], rawG: vec.rawRgb[1], rawB: vec.rawRgb[2],
          recipe: recipe
        )
        let sr = Int(SilverHalideEngine.linToSrgbByte(r))
        let sg = Int(SilverHalideEngine.linToSrgbByte(g))
        let sb = Int(SilverHalideEngine.linToSrgbByte(b))
        cases.append(ParityExpectedJSON(
          vectorName: vec.name,
          linearRgb: [r, g, b],
          srgbBytes: [sr, sg, sb]
        ))
      }
      suites.append(ParityStockSuiteJSON(stockId: stock.id, cases: cases))
    }

    let payload = GoldenParityFileJSON(
      schemaVersion: 1,
      toleranceLinear: 1e-4,
      maxSrgbByteDelta: 0,
      vectors: canonicalVectors,
      stocks: suites
    )
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
    let data = try encoder.encode(payload)
    try data.write(to: url)
    print("Generated golden parity file at \(url.path) (\(stocks.count) stocks x \(canonicalVectors.count) vectors = \(stocks.count * canonicalVectors.count) cases)")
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

    var totalCases = 0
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
        let recipe = makeRecipe(stock: stock, r: vec.recipe)
        let (r, g, b) = SilverHalideEngine.developSinglePixelForParity(
          x: vec.x, y: vec.y,
          rawR: vec.rawRgb[0], rawG: vec.rawRgb[1], rawB: vec.rawRgb[2],
          recipe: recipe
        )
        let actualLin = [r, g, b]
        let actualSrgb = [
          Int(SilverHalideEngine.linToSrgbByte(r)),
          Int(SilverHalideEngine.linToSrgbByte(g)),
          Int(SilverHalideEngine.linToSrgbByte(b)),
        ]
        totalCases += 1
        for c in 0..<3 {
          let fDiff = abs(actualLin[c] - expected.linearRgb[c])
          let bDiff = abs(actualSrgb[c] - expected.srgbBytes[c])
          if fDiff > maxFloatDiff { maxFloatDiff = fDiff }
          if bDiff > maxByteDiff { maxByteDiff = bDiff }
          if fDiff > golden.toleranceLinear || bDiff > golden.maxSrgbByteDelta {
            fputs("FAIL [\(suite.stockId) / \(expected.vectorName) ch=\(c)]: actual=\(actualLin[c]) (sRGB \(actualSrgb[c])) vs expected=\(expected.linearRgb[c]) (sRGB \(expected.srgbBytes[c]))\n", stderr)
            failures += 1
          }
        }
      }
    }

    if failures > 0 {
      fputs("Swift Golden Parity FAILED with \(failures) channel mismatches.\n", stderr)
      exit(1)
    }
    print(String(format: "Swift Golden Parity PASSED: %d stocks x %d vectors (%d channels) | max linear delta = %.2e | max sRGB byte diff = %d",
                 golden.stocks.count, golden.vectors.count, totalCases * 3, maxFloatDiff, maxByteDiff))
  }
}
