import Foundation
import AppKit
import CoreImage
import CoreGraphics
import ImageIO
import UniformTypeIdentifiers

struct LinearBuffer {
  let width: Int
  let height: Int
  let rgb: [Float] // interleaved 32-bit IEEE 754 float RGB
  let fullWidth: Int
  let fullHeight: Int
  let cameraModel: String?
}

struct DevelopedOutput {
  let cgImage: CGImage
  let linearScanned: LinearBuffer
  let elapsedMs: Int
}

struct MicroscopeTelemetry {
  let zoneLabel: String
  let densityPercent: Int
  let meanGrainMicrons: Float
  let halationEnergy: Float
}

struct MicroscopePatch {
  let cgImage: CGImage
  let telemetry: MicroscopeTelemetry
}

enum RawDecoder {
  static let supportedExtensions: Set<String> = [
    "raf", "dng", "arw", "cr2", "cr3", "nef", "orf", "rw2", "pef", "jpg", "jpeg", "png", "tif", "tiff", "heic"
  ]

  /// Decodes Fujifilm .RAF (and DNG/ARW/CR3/NEF/JPG) into a scene-referred 32-bit linear float RGB buffer.
  /// Pass `targetLongEdge = 0` for full native sensor resolution (e.g. 26MP X-T4 / 40MP X-T5).
  static func decode(url: URL, targetLongEdge: Int = 1500) throws -> LinearBuffer {
    let ext = url.pathExtension.lowercased()
    let rawExtensions: Set<String> = ["raf", "dng", "arw", "cr2", "cr3", "nef", "orf", "rw2", "pef"]
    let linearCS = CGColorSpace(name: CGColorSpace.linearSRGB)!
    let ciCtx = CIContext(options: [
      .workingColorSpace: linearCS,
      .outputColorSpace: linearCS,
      .highQualityDownsample: true,
    ])

    var cameraModel: String? = nil
    if let imgSrc = CGImageSourceCreateWithURL(url as CFURL, nil),
       let props = CGImageSourceCopyPropertiesAtIndex(imgSrc, 0, nil) as? [CFString: Any],
       let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any] {
      let make = tiff[kCGImagePropertyTIFFMake] as? String
      let model = tiff[kCGImagePropertyTIFFModel] as? String
      cameraModel = [make, model].compactMap { $0?.trimmingCharacters(in: .whitespaces) }.joined(separator: " ")
    }

    let ciImage: CIImage
    var nativeW = 0
    var nativeH = 0

    if rawExtensions.contains(ext), let rawFilter = CIRAWFilter(imageURL: url) {
      let fullExtent = rawFilter.outputImage?.extent.integral ?? .zero
      nativeW = Int(fullExtent.width)
      nativeH = Int(fullExtent.height)

      rawFilter.boostAmount = 0.15
      rawFilter.boostShadowAmount = 0.0
      rawFilter.localToneMapAmount = 0.0

      if targetLongEdge > 0 && max(nativeW, nativeH) > targetLongEdge {
        let scale = Float(targetLongEdge) / Float(max(nativeW, nativeH))
        rawFilter.scaleFactor = max(0.08, min(1.0, scale))
      } else {
        rawFilter.scaleFactor = 1.0
      }

      guard let out = rawFilter.outputImage else {
        throw NSError(domain: "HalideLab", code: 101, userInfo: [NSLocalizedDescriptionKey: "CoreImage RAW decoder returned empty image"])
      }
      ciImage = out
    } else {
      guard let base = CIImage(contentsOf: url, options: [.applyOrientationProperty: true]) else {
        throw NSError(domain: "HalideLab", code: 102, userInfo: [NSLocalizedDescriptionKey: "Unable to open image \(url.lastPathComponent)"])
      }
      nativeW = Int(base.extent.width)
      nativeH = Int(base.extent.height)
      if targetLongEdge > 0 && max(nativeW, nativeH) > targetLongEdge {
        let scale = CGFloat(targetLongEdge) / CGFloat(max(nativeW, nativeH))
        ciImage = base.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
      } else {
        ciImage = base
      }
    }

    let extent = ciImage.extent.integral
    let w = max(1, Int(extent.width))
    let h = max(1, Int(extent.height))
    var rgbaF = [Float](repeating: 0, count: w * h * 4)
    ciCtx.render(
      ciImage,
      toBitmap: &rgbaF,
      rowBytes: w * 4 * MemoryLayout<Float>.size,
      bounds: extent,
      format: .RGBAf,
      colorSpace: linearCS
    )

    var rgb = [Float](repeating: 0, count: w * h * 3)
    var sumLuma: Double = 0
    for i in 0..<(w * h) {
      let r = max(0, rgbaF[i * 4])
      let g = max(0, rgbaF[i * 4 + 1])
      let b = max(0, rgbaF[i * 4 + 2])
      rgb[i * 3] = r
      rgb[i * 3 + 1] = g
      rgb[i * 3 + 2] = b
      sumLuma += Double(0.2126 * r + 0.7152 * g + 0.0722 * b)
    }

