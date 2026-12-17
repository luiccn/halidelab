import Foundation
import Metal
import CoreGraphics

private struct MetalDevelopUniforms {
  var width: UInt32
  var height: UInt32
  var hw: UInt32
  var hh: UInt32
  var isMono: UInt32
  var isE6Slide: UInt32
  var showOverlay: UInt32
  var mtfStep: Int32
  var crystalType: UInt32
  var bleachedDyeCloud: UInt32

  var totalGain: Float
  var filterR: Float
  var filterG: Float
  var filterB: Float

  var halThresh: Float
  var halAmt: Float
  var mtfAlphaR: Float
  var mtfAlphaG: Float
  var mtfAlphaB: Float

  var adjStrength: Float
  var coordScale: Float
  var effNegGamma: Float
  var effToe: Float
  var paperGamma: Float
  var shoulder: Float
  var effGrainAmt: Float
  var effClump: Float
  var shadowSup: Float
  var dirCouplerStrength: Float
  var sat: Float
  var baseFloor: Float
  var densityGain: Float
  var contrastPow: Float
  var warmthR: Float
  var tintG: Float
  var warmthB: Float

  var spec0: Float; var spec1: Float; var spec2: Float
  var spec3: Float; var spec4: Float; var spec5: Float
  var spec6: Float; var spec7: Float; var spec8: Float

  var scan0: Float; var scan1: Float; var scan2: Float
  var scan3: Float; var scan4: Float; var scan5: Float
  var scan6: Float; var scan7: Float; var scan8: Float

  var toeCh0: Float; var toeCh1: Float; var toeCh2: Float
  var gamCh0: Float; var gamCh1: Float; var gamCh2: Float
  var pan0: Float; var pan1: Float; var pan2: Float
  var paper0: Float; var paper1: Float; var paper2: Float
  var shadowTint0: Float; var shadowTint1: Float; var shadowTint2: Float
  var highlightTint0: Float; var highlightTint1: Float; var highlightTint2: Float
}

private struct MetalBlurUniforms {
  var width: Int32
  var height: Int32
  var radius: Int32
  var pad: Int32
}

final class MetalHalideEngine {
  static let shared = MetalHalideEngine()

  let isAvailable: Bool
  private let device: MTLDevice?
  private let queue: MTLCommandQueue?
  private let pStage1: MTLComputePipelineState?
  private let pHalExcess: MTLComputePipelineState?
  private let pBlurH: MTLComputePipelineState?
  private let pBlurV: MTLComputePipelineState?
  private let pInjectHal: MTLComputePipelineState?
  private let pMtfH: MTLComputePipelineState?
  private let pMtfV: MTLComputePipelineState?
  private let pLuma: MTLComputePipelineState?
  private let pDevelop: MTLComputePipelineState?

  private init() {
    guard let dev = MTLCreateSystemDefaultDevice(),
          let q = dev.makeCommandQueue() else {
      self.isAvailable = false
      self.device = nil; self.queue = nil
      self.pStage1 = nil; self.pHalExcess = nil; self.pBlurH = nil; self.pBlurV = nil
      self.pInjectHal = nil; self.pMtfH = nil; self.pMtfV = nil; self.pLuma = nil; self.pDevelop = nil
      return
    }
    do {
      let lib = try dev.makeLibrary(source: Self.mslSource, options: nil)
      func pipe(_ name: String) throws -> MTLComputePipelineState {
        guard let fn = lib.makeFunction(name: name) else {
          throw NSError(domain: "MetalHalide", code: 1, userInfo: [NSLocalizedDescriptionKey: "Missing kernel \(name)"])
        }
        return try dev.makeComputePipelineState(function: fn)
      }
      let s1 = try pipe("k_stage1_expose")
      let hx = try pipe("k_hal_excess")
      let bh = try pipe("k_blur_h")
      let bv = try pipe("k_blur_v")
      let ih = try pipe("k_inject_hal")
      let mh = try pipe("k_mtf_h")
      let mv = try pipe("k_mtf_v")
      let lm = try pipe("k_luma_map")
      let dv = try pipe("k_develop_final")
      self.device = dev
      self.queue = q
      self.pStage1 = s1
      self.pHalExcess = hx
      self.pBlurH = bh
      self.pBlurV = bv
      self.pInjectHal = ih
      self.pMtfH = mh
      self.pMtfV = mv
      self.pLuma = lm
      self.pDevelop = dv
      self.isAvailable = true
    } catch {
      fputs("MetalHalideEngine init fallback to CPU: \(error)\n", stderr)
      self.isAvailable = false
      self.device = nil; self.queue = nil
      self.pStage1 = nil; self.pHalExcess = nil; self.pBlurH = nil; self.pBlurV = nil
      self.pInjectHal = nil; self.pMtfH = nil; self.pMtfV = nil; self.pLuma = nil; self.pDevelop = nil
    }
  }