    let meanLuma = Float(sumLuma / Double(max(1, w * h)))
    if meanLuma > 0.002 && meanLuma < 0.45 {
      let gain = min(3.2, max(0.7, 0.22 / meanLuma))
      if abs(gain - 1.0) > 0.02 {
        for i in 0..<rgb.count { rgb[i] *= gain }
      }
    }

    return LinearBuffer(
      width: w, height: h, rgb: rgb,
      fullWidth: nativeW > 0 ? nativeW : w,
      fullHeight: nativeH > 0 ? nativeH : h,
      cameraModel: cameraModel
    )
  }

  static func makeDisplayCGImage(from buffer: LinearBuffer) -> CGImage {
    let w = buffer.width, h = buffer.height
    var rgba = [UInt8](repeating: 255, count: w * h * 4)
    let src = buffer.rgb
    for i in 0..<(w * h) {
      let r = src[i * 3]
      let g = src[i * 3 + 1]
      let b = src[i * 3 + 2]
      rgba[i * 4]     = SilverHalideEngine.linToSrgbByte(r / (1.0 + r * 0.22))
      rgba[i * 4 + 1] = SilverHalideEngine.linToSrgbByte(g / (1.0 + g * 0.22))
      rgba[i * 4 + 2] = SilverHalideEngine.linToSrgbByte(b / (1.0 + b * 0.22))
    }
    return SilverHalideEngine.makeCGImage(rgba: rgba, w: w, h: h)
  }
}

enum SilverHalideEngine {

  static func develop(buffer: LinearBuffer, recipe: DevelopRecipe) -> DevelopedOutput {
    let t0 = CFAbsoluteTimeGetCurrent()
    let w = buffer.width
    let h = buffer.height
    let stock = recipe.stock
    let evGain = powf(2.0, recipe.exposureEv)
    let sm = stock.spec

    // Stage 1: Optical Exposure & Spectral Sensitivity Matrix
    var exposed = [Float](repeating: 0, count: w * h * 3)
    exposed.withUnsafeMutableBufferPointer { dst in
      buffer.rgb.withUnsafeBufferPointer { src in
        DispatchQueue.concurrentPerform(iterations: h) { y in
          var idx = y * w * 3
          let end = idx + w * 3
          while idx < end {
            let r = max(0, src[idx] * evGain)
            let g = max(0, src[idx + 1] * evGain)
            let b = max(0, src[idx + 2] * evGain)
            dst[idx]     = max(0, sm[0]*r + sm[1]*g + sm[2]*b)
            dst[idx + 1] = max(0, sm[3]*r + sm[4]*g + sm[5]*b)
            dst[idx + 2] = max(0, sm[6]*r + sm[7]*g + sm[8]*b)
            idx += 3
          }
        }
      }
    }

    // Stage 2: Remjet-Less Optical Halation Backscatter
    let halAmt = stock.halInt * recipe.halationStrength
    if halAmt > 0.01 {
      let hw = max(16, w / 2), hh = max(16, h / 2)
      var exc = [Float](repeating: 0, count: hw * hh)
      for hy in 0..<hh {
        let sy = min(h - 1, hy * 2)
        let row = sy * w * 3
        for hx in 0..<hw {
          let sx = min(w - 1, hx * 2)
          let idx = row + sx * 3
          let en = 0.42 * exposed[idx] + 0.44 * exposed[idx + 1] + 0.14 * exposed[idx + 2]
          let ov = max(0, en - stock.halThresh)
          exc[hy * hw + hx] = ov > 0 ? ov / (1.0 + ov * 0.28) : 0
        }
      }
      let diag = sqrtf(Float(hw * hw + hh * hh))
      let rCore = min(40, max(2, Int((diag * stock.halSpread * 0.38).rounded())))
      let rWide = min(110, max(5, Int((diag * stock.halSpread * 1.45).rounded())))
      let coreHalo = boxBlur(boxBlur(exc, w: hw, h: hh, radius: rCore), w: hw, h: hh, radius: max(1, Int(Float(rCore) * 0.72)))
      let wideHalo = boxBlur(boxBlur(exc, w: hw, h: hh, radius: rWide), w: hw, h: hh, radius: max(1, Int(Float(rWide) * 0.72)))

      exposed.withUnsafeMutableBufferPointer { dst in
        DispatchQueue.concurrentPerform(iterations: h) { y in
          let fy = min(Float(hh - 1), Float(y) * 0.5)
          let y0 = Int(fy), y1 = min(hh - 1, y0 + 1), ty = fy - Float(y0)
          for x in 0..<w {
            let fx = min(Float(hw - 1), Float(x) * 0.5)
            let x0 = Int(fx), x1 = min(hw - 1, x0 + 1), tx = fx - Float(x0)
            let cVal = (coreHalo[y0*hw+x0]*(1-tx) + coreHalo[y0*hw+x1]*tx)*(1-ty) + (coreHalo[y1*hw+x0]*(1-tx) + coreHalo[y1*hw+x1]*tx)*ty
            let wVal = (wideHalo[y0*hw+x0]*(1-tx) + wideHalo[y0*hw+x1]*tx)*(1-ty) + (wideHalo[y1*hw+x0]*(1-tx) + wideHalo[y1*hw+x1]*tx)*ty
            let sc = (cVal * 0.72 + wVal * 0.58) * halAmt
            let idx = (y * w + x) * 3
            if stock.isMono {
              dst[idx] += sc * 0.35; dst[idx + 1] += sc * 0.35; dst[idx + 2] += sc * 0.35
            } else {
              dst[idx] += sc * 1.45; dst[idx + 1] += sc * 0.26; dst[idx + 2] += sc * 0.04
            }
          }
        }
      }
    }

    // Eberhard local luminance map
    var lumaMap = [Float](repeating: 0, count: w * h)
    for i in 0..<(w * h) {
      lumaMap[i] = 0.25 * exposed[i*3] + 0.62 * exposed[i*3+1] + 0.13 * exposed[i*3+2]
    }
    let localAvg = boxBlur(lumaMap, w: w, h: h, radius: max(1, min(w, h) / 360))

    // Stage 3 & 4: Multi-population AgX crystals + Negative H&D x RA-4 / E-6 + Virtual Scanner
    let grainAmt = stock.grain * recipe.grainIntensity
    let densityGain = powf(2.0, recipe.scanDensity * 0.84)
    let contrastPow = recipe.scanContrast
    let warmthR = 1.0 + recipe.scanWarmth * 0.16
    let warmthB = 1.0 - recipe.scanWarmth * 0.16
    let tintG = 1.0 - recipe.scanTint * 0.12

    var scannedRgb = [Float](repeating: 0, count: w * h * 3)
    var outRgba = [UInt8](repeating: 255, count: w * h * 4)

    scannedRgb.withUnsafeMutableBufferPointer { scanDst in
      outRgba.withUnsafeMutableBufferPointer { rgbaDst in
        DispatchQueue.concurrentPerform(iterations: h) { y in
          let row = y * w
          for x in 0..<w {
            let p = row + x
            let idx = p * 3
            let eR = exposed[idx], eG = exposed[idx + 1], eB = exposed[idx + 2]
            let diff = max(-0.45, min(0.45, lumaMap[p] - localAvg[p]))
            let adjBoost = 1.0 + diff * stock.adj

            var dR: Float, dG: Float, dB: Float
            if stock.isMono {
              let panE = max(1e-5, (stock.pan[0]*eR + stock.pan[1]*eG + stock.pan[2]*eB) * adjBoost)
              let gr = simCrystalNoise(x, y, 0, panE, grainAmt, stock.clump, stock.shadowGrainSuppression)
              let dev = developCurve(panE * (1.0 + gr), stock, 1.0, 1.0)
              let toned = applyScannerGrade(dev, densityGain, contrastPow, stock.floor)
              dR = min(1.25, max(0, toned * stock.paper[0] * warmthR))
              dG = min(1.25, max(0, toned * stock.paper[1] * tintG))
              dB = min(1.25, max(0, toned * stock.paper[2] * warmthB))
            } else {
              let adjR = max(1e-5, eR * adjBoost)
              let adjG = max(1e-5, eG * adjBoost)
              let adjB = max(1e-5, eB * adjBoost)
              let sh = simCrystalNoise(x, y, 17, (adjR + adjG + adjB) * 0.333, grainAmt * 0.55, stock.clump, stock.shadowGrainSuppression)
              let gR = sh + simCrystalNoise(x, y, 1, adjR, grainAmt * 0.62, stock.clump, stock.shadowGrainSuppression)
              let gG = sh + simCrystalNoise(x, y, 2, adjG, grainAmt * 0.52, stock.clump, stock.shadowGrainSuppression)
              let gB = sh + simCrystalNoise(x, y, 3, adjB, grainAmt * 0.72, stock.clump, stock.shadowGrainSuppression)

              let hR = developCurve(adjR * (1.0 + gR), stock, stock.toeCh[0], stock.gamCh[0])
              let hG = developCurve(adjG * (1.0 + gG), stock, stock.toeCh[1], stock.gamCh[1])
              let hB = developCurve(adjB * (1.0 + gB), stock, stock.toeCh[2], stock.gamCh[2])

              let sc = stock.scan
              var mR = max(0, sc[0]*hR + sc[1]*hG + sc[2]*hB)
              var mG = max(0, sc[3]*hR + sc[4]*hG + sc[5]*hB)
              var mB = max(0, sc[6]*hR + sc[7]*hG + sc[8]*hB)

              let lm = 0.2126*mR + 0.7152*mG + 0.0722*mB
              mR = max(0, lm + (mR - lm) * stock.sat)
              mG = max(0, lm + (mG - lm) * stock.sat)
              mB = max(0, lm + (mB - lm) * stock.sat)

              let bR = applyScannerGrade(mR, densityGain, contrastPow, stock.floor) * warmthR
              let bG = applyScannerGrade(mG, densityGain, contrastPow, stock.floor) * tintG
              let bB = applyScannerGrade(mB, densityGain, contrastPow, stock.floor) * warmthB

              let (fR, fG, fB) = applyStockToneCharacter(bR, bG, bB, stock)
              dR = fR; dG = fG; dB = fB
            }

            scanDst[idx]     = dR
            scanDst[idx + 1] = dG
            scanDst[idx + 2] = dB
            rgbaDst[p * 4]     = linToSrgbByte(dR)
            rgbaDst[p * 4 + 1] = linToSrgbByte(dG)
            rgbaDst[p * 4 + 2] = linToSrgbByte(dB)
          }
        }
      }
    }

    let elapsed = Int((CFAbsoluteTimeGetCurrent() - t0) * 1000.0)
    let cg = makeCGImage(rgba: outRgba, w: w, h: h)
    let scanned = LinearBuffer(
      width: w, height: h, rgb: scannedRgb,
      fullWidth: buffer.fullWidth, fullHeight: buffer.fullHeight,
      cameraModel: buffer.cameraModel
    )
    return DevelopedOutput(cgImage: cg, linearScanned: scanned, elapsedMs: elapsed)
  }