  func develop(buffer: LinearBuffer, recipe: DevelopRecipe, showClippingOverlay: Bool = false) -> DevelopedOutput {
    guard isAvailable,
          let dev = device, let q = queue,
          let pStage1 = pStage1, let pHalExcess = pHalExcess,
          let pBlurH = pBlurH, let pBlurV = pBlurV,
          let pInjectHal = pInjectHal, let pMtfH = pMtfH, let pMtfV = pMtfV,
          let pLuma = pLuma, let pDevelop = pDevelop else {
      return SilverHalideEngine.develop(buffer: buffer, recipe: recipe, showClippingOverlay: showClippingOverlay)
    }

    let t0 = CFAbsoluteTimeGetCurrent()
    let w = buffer.width
    let h = buffer.height
    let hw = max(8, w / 2)
    let hh = max(8, h / 2)
    let stock = recipe.stock
    let pp = SilverHalideEngine.computePushPullPhysics(stock, recipe)
    let (fR, fG, fB) = recipe.opticalFilter.rgbMultiplier
    let halAmt = stock.halInt * recipe.halationStrength
    let mtfStep = Int32(max(1, Int((Float(max(w, h)) / 2600.0).rounded())))
    let mtfResScale = max(0.22, min(1.0, Float(max(w, h)) / 2400.0))

    var u = MetalDevelopUniforms(
      width: UInt32(w), height: UInt32(h), hw: UInt32(hw), hh: UInt32(hh),
      isMono: stock.isMono ? 1 : 0,
      isE6Slide: stock.process == .e6Slide ? 1 : 0,
      showOverlay: showClippingOverlay ? 1 : 0,
      mtfStep: mtfStep,
      crystalType: recipe.crystalOverride.resolve(for: stock).intId,
      bleachedDyeCloud: stock.bleachedDyeCloud ? 1 : 0,
      totalGain: pp.totalGain, filterR: fR, filterG: fG, filterB: fB,
      halThresh: stock.halThresh, halAmt: halAmt,
      mtfAlphaR: min(0.32, stock.mtfBlurSigma * 0.28) * mtfResScale,
      mtfAlphaG: min(0.20, stock.mtfBlurSigma * 0.16) * mtfResScale,
      mtfAlphaB: min(0.10, stock.mtfBlurSigma * 0.07) * mtfResScale,
      adjStrength: stock.adj,
      coordScale: (2400.0 * recipe.filmFormat.refScale) / max(1.0, Float(max(w, h))),
      effNegGamma: pp.effNegGamma, effToe: pp.effToe,
      paperGamma: stock.paperGamma, shoulder: stock.shoulder,
      effGrainAmt: pp.effGrainAmt, effClump: pp.effClump,
      shadowSup: stock.shadowGrainSuppression,
      dirCouplerStrength: stock.dirCouplerStrength,
      sat: stock.sat, baseFloor: stock.floor,
      densityGain: powf(2.0, recipe.scanDensity * 0.84),
      contrastPow: recipe.scanContrast,
      warmthR: 1.0 + recipe.scanWarmth * 0.16,
      tintG: 1.0 - recipe.scanTint * 0.12,
      warmthB: 1.0 - recipe.scanWarmth * 0.16,
      spec0: stock.spec[0], spec1: stock.spec[1], spec2: stock.spec[2],
      spec3: stock.spec[3], spec4: stock.spec[4], spec5: stock.spec[5],
      spec6: stock.spec[6], spec7: stock.spec[7], spec8: stock.spec[8],
      scan0: stock.scan[0], scan1: stock.scan[1], scan2: stock.scan[2],
      scan3: stock.scan[3], scan4: stock.scan[4], scan5: stock.scan[5],
      scan6: stock.scan[6], scan7: stock.scan[7], scan8: stock.scan[8],
      toeCh0: stock.toeCh[0], toeCh1: stock.toeCh[1], toeCh2: stock.toeCh[2],
      gamCh0: stock.gamCh[0], gamCh1: stock.gamCh[1], gamCh2: stock.gamCh[2],
      pan0: stock.pan[0], pan1: stock.pan[1], pan2: stock.pan[2],
      paper0: stock.paper[0], paper1: stock.paper[1], paper2: stock.paper[2],
      shadowTint0: stock.shadowTintRgb[0], shadowTint1: stock.shadowTintRgb[1], shadowTint2: stock.shadowTintRgb[2],
      highlightTint0: stock.highlightTintRgb[0], highlightTint1: stock.highlightTintRgb[1], highlightTint2: stock.highlightTintRgb[2]
    )

    let rgbBytes = w * h * 3 * MemoryLayout<Float>.size
    let lumaBytes = w * h * MemoryLayout<Float>.size
    let halfBytes = hw * hh * MemoryLayout<Float>.size
    let rgbaBytes = w * h * 4

    guard let rawBuf = buffer.rgb.withUnsafeBytes({ dev.makeBuffer(bytes: $0.baseAddress!, length: rgbBytes, options: .storageModeShared) }),
          let exposedBuf = dev.makeBuffer(length: rgbBytes, options: .storageModeShared),
          let mtfTmpBuf = dev.makeBuffer(length: rgbBytes, options: .storageModeShared),
          let scannedBuf = dev.makeBuffer(length: rgbBytes, options: .storageModeShared),
          let outRgbaBuf = dev.makeBuffer(length: rgbaBytes, options: .storageModeShared),
          let lumaBuf = dev.makeBuffer(length: lumaBytes, options: .storageModeShared),
          let lumaTmpBuf = dev.makeBuffer(length: lumaBytes, options: .storageModeShared),
          let lumaAvgBuf = dev.makeBuffer(length: lumaBytes, options: .storageModeShared),
          let excBuf = dev.makeBuffer(length: halfBytes, options: .storageModeShared),
          let halTmpBuf = dev.makeBuffer(length: halfBytes, options: .storageModeShared),
          let coreHaloBuf = dev.makeBuffer(length: halfBytes, options: .storageModeShared),
          let wideHaloBuf = dev.makeBuffer(length: halfBytes, options: .storageModeShared),
          let cmdBuf = q.makeCommandBuffer(),
          let enc = cmdBuf.makeComputeCommandEncoder() else {
      return SilverHalideEngine.develop(buffer: buffer, recipe: recipe, showClippingOverlay: showClippingOverlay)
    }

    func dispatch2D(_ pipe: MTLComputePipelineState, _ gw: Int, _ gh: Int) {
      enc.setComputePipelineState(pipe)
      let tw = min(16, pipe.threadExecutionWidth)
      let th = max(1, min(16, pipe.maxTotalThreadsPerThreadgroup / tw))
      enc.dispatchThreads(MTLSize(width: gw, height: gh, depth: 1),
                          threadsPerThreadgroup: MTLSize(width: tw, height: th, depth: 1))
    }

    func encodeBlur(_ src: MTLBuffer, _ tmp: MTLBuffer, _ dst: MTLBuffer, _ bw: Int, _ bh: Int, _ radius: Int) {
      var bu = MetalBlurUniforms(width: Int32(bw), height: Int32(bh), radius: Int32(max(1, radius)), pad: 0)
      enc.setBuffer(src, offset: 0, index: 0)
      enc.setBuffer(tmp, offset: 0, index: 1)
      enc.setBytes(&bu, length: MemoryLayout<MetalBlurUniforms>.size, index: 2)
      dispatch2D(pBlurH, bw, bh)
      enc.setBuffer(tmp, offset: 0, index: 0)
      enc.setBuffer(dst, offset: 0, index: 1)
      enc.setBytes(&bu, length: MemoryLayout<MetalBlurUniforms>.size, index: 2)
      dispatch2D(pBlurV, bw, bh)
    }

    func encodeBlur3Pass(_ src: MTLBuffer, _ tmp: MTLBuffer, _ dst: MTLBuffer, _ bw: Int, _ bh: Int, _ radius: Int) {
      let r1 = max(1, radius)
      let r2 = max(1, Int((Float(radius) * 0.72).rounded()))
      let r3 = max(1, Int((Float(radius) * 0.52).rounded()))
      encodeBlur(src, tmp, dst, bw, bh, r1)
      encodeBlur(dst, tmp, dst, bw, bh, r2)
      encodeBlur(dst, tmp, dst, bw, bh, r3)
    }

    // 1. Stage 1: Optical filter + Exposure + Spectral Matrix
    enc.setBuffer(rawBuf, offset: 0, index: 0)
    enc.setBuffer(exposedBuf, offset: 0, index: 1)
    enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 2)
    dispatch2D(pStage1, w, h)