  static func renderMicroscope(
    buffer: LinearBuffer,
    recipe: DevelopRecipe,
    normX: Float,
    normY: Float,
    magnification: Float,
    channel: MicroscopeChannel,
    outSize: Int = 360
  ) -> MicroscopePatch {
    let stock = recipe.stock
    let w = buffer.width, h = buffer.height
    let evGain = powf(2.0, recipe.exposureEv)
    let sm = stock.spec
    let baseSpan = Float(min(w, h)) * 0.34
    let spanPx = max(14.0, baseSpan / max(4.0, min(28.0, magnification)))
    let cx = max(0, min(1, normX)) * Float(w - 1)
    let cy = max(0, min(1, normY)) * Float(h - 1)
    let startX = cx - spanPx * 0.5
    let startY = cy - spanPx * 0.5
    let zoomFreq = max(1.5, min(24.0, Float(outSize) / spanPx))

    let grainAmt = stock.grain * recipe.grainIntensity
    let densityGain = powf(2.0, recipe.scanDensity * 0.84)
    let contrastPow = recipe.scanContrast
    let warmthR = 1.0 + recipe.scanWarmth * 0.16
    let warmthB = 1.0 - recipe.scanWarmth * 0.16
    let tintG = 1.0 - recipe.scanTint * 0.12

    var rgba = [UInt8](repeating: 255, count: outSize * outSize * 4)
    var sumLuma: Double = 0
    var sumDensity: Double = 0
    var sumHalation: Double = 0

    for py in 0..<outSize {
      let fy = max(0, min(Float(h - 1), startY + (Float(py) / Float(outSize)) * spanPx))
      for px in 0..<outSize {
        let fx = max(0, min(Float(w - 1), startX + (Float(px) / Float(outSize)) * spanPx))
        let (rawR, rawG, rawB) = sampleBilinear(buffer, fx, fy)
        let linR = max(0, rawR * evGain), linG = max(0, rawG * evGain), linB = max(0, rawB * evGain)

        let p = (py * outSize + px) * 4
        if channel == .rawLinear {
          rgba[p]     = linToSrgbByte(linR / (1.0 + linR * 0.22))
          rgba[p + 1] = linToSrgbByte(linG / (1.0 + linG * 0.22))
          rgba[p + 2] = linToSrgbByte(linB / (1.0 + linB * 0.22))
          let l = 0.2126*linR + 0.7152*linG + 0.0722*linB
          sumLuma += Double(l); sumDensity += Double(l / (l + 0.35))
          continue
        }

        var eR = max(1e-5, sm[0]*linR + sm[1]*linG + sm[2]*linB)
        var eG = max(1e-5, sm[3]*linR + sm[4]*linG + sm[5]*linB)
        let eB = max(1e-5, sm[6]*linR + sm[7]*linG + sm[8]*linB)

        let energy = 0.42*eR + 0.44*eG + 0.14*eB
        let halE = max(0, energy - stock.halThresh) * stock.halInt * recipe.halationStrength
        if halE > 0 && !stock.isMono { eR += halE * 0.75; eG += halE * 0.14 }
        sumHalation += Double(halE)

        let filmX = fx * 2.4, filmY = fy * 2.4
        sumLuma += Double(0.25*eR + 0.62*eG + 0.13*eB)

        let cR = microCrystalField(filmX, filmY, 11, eR, grainAmt, stock.clump, zoomFreq)
        let cG = microCrystalField(filmX, filmY, 29, eG, grainAmt, stock.clump, zoomFreq)
        let cB = microCrystalField(filmX, filmY, 47, eB, grainAmt, stock.clump, zoomFreq)

        var oR: Float, oG: Float, oB: Float
        if stock.isMono {
          let panE = max(1e-5, stock.pan[0]*eR + stock.pan[1]*eG + stock.pan[2]*eB)
          let cM = microCrystalField(filmX, filmY, 7, panE, grainAmt * 1.15, stock.clump, zoomFreq)
          let dev = developCurve(panE * (1.0 + cM), stock, 1.0, 1.0)
          sumDensity += Double(dev)
          let t = applyScannerGrade(dev, densityGain, contrastPow, stock.floor)
          oR = t * stock.paper[0] * warmthR; oG = t * stock.paper[1] * tintG; oB = t * stock.paper[2] * warmthB
        } else {
          let hR = developCurve(eR * (1.0 + cR), stock, stock.toeCh[0], stock.gamCh[0])
          let hG = developCurve(eG * (1.0 + cG), stock, stock.toeCh[1], stock.gamCh[1])
          let hB = developCurve(eB * (1.0 + cB), stock, stock.toeCh[2], stock.gamCh[2])
          sumDensity += Double((hR + hG + hB) / 3.0)
          let sc = stock.scan
          var mR = max(0, sc[0]*hR + sc[1]*hG + sc[2]*hB)
          var mG = max(0, sc[3]*hR + sc[4]*hG + sc[5]*hB)
          var mB = max(0, sc[6]*hR + sc[7]*hG + sc[8]*hB)
          let lm = 0.2126*mR + 0.7152*mG + 0.0722*mB
          mR = max(0, lm + (mR - lm) * stock.sat)
          mG = max(0, lm + (mG - lm) * stock.sat)
          mB = max(0, lm + (mB - lm) * stock.sat)
          let bR = applyScannerGrade(mR, densityGain, contrastPow, stock.floor) * warmthR
          let bG = applyScannerGrade(mG, densityGain, contrastPow, stock.floor) * tintG
          let bB = applyScannerGrade(mB, densityGain, contrastPow, stock.floor) * warmthB
          (oR, oG, oB) = applyStockToneCharacter(bR, bG, bB, stock)
        }

        switch channel {
        case .redCyan: oG = oR * 0.22; oB = oR * 0.18
        case .greenMagenta: oR = oG * 0.18; oB = oG * 0.24
        case .blueYellow: oR = oB * 0.16; oG = oB * 0.28
        default: break
        }

        rgba[p]     = linToSrgbByte(oR)
        rgba[p + 1] = linToSrgbByte(oG)
        rgba[p + 2] = linToSrgbByte(oB)
      }
    }

    let total = Double(outSize * outSize)
    let avgL = Float(sumLuma / total)
    let avgD = max(0, min(1, Float(sumDensity / total)))
    let zone: String = {
      if avgL < 0.025 { return "SHADOW · Zone II" }
      if avgL < 0.075 { return "SHADOW · Zone III" }
      if avgL < 0.145 { return "LOW MID · Zone IV" }
      if avgL < 0.26  { return "MIDTONE · Zone V" }
      if avgL < 0.45  { return "HIGH MID · Zone VI" }
      if avgL < 0.78  { return "HIGHLIGHT · Zone VII" }
      if avgL < 1.35  { return "BRIGHT · Zone VIII" }
      return "SPECULAR · Zone IX+"
    }()
    let microns = max(0.42, min(2.1, (1.65 - avgD * 0.92) * stock.grain))

    return MicroscopePatch(
      cgImage: makeCGImage(rgba: rgba, w: outSize, h: outSize),
      telemetry: MicroscopeTelemetry(
        zoneLabel: zone,
        densityPercent: Int((avgD * 100).rounded()),
        meanGrainMicrons: microns,
        halationEnergy: Float(sumHalation / total)
      )
    )
  }

  // MARK: - Core Math Helpers

  @inline(__always)
  static func applyStockToneCharacter(_ r: Float, _ g: Float, _ b: Float, _ stock: FilmStock) -> (Float, Float, Float) {
    let outLuma = min(1.2, max(0, 0.2126 * r + 0.7152 * g + 0.0722 * b))
    let smask = exp(-outLuma * 14.0)
    let hmask = powf(min(1.0, max(0.0, outLuma - 0.35) / 0.65), 1.5)
    let st = stock.shadowTintRgb
    let ht = stock.highlightTintRgb
    return (
      max(0, r + smask * st[0] + hmask * ht[0]),
      max(0, g + smask * st[1] + hmask * ht[1]),
      max(0, b + smask * st[2] + hmask * ht[2])
    )
  }

  /// Pure deterministic single-pixel pipeline exposed for cross-platform Kotlin/Swift golden parity tests.
  static func developSinglePixelForParity(
    x: Int,
    y: Int,
    rawR: Float,
    rawG: Float,
    rawB: Float,
    recipe: DevelopRecipe
  ) -> (Float, Float, Float) {
    let stock = recipe.stock
    let evGain = powf(2.0, recipe.exposureEv)
    let sm = stock.spec
    let lr = max(0, rawR * evGain)
    let lg = max(0, rawG * evGain)
    let lb = max(0, rawB * evGain)
    let eR = max(1e-5, sm[0] * lr + sm[1] * lg + sm[2] * lb)
    let eG = max(1e-5, sm[3] * lr + sm[4] * lg + sm[5] * lb)
    let eB = max(1e-5, sm[6] * lr + sm[7] * lg + sm[8] * lb)

    let grainAmt = stock.grain * recipe.grainIntensity
    let densityGain = powf(2.0, recipe.scanDensity * 0.84)
    let contrastPow = recipe.scanContrast
    let warmthR = 1.0 + recipe.scanWarmth * 0.16
    let warmthB = 1.0 - recipe.scanWarmth * 0.16
    let tintG = 1.0 - recipe.scanTint * 0.12

    if stock.isMono {
      let panE = max(1e-5, stock.pan[0] * eR + stock.pan[1] * eG + stock.pan[2] * eB)
      let gr = simCrystalNoise(x, y, 0, panE, grainAmt, stock.clump, stock.shadowGrainSuppression)
      let dev = developCurve(panE * (1.0 + gr), stock, 1.0, 1.0)
      let toned = applyScannerGrade(dev, densityGain, contrastPow, stock.floor)
      return (
        min(1.25, max(0, toned * stock.paper[0] * warmthR)),
        min(1.25, max(0, toned * stock.paper[1] * tintG)),
        min(1.25, max(0, toned * stock.paper[2] * warmthB))
      )
    } else {
      let sh = simCrystalNoise(x, y, 17, (eR + eG + eB) * 0.333, grainAmt * 0.55, stock.clump, stock.shadowGrainSuppression)
      let gR = sh + simCrystalNoise(x, y, 1, eR, grainAmt * 0.62, stock.clump, stock.shadowGrainSuppression)
      let gG = sh + simCrystalNoise(x, y, 2, eG, grainAmt * 0.52, stock.clump, stock.shadowGrainSuppression)
      let gB = sh + simCrystalNoise(x, y, 3, eB, grainAmt * 0.72, stock.clump, stock.shadowGrainSuppression)

      let hR = developCurve(eR * (1.0 + gR), stock, stock.toeCh[0], stock.gamCh[0])
      let hG = developCurve(eG * (1.0 + gG), stock, stock.toeCh[1], stock.gamCh[1])
      let hB = developCurve(eB * (1.0 + gB), stock, stock.toeCh[2], stock.gamCh[2])

      let sc = stock.scan
      var mR = max(0, sc[0] * hR + sc[1] * hG + sc[2] * hB)
      var mG = max(0, sc[3] * hR + sc[4] * hG + sc[5] * hB)
      var mB = max(0, sc[6] * hR + sc[7] * hG + sc[8] * hB)

      let lm = 0.2126 * mR + 0.7152 * mG + 0.0722 * mB
      mR = max(0, lm + (mR - lm) * stock.sat)
      mG = max(0, lm + (mG - lm) * stock.sat)
      mB = max(0, lm + (mB - lm) * stock.sat)

      let bR = applyScannerGrade(mR, densityGain, contrastPow, stock.floor) * warmthR
      let bG = applyScannerGrade(mG, densityGain, contrastPow, stock.floor) * tintG
      let bB = applyScannerGrade(mB, densityGain, contrastPow, stock.floor) * warmthB
      return applyStockToneCharacter(bR, bG, bB, stock)
    }
  }