    // 2A. 3-Pass Halation
    if halAmt > 0.01 {
      enc.setBuffer(exposedBuf, offset: 0, index: 0)
      enc.setBuffer(excBuf, offset: 0, index: 1)
      enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 2)
      dispatch2D(pHalExcess, hw, hh)

      let diag = sqrtf(Float(hw * hw + hh * hh))
      let rCore = min(40, max(2, Int((diag * stock.halSpread * 0.38).rounded())))
      let rWide = min(110, max(5, Int((diag * stock.halSpread * 1.45).rounded())))
      encodeBlur3Pass(excBuf, halTmpBuf, coreHaloBuf, hw, hh, rCore)
      encodeBlur3Pass(excBuf, halTmpBuf, wideHaloBuf, hw, hh, rWide)

      enc.setBuffer(exposedBuf, offset: 0, index: 0)
      enc.setBuffer(coreHaloBuf, offset: 0, index: 1)
      enc.setBuffer(wideHaloBuf, offset: 0, index: 2)
      enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 3)
      dispatch2D(pInjectHal, w, h)
    } else {
      memset(excBuf.contents(), 0, halfBytes)
    }

    // 2B. Per-Layer Gelatin MTF Diffusion
    if stock.mtfBlurSigma > 0.05 && min(w, h) >= 8 {
      enc.setBuffer(exposedBuf, offset: 0, index: 0)
      enc.setBuffer(mtfTmpBuf, offset: 0, index: 1)
      enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 2)
      dispatch2D(pMtfH, w, h)
      enc.setBuffer(exposedBuf, offset: 0, index: 0)
      enc.setBuffer(mtfTmpBuf, offset: 0, index: 1)
      enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 2)
      dispatch2D(pMtfV, w, h)
    }

    // Eberhard Local Luminance Map
    enc.setBuffer(exposedBuf, offset: 0, index: 0)
    enc.setBuffer(lumaBuf, offset: 0, index: 1)
    enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 2)
    dispatch2D(pLuma, w, h)
    encodeBlur(lumaBuf, lumaTmpBuf, lumaAvgBuf, w, h, max(1, min(w, h) / 360))

    // 3. Final AgX Crystal + Two-Stage Sensitometry + Subtractive CMY DIR + Scanner + sRGB
    enc.setBuffer(exposedBuf, offset: 0, index: 0)
    enc.setBuffer(lumaBuf, offset: 0, index: 1)
    enc.setBuffer(lumaAvgBuf, offset: 0, index: 2)
    enc.setBuffer(excBuf, offset: 0, index: 3)
    enc.setBuffer(scannedBuf, offset: 0, index: 4)
    enc.setBuffer(outRgbaBuf, offset: 0, index: 5)
    enc.setBytes(&u, length: MemoryLayout<MetalDevelopUniforms>.size, index: 6)
    dispatch2D(pDevelop, w, h)

    enc.endEncoding()
    cmdBuf.commit()
    cmdBuf.waitUntilCompleted()

    let scannedPtr = scannedBuf.contents().bindMemory(to: Float.self, capacity: w * h * 3)
    let scannedRgb = Array(UnsafeBufferPointer(start: scannedPtr, count: w * h * 3))
    let rgbaPtr = outRgbaBuf.contents().bindMemory(to: UInt8.self, capacity: w * h * 4)
    let outRgba = Array(UnsafeBufferPointer(start: rgbaPtr, count: w * h * 4))

    let hist = SilverHalideEngine.computeHistogram(rgba: outRgba, pixelCount: w * h)
    let elapsed = Int((CFAbsoluteTimeGetCurrent() - t0) * 1000.0)
    let cg = SilverHalideEngine.makeCGImage(rgba: outRgba, w: w, h: h)
    let scanned = LinearBuffer(
      width: w, height: h, rgb: scannedRgb,
      fullWidth: buffer.fullWidth, fullHeight: buffer.fullHeight,
      cameraModel: buffer.cameraModel,
      safeExifMetadata: buffer.safeExifMetadata
    )
    return DevelopedOutput(cgImage: cg, linearScanned: scanned, histogram: hist, elapsedMs: elapsed, usedMetalGpu: true)
  }

  private static let mslSource: String = """
  #include <metal_stdlib>
  using namespace metal;

  struct DevelopUniforms {
    uint width, height, hw, hh;
    uint isMono, isE6Slide, showOverlay;
    int mtfStep;
    uint crystalType, bleachedDyeCloud;

    float totalGain, filterR, filterG, filterB;
    float halThresh, halAmt, mtfAlphaR, mtfAlphaG, mtfAlphaB;
    float adjStrength, coordScale, effNegGamma, effToe, paperGamma, shoulder;
    float effGrainAmt, effClump, shadowSup, dirCouplerStrength, sat, baseFloor;
    float densityGain, contrastPow, warmthR, tintG, warmthB;

    float spec0, spec1, spec2, spec3, spec4, spec5, spec6, spec7, spec8;
    float scan0, scan1, scan2, scan3, scan4, scan5, scan6, scan7, scan8;
    float toeCh0, toeCh1, toeCh2;
    float gamCh0, gamCh1, gamCh2;
    float pan0, pan1, pan2;
    float paper0, paper1, paper2;
    float shadowTint0, shadowTint1, shadowTint2;
    float highlightTint0, highlightTint1, highlightTint2;
  };

  struct BlurUniforms {
    int width, height, radius, pad;
  };

  inline float hashFloat(int x, int y, int seed) {
    uint h = uint(x) * 374761393u + uint(y) * 668265263u + uint(seed) * 1442695041u;
    h = (h ^ (h >> 13u)) * 1274126177u;
    h = h ^ (h >> 16u);
    return float(h & 0x7FFFFFFFu) / 2147483647.0f;
  }

  inline float gaussianHash(int x, int y, int seed) {
    return (hashFloat(x, y, seed) + hashFloat(x + 19, y - 7, seed + 101) + hashFloat(x - 13, y + 23, seed + 211) - 1.5f) * 2.0f;
  }

  inline float sampleLatticeGaussian(float fx, float fy, int seed) {
    int ix = int(floor(fx));
    int iy = int(floor(fy));
    float tx = fx - float(ix);
    float ty = fy - float(iy);
    float g00 = gaussianHash(ix, iy, seed);
    float g10 = gaussianHash(ix + 1, iy, seed);
    float g01 = gaussianHash(ix, iy + 1, seed);
    float g11 = gaussianHash(ix + 1, iy + 1, seed);
    float v = (g00 * (1.0f - tx) + g10 * tx) * (1.0f - ty) + (g01 * (1.0f - tx) + g11 * tx) * ty;
    float comp = 1.0f + 0.72f * (tx * (1.0f - tx) + ty * (1.0f - ty));
    return v * comp;
  }

  inline float mSmoothstep(float e0, float e1, float x) {
    float t = clamp((x - e0) / (e1 - e0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
  }

  inline float voronoiCrystalSignal(float fx, float fy, int seed, uint crystalType, uint bleachedDyeCloud) {
    int ix = int(floor(fx));
    int iy = int(floor(fy));
    float minD1Sq = 1e9f;
    float minD2Sq = 1e9f;
    float bestVal = 0.0f;

    for (int dy = -1; dy <= 1; dy++) {
      int cyCell = iy + dy;
      for (int dx = -1; dx <= 1; dx++) {
        int cxCell = ix + dx;
        float px = float(cxCell) + 0.14f + 0.72f * hashFloat(cxCell, cyCell, seed);
        float py = float(cyCell) + 0.14f + 0.72f * hashFloat(cxCell, cyCell, seed + 53);
        float ddx = fx - px;
        float ddy = fy - py;
        float dSq = ddx * ddx + ddy * ddy;
        if (dSq < minD1Sq) {
          minD2Sq = minD1Sq;
          minD1Sq = dSq;
          bestVal = (hashFloat(cxCell, cyCell, seed + 137) - 0.5f) * 2.0f;
        } else if (dSq < minD2Sq) {
          minD2Sq = dSq;
        }
      }
    }

    float d1 = sqrt(minD1Sq);
    float d2 = sqrt(minD2Sq);
    float edgeDist = max(0.0f, d2 - d1);

    if (crystalType == 0u) {
      float platelet = mSmoothstep(0.0f, 0.24f, edgeDist) * (1.0f - mSmoothstep(0.46f, 0.78f, d1));
      if (bleachedDyeCloud != 0u) {
        float shape = exp(-minD1Sq * 2.8f) * 0.58f + platelet * 0.42f;
        return bestVal * shape * 1.15f;
      } else {
        float shape = platelet * 0.78f + exp(-minD1Sq * 5.0f) * 0.22f;
        return bestVal * shape * 1.32f;
      }
    } else if (crystalType == 1u) {
      float speck = exp(-minD1Sq * 8.5f);
      if (bleachedDyeCloud != 0u) {
        float shape = exp(-minD1Sq * 3.8f) * 0.65f + speck * 0.35f;
        return bestVal * shape * 1.40f;
      } else {
        float shape = speck * 0.82f + (1.0f - mSmoothstep(0.0f, 0.42f, d1)) * 0.35f;
        return bestVal * shape * 1.65f;
      }
    } else {
      float core = exp(-minD1Sq * 5.0f);
      float shell = mSmoothstep(0.0f, 0.22f, edgeDist) * (1.0f - mSmoothstep(0.50f, 0.85f, d1));
      float shape = (bleachedDyeCloud != 0u) ? (core * 0.55f + shell * 0.45f) : (core * 0.65f + shell * 0.55f);
      return bestVal * shape * 1.48f;
    }
  }

  inline float simCrystalNoisePhysical(float gx, float gy, int seed, float exposure, float grainAmt, float clump, float shadowSup, uint crystalType, uint bleachedDyeCloud) {
    if (grainAmt <= 0.001f) return 0.0f;
    float pF = 1.0f - exp(-exposure * 9.5f);
    float pM = 1.0f - exp(-exposure * 2.8f);
    float pS = 1.0f - exp(-exposure * 0.75f);
    float dlt = 1.0f - shadowSup * exp(-exposure * 12.0f);
    float eF = sqrt(max(0.0f, pF * (1.0f - pF * 0.72f))) * dlt;
    float eM = sqrt(max(0.0f, pM * (1.0f - pM * 0.62f)));
    float eS = sqrt(max(0.0f, pS * (1.0f - pS * 0.45f)));

    float freqMult = (crystalType == 0u) ? 0.78f : ((crystalType == 1u) ? 0.95f : 0.56f);
    float nFine;
    if (bleachedDyeCloud != 0u) {
      nFine = sampleLatticeGaussian(gx * 0.85f, gy * 0.85f, seed) * 0.72f;
    } else {
      float grit = (crystalType == 1u) ? 1.12f : 0.92f;
      nFine = sampleLatticeGaussian(gx, gy, seed) * grit;
    }
    float nMed = voronoiCrystalSignal(gx * 0.48f * freqMult, gy * 0.48f * freqMult, seed + 31, crystalType, bleachedDyeCloud);
    float nCoarse = voronoiCrystalSignal(gx * 0.24f * freqMult, gy * 0.24f * freqMult, seed + 67, crystalType, bleachedDyeCloud);
    float comb = nFine * eS * 0.50f + nMed * eM * (0.52f + clump * 0.35f) + nCoarse * eF * (0.34f + clump * 0.42f);
    return clamp(comb * 0.175f * grainAmt, -0.62f, 0.85f);
  }

  inline float developCurve(float exposure, constant DevelopUniforms& u, float toeMult, float gamMult) {
    float e = max(1e-5f, exposure);
    float lu = log10(e + 0.0018f) + 0.7447f;
    float toe = u.effToe * toeMult;
    float shoulderSpread = lu > 0.0f ? (0.72f + u.shoulder * 0.34f) : 1.0f;
    if (u.isE6Slide != 0u) {
      float slope = u.effNegGamma * gamMult * 1.12f;
      float centered = (lu / shoulderSpread) * slope;
      if (centered >= 0.0f) {
        return clamp(0.18f + 0.85f * (1.0f - exp(-centered * 1.28f)), 0.0f, 1.15f);
      } else {
        return clamp(0.18f * exp(centered * (1.42f + toe * 0.72f)), 0.0f, 1.15f);
      }
    } else {
      float negLog = 2.35f * u.effNegGamma * gamMult * (lu / shoulderSpread);
      float negDensity = 1.0f / (1.0f + exp(-negLog));
      float paperCentered = (negDensity - 0.50f) * u.paperGamma * 2.15f;
      if (paperCentered >= 0.0f) {
        return clamp(0.18f + 0.84f * (1.0f - exp(-paperCentered * 1.16f)), 0.0f, 1.15f);
      } else {
        return clamp(0.18f * exp(paperCentered * (1.85f + toe * 1.25f)), 0.0f, 1.15f);
      }
    }
  }

  inline float applyScannerGrade(float v, float densityGain, float contrastPow, float baseFloor) {
    float expV = max(1e-5f, v * densityGain);
    float cV = 0.18f * pow(expV / 0.18f, contrastPow);
    return max(baseFloor, cV);
  }

  inline uchar linToSrgbByte(float v) {
    float c = clamp(v, 0.0f, 1.0f);
    float enc = c <= 0.0031308f ? c * 12.92f : 1.055f * pow(c, 1.0f / 2.4f) - 0.055f;
    return uchar(clamp(int(enc * 255.0f + 0.5f), 0, 255));
  }

  kernel void k_stage1_expose(
    device const float* raw [[buffer(0)]],
    device float* exposed [[buffer(1)]],
    constant DevelopUniforms& u [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.width || gid.y >= u.height) return;
    uint idx = (gid.y * u.width + gid.x) * 3u;
    float r = max(0.0f, raw[idx] * u.totalGain * u.filterR);
    float g = max(0.0f, raw[idx + 1u] * u.totalGain * u.filterG);
    float b = max(0.0f, raw[idx + 2u] * u.totalGain * u.filterB);
    exposed[idx]      = max(0.0f, u.spec0 * r + u.spec1 * g + u.spec2 * b);
    exposed[idx + 1u] = max(0.0f, u.spec3 * r + u.spec4 * g + u.spec5 * b);
    exposed[idx + 2u] = max(0.0f, u.spec6 * r + u.spec7 * g + u.spec8 * b);
  }

  kernel void k_hal_excess(
    device const float* exposed [[buffer(0)]],
    device float* exc [[buffer(1)]],
    constant DevelopUniforms& u [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.hw || gid.y >= u.hh) return;
    uint sx = min(u.width - 1u, gid.x * 2u);
    uint sy = min(u.height - 1u, gid.y * 2u);
    uint idx = (sy * u.width + sx) * 3u;
    float en = 0.58f * exposed[idx] + 0.34f * exposed[idx + 1u] + 0.08f * exposed[idx + 2u];
    float ov = max(0.0f, en - u.halThresh);
    exc[gid.y * u.hw + gid.x] = ov > 0.0f ? ov / (1.0f + ov * 0.28f) : 0.0f;
  }

  kernel void k_blur_h(
    device const float* src [[buffer(0)]],
    device float* dst [[buffer(1)]],
    constant BlurUniforms& b [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    int x = int(gid.x), y = int(gid.y);
    if (x >= b.width || y >= b.height) return;
    int r = b.radius;
    float sum = 0.0f;
    int row = y * b.width;
    for (int dx = -r; dx <= r; dx++) {
      int sx = clamp(x + dx, 0, b.width - 1);
      sum += src[row + sx];
    }
    dst[row + x] = sum / float(2 * r + 1);
  }

  kernel void k_blur_v(
    device const float* src [[buffer(0)]],
    device float* dst [[buffer(1)]],
    constant BlurUniforms& b [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    int x = int(gid.x), y = int(gid.y);
    if (x >= b.width || y >= b.height) return;
    int r = b.radius;
    float sum = 0.0f;
    for (int dy = -r; dy <= r; dy++) {
      int sy = clamp(y + dy, 0, b.height - 1);
      sum += src[sy * b.width + x];
    }
    dst[y * b.width + x] = sum / float(2 * r + 1);
  }

  kernel void k_inject_hal(
    device float* exposed [[buffer(0)]],
    device const float* coreHalo [[buffer(1)]],
    device const float* wideHalo [[buffer(2)]],
    constant DevelopUniforms& u [[buffer(3)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.width || gid.y >= u.height) return;
    float fx = min(float(u.hw - 1u), float(gid.x) * 0.5f);
    float fy = min(float(u.hh - 1u), float(gid.y) * 0.5f);
    uint x0 = uint(fx), x1 = min(u.hw - 1u, x0 + 1u);
    uint y0 = uint(fy), y1 = min(u.hh - 1u, y0 + 1u);
    float tx = fx - float(x0), ty = fy - float(y0);
    float cVal = (coreHalo[y0 * u.hw + x0] * (1.0f - tx) + coreHalo[y0 * u.hw + x1] * tx) * (1.0f - ty) +
                 (coreHalo[y1 * u.hw + x0] * (1.0f - tx) + coreHalo[y1 * u.hw + x1] * tx) * ty;
    float wVal = (wideHalo[y0 * u.hw + x0] * (1.0f - tx) + wideHalo[y0 * u.hw + x1] * tx) * (1.0f - ty) +
                 (wideHalo[y1 * u.hw + x0] * (1.0f - tx) + wideHalo[y1 * u.hw + x1] * tx) * ty;
    float sc = (cVal * 0.72f + wVal * 0.58f) * u.halAmt;
    uint idx = (gid.y * u.width + gid.x) * 3u;
    if (u.isMono != 0u) {
      exposed[idx] += sc * 0.35f; exposed[idx + 1u] += sc * 0.35f; exposed[idx + 2u] += sc * 0.35f;
    } else {
      exposed[idx] += sc * 1.45f; exposed[idx + 1u] += sc * 0.26f; exposed[idx + 2u] += sc * 0.04f;
    }
  }

  kernel void k_mtf_h(
    device const float* exposed [[buffer(0)]],
    device float* tmp [[buffer(1)]],
    constant DevelopUniforms& u [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.width || gid.y >= u.height) return;
    int x = int(gid.x), w = int(u.width);
    int xm = max(0, x - u.mtfStep), xp = min(w - 1, x + u.mtfStep);
    uint row = gid.y * u.width;
    uint iL = (row + uint(xm)) * 3u, iC = (row + gid.x) * 3u, iR = (row + uint(xp)) * 3u;
    tmp[iC]      = 0.25f * exposed[iL]      + 0.50f * exposed[iC]      + 0.25f * exposed[iR];
    tmp[iC + 1u] = 0.25f * exposed[iL + 1u] + 0.50f * exposed[iC + 1u] + 0.25f * exposed[iR + 1u];
    tmp[iC + 2u] = 0.25f * exposed[iL + 2u] + 0.50f * exposed[iC + 2u] + 0.25f * exposed[iR + 2u];
  }

  kernel void k_mtf_v(
    device float* exposed [[buffer(0)]],
    device const float* tmp [[buffer(1)]],
    constant DevelopUniforms& u [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.width || gid.y >= u.height) return;
    int y = int(gid.y), h = int(u.height);
    int ym = max(0, y - u.mtfStep), yp = min(h - 1, y + u.mtfStep);
    uint iU = (uint(ym) * u.width + gid.x) * 3u;
    uint iC = (gid.y * u.width + gid.x) * 3u;
    uint iD = (uint(yp) * u.width + gid.x) * 3u;
    float bR = 0.25f * tmp[iU]      + 0.50f * tmp[iC]      + 0.25f * tmp[iD];
    float bG = 0.25f * tmp[iU + 1u] + 0.50f * tmp[iC + 1u] + 0.25f * tmp[iD + 1u];
    float bB = 0.25f * tmp[iU + 2u] + 0.50f * tmp[iC + 2u] + 0.25f * tmp[iD + 2u];
    exposed[iC]      = exposed[iC]      * (1.0f - u.mtfAlphaR) + bR * u.mtfAlphaR;
    exposed[iC + 1u] = exposed[iC + 1u] * (1.0f - u.mtfAlphaG) + bG * u.mtfAlphaG;
    exposed[iC + 2u] = exposed[iC + 2u] * (1.0f - u.mtfAlphaB) + bB * u.mtfAlphaB;
  }

  kernel void k_luma_map(
    device const float* exposed [[buffer(0)]],
    device float* luma [[buffer(1)]],
    constant DevelopUniforms& u [[buffer(2)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.width || gid.y >= u.height) return;
    uint p = gid.y * u.width + gid.x;
    uint idx = p * 3u;
    luma[p] = 0.25f * exposed[idx] + 0.62f * exposed[idx + 1u] + 0.13f * exposed[idx + 2u];
  }

  kernel void k_develop_final(
    device const float* exposed [[buffer(0)]],
    device const float* luma [[buffer(1)]],
    device const float* lumaAvg [[buffer(2)]],
    device const float* halExc [[buffer(3)]],
    device float* scanned [[buffer(4)]],
    device uchar* outRgba [[buffer(5)]],
    constant DevelopUniforms& u [[buffer(6)]],
    uint2 gid [[thread_position_in_grid]]
  ) {
    if (gid.x >= u.width || gid.y >= u.height) return;
    uint p = gid.y * u.width + gid.x;
    uint idx = p * 3u;
    float gx = float(gid.x) * u.coordScale;
    float gy = float(gid.y) * u.coordScale;
    float diff = clamp(luma[p] - lumaAvg[p], -0.45f, 0.45f);
    float adjBoost = 1.0f + diff * u.adjStrength;

    float eR = exposed[idx], eG = exposed[idx + 1u], eB = exposed[idx + 2u];
    float dR, dG, dB;

    if (u.isMono != 0u) {
      float panE = max(1e-5f, (u.pan0 * eR + u.pan1 * eG + u.pan2 * eB) * adjBoost);
      float gr = simCrystalNoisePhysical(gx, gy, 0, panE, u.effGrainAmt, u.effClump, u.shadowSup, u.crystalType, u.bleachedDyeCloud);
      float dev = developCurve(panE * (1.0f + gr), u, 1.0f, 1.0f);
      float toned = applyScannerGrade(dev, u.densityGain, u.contrastPow, u.baseFloor);
      dR = clamp(toned * u.paper0 * u.warmthR, 0.0f, 1.25f);
      dG = clamp(toned * u.paper1 * u.tintG, 0.0f, 1.25f);
      dB = clamp(toned * u.paper2 * u.warmthB, 0.0f, 1.25f);
    } else {
      float adjR = max(1e-5f, eR * adjBoost);
      float adjG = max(1e-5f, eG * adjBoost);
      float adjB = max(1e-5f, eB * adjBoost);
      float sh = simCrystalNoisePhysical(gx, gy, 17, (adjR + adjG + adjB) * 0.333f, u.effGrainAmt * 0.55f, u.effClump, u.shadowSup, u.crystalType, u.bleachedDyeCloud);
      float gR = sh + simCrystalNoisePhysical(gx, gy, 1, adjR, u.effGrainAmt * 0.62f, u.effClump, u.shadowSup, u.crystalType, u.bleachedDyeCloud);
      float gG = sh + simCrystalNoisePhysical(gx, gy, 2, adjG, u.effGrainAmt * 0.52f, u.effClump, u.shadowSup, u.crystalType, u.bleachedDyeCloud);
      float gB = sh + simCrystalNoisePhysical(gx, gy, 3, adjB, u.effGrainAmt * 0.72f, u.effClump, u.shadowSup, u.crystalType, u.bleachedDyeCloud);

      float hR = developCurve(adjR * (1.0f + gR), u, u.toeCh0, u.gamCh0);
      float hG = developCurve(adjG * (1.0f + gG), u, u.toeCh1, u.gamCh1);
      float hB = developCurve(adjB * (1.0f + gB), u, u.toeCh2, u.gamCh2);

      // Subtractive CMY Optical Density DIR Couplers
      float dC = -log10(max(0.004f, hR));
      float dM = -log10(max(0.004f, hG));
      float dY = -log10(max(0.004f, hB));
      float dAvg = (dC + dM + dY) * 0.33333334f;
      float dirBoost = 1.0f + u.dirCouplerStrength * max(0.0f, u.sat - 0.65f);
      float cR = pow(10.0f, -max(0.0f, dAvg + clamp((dC - dAvg) * dirBoost, -1.15f, 1.15f)));
      float cG = pow(10.0f, -max(0.0f, dAvg + clamp((dM - dAvg) * dirBoost, -1.15f, 1.15f)));
      float cB = pow(10.0f, -max(0.0f, dAvg + clamp((dY - dAvg) * dirBoost, -1.15f, 1.15f)));

      float mR = max(0.0f, u.scan0 * cR + u.scan1 * cG + u.scan2 * cB);
      float mG = max(0.0f, u.scan3 * cR + u.scan4 * cG + u.scan5 * cB);
      float mB = max(0.0f, u.scan6 * cR + u.scan7 * cG + u.scan8 * cB);

      float residSat = 1.0f + (u.sat - 1.0f) * 0.45f;
      if (abs(residSat - 1.0f) >= 0.001f) {
        float lm = 0.2126f * mR + 0.7152f * mG + 0.0722f * mB;
        mR = max(0.0f, lm + (mR - lm) * residSat);
        mG = max(0.0f, lm + (mG - lm) * residSat);
        mB = max(0.0f, lm + (mB - lm) * residSat);
      }

      float bR = applyScannerGrade(mR, u.densityGain, u.contrastPow, u.baseFloor) * u.warmthR;
      float bG = applyScannerGrade(mG, u.densityGain, u.contrastPow, u.baseFloor) * u.tintG;
      float bB = applyScannerGrade(mB, u.densityGain, u.contrastPow, u.baseFloor) * u.warmthB;

      float outLuma = clamp(0.2126f * bR + 0.7152f * bG + 0.0722f * bB, 0.0f, 1.2f);
      float smask = exp(-outLuma * 14.0f);
      float hmask = pow(clamp(max(0.0f, outLuma - 0.35f) / 0.65f, 0.0f, 1.0f), 1.5f);
      dR = max(0.0f, bR + smask * u.shadowTint0 + hmask * u.highlightTint0);
      dG = max(0.0f, bG + smask * u.shadowTint1 + hmask * u.highlightTint1);
      dB = max(0.0f, bB + smask * u.shadowTint2 + hmask * u.highlightTint2);
    }

    scanned[idx]      = dR;
    scanned[idx + 1u] = dG;
    scanned[idx + 2u] = dB;

    uchar rB = linToSrgbByte(dR);
    uchar gB = linToSrgbByte(dG);
    uchar bB = linToSrgbByte(dB);

    if (u.showOverlay != 0u) {
      if (dR >= 0.995f || dG >= 0.995f || dB >= 0.995f) {
        if (((gid.x + gid.y) & 3u) < 2u) { rB = 255; gB = 58; bB = 58; }
      } else {
        uint hx = min(u.hw - 1u, gid.x >> 1u);
        uint hy = min(u.hh - 1u, gid.y >> 1u);
        if (halExc[hy * u.hw + hx] > 0.08f && (((gid.x - gid.y) & 3u) == 0u)) {
          rB = 255; gB = 158; bB = 42;
        }
      }
    }

    uint outIdx = p * 4u;
    outRgba[outIdx]      = rB;
    outRgba[outIdx + 1u] = gB;
    outRgba[outIdx + 2u] = bB;
    outRgba[outIdx + 3u] = 255;
  }
  """
}