  @inline(__always)
  static func developCurve(_ exposure: Float, _ stock: FilmStock, _ toeMult: Float, _ gamMult: Float) -> Float {
    let e = max(1e-5, exposure)
    let u = log10f(e + 0.0018) + 0.7447
    let toe = stock.toe * toeMult
    let shoulderSpread: Float = u > 0 ? (0.72 + stock.shoulder * 0.34) : 1.0

    if stock.process == .e6Slide {
      let slope = stock.negGamma * gamMult * 1.12
      let centered = (u / shoulderSpread) * slope
      if centered >= 0 {
        return min(1.15, max(0.0, 0.18 + 0.85 * (1.0 - exp(-centered * 1.28))))
      } else {
        return min(1.15, max(0.0, 0.18 * exp(centered * (1.42 + toe * 0.72))))
      }
    } else {
      let negLog = 2.35 * stock.negGamma * gamMult * (u / shoulderSpread)
      let negDensity = 1.0 / (1.0 + exp(-negLog))
      let paperCentered = (negDensity - 0.50) * stock.paperGamma * 2.15
      if paperCentered >= 0 {
        return min(1.15, max(0.0, 0.18 + 0.84 * (1.0 - exp(-paperCentered * 1.16))))
      } else {
        return min(1.15, max(0.0, 0.18 * exp(paperCentered * (1.85 + toe * 1.25))))
      }
    }
  }

  @inline(__always)
  static func applyScannerGrade(_ v: Float, _ densityGain: Float, _ contrastPow: Float, _ baseFloor: Float) -> Float {
    let expV = max(1e-5, v * densityGain)
    let cV = 0.18 * powf(expV / 0.18, contrastPow)
    return max(baseFloor, cV)
  }

  @inline(__always)
  static func hashFloat(_ x: Int, _ y: Int, _ seed: Int) -> Float {
    var h = Int32(truncatingIfNeeded: x) &* 374761393 &+ Int32(truncatingIfNeeded: y) &* 668265263 &+ Int32(truncatingIfNeeded: seed) &* 1442695041
    h = (h ^ Int32(bitPattern: UInt32(bitPattern: h) >> 13)) &* 1274126177
    h = h ^ Int32(bitPattern: UInt32(bitPattern: h) >> 16)
    return Float(h & 0x7FFFFFFF) / 2147483647.0
  }

  @inline(__always)
  static func gaussianHash(_ x: Int, _ y: Int, _ seed: Int) -> Float {
    (hashFloat(x, y, seed) + hashFloat(x + 19, y - 7, seed + 101) + hashFloat(x - 13, y + 23, seed + 211) - 1.5) * 2.0
  }

  @inline(__always)
  static func simCrystalNoise(_ x: Int, _ y: Int, _ seed: Int, _ exposure: Float, _ grainAmt: Float, _ clump: Float, _ shadowSup: Float) -> Float {
    if grainAmt <= 0.001 { return 0 }
    let pF = 1.0 - exp(-exposure * 9.5)
    let pM = 1.0 - exp(-exposure * 2.8)
    let pS = 1.0 - exp(-exposure * 0.75)
    let dlt = 1.0 - shadowSup * exp(-exposure * 12.0)
    let eF = sqrt(max(0, pF * (1.0 - pF * 0.72))) * dlt
    let eM = sqrt(max(0, pM * (1.0 - pM * 0.62)))
    let eS = sqrt(max(0, pS * (1.0 - pS * 0.45)))
    let nFine = gaussianHash(x, y, seed)
    let nMed = gaussianHash(x >> 1, y >> 1, seed + 31)
    let nCoarse = gaussianHash(x >> 2, y >> 2, seed + 67)
    let comb = nFine * eS * 0.55 + nMed * eM * (0.45 + clump * 0.35) + nCoarse * eF * (0.28 + clump * 0.42)
    return max(-0.62, min(0.85, comb * 0.165 * grainAmt))
  }

  static func microCrystalField(_ filmX: Float, _ filmY: Float, _ seed: Int, _ exposure: Float, _ grainAmt: Float, _ clump: Float, _ zoomFreq: Float) -> Float {
    if grainAmt <= 0.001 { return 0 }
    let coarse = smoothCrystal(filmX * 0.65, filmY * 0.65, seed + 13)
    let med = smoothCrystal(filmX * 1.45, filmY * 1.45, seed + 41)
    let fine = smoothCrystal(filmX * 3.1, filmY * 3.1, seed + 97)
    let sF = exp(-exposure * 4.5)
    let mF = (exposure * 3.2) * exp(-exposure * 1.3)
    let hF = 1.0 - exp(-exposure * 1.6)
    let cTab = coarse > (0.25 - sF * 0.15) ? coarse : coarse * 0.35
    let raw = cTab * (0.34 + sF * 0.48 + clump * 0.25) + med * (0.42 + mF * 0.55) + fine * (0.28 + hF * 0.32)
    let zBoost = 0.85 + min(1.0, zoomFreq / 10.0) * 0.55
    return max(-0.72, min(0.95, raw * 0.28 * grainAmt * zBoost))
  }

  private static func smoothCrystal(_ x: Float, _ y: Float, _ seed: Int) -> Float {
    let ix = Int(floorf(x)), iy = Int(floorf(y))
    let fx = x - Float(ix), fy = y - Float(iy)
    let ux = fx * fx * (3 - 2 * fx), uy = fy * fy * (3 - 2 * fy)
    let a = hashFloat(ix, iy, seed), b = hashFloat(ix + 1, iy, seed)
    let c = hashFloat(ix, iy + 1, seed), d = hashFloat(ix + 1, iy + 1, seed)
    return ((a * (1 - ux) + b * ux) * (1 - uy) + (c * (1 - ux) + d * ux) * uy) * 2.0 - 1.0
  }

  private static func sampleBilinear(_ buf: LinearBuffer, _ fx: Float, _ fy: Float) -> (Float, Float, Float) {
    let w = buf.width, h = buf.height
    let x0 = max(0, min(w - 1, Int(fx))), y0 = max(0, min(h - 1, Int(fy)))
    let x1 = min(w - 1, x0 + 1), y1 = min(h - 1, y0 + 1)
    let tx = fx - Float(x0), ty = fy - Float(y0)
    let i00 = (y0 * w + x0) * 3, i10 = (y0 * w + x1) * 3
    let i01 = (y1 * w + x0) * 3, i11 = (y1 * w + x1) * 3
    let w00 = (1 - tx) * (1 - ty), w10 = tx * (1 - ty), w01 = (1 - tx) * ty, w11 = tx * ty
    let s = buf.rgb
    return (
      s[i00]*w00 + s[i10]*w10 + s[i01]*w01 + s[i11]*w11,
      s[i00+1]*w00 + s[i10+1]*w10 + s[i01+1]*w01 + s[i11+1]*w11,
      s[i00+2]*w00 + s[i10+2]*w10 + s[i01+2]*w01 + s[i11+2]*w11
    )
  }

  @inline(__always)
  static func linToSrgbByte(_ v: Float) -> UInt8 {
    let c = min(1.0, max(0.0, v))
    let enc = c <= 0.0031308 ? c * 12.92 : 1.055 * powf(c, 1.0 / 2.4) - 0.055
    return UInt8(min(255, max(0, Int(enc * 255.0 + 0.5))))
  }

  static func boxBlur(_ src: [Float], w: Int, h: Int, radius: Int) -> [Float] {
    let r = max(1, radius)
    let inv = 1.0 / Float(2 * r + 1)
    var tmp = [Float](repeating: 0, count: w * h)
    var out = [Float](repeating: 0, count: w * h)
    for y in 0..<h {
      let row = y * w
      var sum = src[row] * Float(r + 1)
      for i in 1...r { sum += src[row + min(w - 1, i)] }
      for x in 0..<w {
        tmp[row + x] = sum * inv
        sum += src[row + min(w - 1, x + r + 1)] - src[row + max(0, x - r)]
      }
    }
    for x in 0..<w {
      var sum = tmp[x] * Float(r + 1)
      for i in 1...r { sum += tmp[min(h - 1, i) * w + x] }
      for y in 0..<h {
        out[y * w + x] = sum * inv
        sum += tmp[min(h - 1, y + r + 1) * w + x] - tmp[max(0, y - r) * w + x]
      }
    }
    return out
  }

  static func makeCGImage(rgba: [UInt8], w: Int, h: Int) -> CGImage {
    let cs = CGColorSpace(name: CGColorSpace.sRGB)!
    let data = Data(rgba)
    let provider = CGDataProvider(data: data as CFData)!
    return CGImage(
      width: w, height: h, bitsPerComponent: 8, bitsPerPixel: 32,
      bytesPerRow: w * 4, space: cs,
      bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
      provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent
    )!
  }

  static func writeJpeg(cgImage: CGImage, to url: URL, quality: CGFloat = 0.95) throws {
    guard let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else {
      throw NSError(domain: "HalideLab", code: 201, userInfo: [NSLocalizedDescriptionKey: "Cannot create JPEG destination"])
    }
    CGImageDestinationAddImage(dest, cgImage, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
    if !CGImageDestinationFinalize(dest) {
      throw NSError(domain: "HalideLab", code: 202, userInfo: [NSLocalizedDescriptionKey: "Failed to write JPEG"])
    }
  }

  /// Writes an uncompressed 32-bit IEEE 754 floating-point RGB TIFF for Lightroom / Photoshop / Darktable.
  static func writeFloat32Tiff(buffer: LinearBuffer, to url: URL) throws {
    let w = UInt32(buffer.width), h = UInt32(buffer.height)
    let numEntries: UInt16 = 13
    let ifdOffset: UInt32 = 8
    let bpsOffset: UInt32 = 8 + 2 + UInt32(numEntries) * 12 + 4 // 170
    let fmtOffset: UInt32 = bpsOffset + 6 // 176
    let xResOffset: UInt32 = fmtOffset + 6 // 182
    let yResOffset: UInt32 = xResOffset + 8 // 190
    let dataOffset: UInt32 = (yResOffset + 8 + 3) & ~3 // 200
    let stripBytes: UInt32 = w * h * 3 * 4

    var header = Data()
    func appendU16(_ v: UInt16) { var x = v.littleEndian; header.append(Data(bytes: &x, count: 2)) }
    func appendU32(_ v: UInt32) { var x = v.littleEndian; header.append(Data(bytes: &x, count: 4)) }
    func putTag(_ tag: UInt16, _ type: UInt16, _ count: UInt32, _ val: UInt32) {
      appendU16(tag); appendU16(type); appendU32(count); appendU32(val)
    }

    header.append(contentsOf: [0x49, 0x49]) // "II" little-endian
    appendU16(42)
    appendU32(ifdOffset)
    appendU16(numEntries)

    putTag(256, 4, 1, w)
    putTag(257, 4, 1, h)
    putTag(258, 3, 3, bpsOffset)
    putTag(259, 3, 1, 1)
    putTag(262, 3, 1, 2)
    putTag(273, 4, 1, dataOffset)
    putTag(277, 3, 1, 3)
    putTag(278, 4, 1, h)
    putTag(279, 4, 1, stripBytes)
    putTag(282, 5, 1, xResOffset)
    putTag(283, 5, 1, yResOffset)
    putTag(284, 3, 1, 1)
    putTag(339, 3, 3, fmtOffset)
    appendU32(0)

    appendU16(32); appendU16(32); appendU16(32)
    appendU16(3); appendU16(3); appendU16(3)
    appendU32(300); appendU32(1)
    appendU32(300); appendU32(1)
    while header.count < Int(dataOffset) { header.append(0) }

    FileManager.default.createFile(atPath: url.path, contents: nil)
    let fh = try FileHandle(forWritingTo: url)
    defer { try? fh.close() }
    try fh.write(contentsOf: header)
    buffer.rgb.withUnsafeBytes { rawBytes in
      fh.write(Data(rawBytes))
    }
  }
}
