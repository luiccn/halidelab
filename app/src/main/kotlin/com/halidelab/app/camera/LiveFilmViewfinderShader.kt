package com.halidelab.app.camera

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import com.halidelab.app.model.EmulsionProcess
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.OpticalFilter

/**
 * Real-time 60fps GPU film viewfinder shader using Android 13+ AGSL RuntimeShader.
 * Approximates the active FilmStock + OpticalFilter (spectral matrix, two-stage sensitometry,
 * subtractive CMY DIR density, monochrome panchromatic response, shadow/highlight toning, and
 * subtle crimson halation bloom) directly on the live Camera2 TextureView!
 */
object LiveFilmViewfinderShader {

  private const val AGSL_SOURCE = """
    uniform shader inputImage;
    uniform float isMono;
    uniform float isE6;
    uniform float negGamma;
    uniform float paperGamma;
    uniform float toe;
    uniform float shoulder;
    uniform float sat;
    uniform float dirStrength;
    uniform float baseFloor;
    uniform float halThresh;
    uniform float halInt;

    uniform float3 filterRgb;
    uniform float3 specR;
    uniform float3 specG;
    uniform float3 specB;
    uniform float3 scanR;
    uniform float3 scanG;
    uniform float3 scanB;
    uniform float3 toeCh;
    uniform float3 gamCh;
    uniform float3 panW;
    uniform float3 paperTone;
    uniform float3 shadowTint;
    uniform float3 highlightTint;

    float3 srgbToLin(float3 c) {
      return pow(clamp(c, 0.0, 1.0), float3(2.2));
    }

    float3 linToSrgb(float3 c) {
      float3 x = clamp(c, 0.0, 1.0);
      return pow(x, float3(1.0 / 2.2));
    }

    float devCurve(float exposure, float toeMult, float gamMult) {
      float e = max(1e-5, exposure);
      float u = log(e + 0.0018) * 0.43429448 + 0.7447;
      float t = toe * toeMult;
      float sh = u > 0.0 ? (0.72 + shoulder * 0.34) : 1.0;
      if (isE6 > 0.5) {
        float centered = (u / sh) * (negGamma * gamMult * 1.12);
        return centered >= 0.0
          ? clamp(0.18 + 0.85 * (1.0 - exp(-centered * 1.28)), 0.0, 1.15)
          : clamp(0.18 * exp(centered * (1.42 + t * 0.72)), 0.0, 1.15);
      } else {
        float negLog = 2.35 * negGamma * gamMult * (u / sh);
        float negD = 1.0 / (1.0 + exp(-negLog));
        float pc = (negD - 0.50) * paperGamma * 2.15;
        return pc >= 0.0
          ? clamp(0.18 + 0.84 * (1.0 - exp(-pc * 1.16)), 0.0, 1.15)
          : clamp(0.18 * exp(pc * (1.85 + t * 1.25)), 0.0, 1.15);
      }
    }

    half4 main(float2 coord) {
      float3 rawSrgb = inputImage.eval(coord).rgb;
      float3 lin = srgbToLin(rawSrgb) * filterRgb;

      // Subtle 4-tap live halation bloom for remjet-less cinema stocks
      float3 bloom = float3(0.0);
      if (halInt > 0.35 && isMono < 0.5) {
        float3 s1 = srgbToLin(inputImage.eval(coord + float2(7.0, 0.0)).rgb);
        float3 s2 = srgbToLin(inputImage.eval(coord + float2(-7.0, 0.0)).rgb);
        float3 s3 = srgbToLin(inputImage.eval(coord + float2(0.0, 7.0)).rgb);
        float3 s4 = srgbToLin(inputImage.eval(coord + float2(0.0, -7.0)).rgb);
        float3 avgN = (s1 + s2 + s3 + s4) * 0.25;
        float en = dot(avgN, float3(0.58, 0.34, 0.08));
        float ov = max(0.0, en - min(0.75, halThresh * 0.85));
        bloom = float3(ov * 1.25, ov * 0.22, ov * 0.03) * halInt;
      }

      float3 e = max(float3(1e-5), float3(
        dot(specR, lin),
        dot(specG, lin),
        dot(specB, lin)
      ) + bloom);

      float3 outLin;
      if (isMono > 0.5) {
        float panE = max(1e-5, dot(panW, e));
        float d = max(baseFloor, devCurve(panE, 1.0, 1.0));
        outLin = clamp(d * paperTone, 0.0, 1.2);
      } else {
        float3 h = float3(
          devCurve(e.r, toeCh.r, gamCh.r),
          devCurve(e.g, toeCh.g, gamCh.g),
          devCurve(e.b, toeCh.b, gamCh.b)
        );
        // Subtractive CMY optical density DIR couplers
        float3 dens = -log(max(float3(0.002), h)) * 0.43429448;
        float dAvg = (dens.r + dens.g + dens.b) * 0.33333334;
        float dirB = 1.0 + dirStrength * max(0.0, sat - 0.65);
        float3 dens2 = max(float3(0.0), float3(dAvg) + (dens - float3(dAvg)) * dirB);
        float3 c = pow(float3(10.0), -dens2);

        float3 m = max(float3(0.0), float3(
          dot(scanR, c),
          dot(scanG, c),
          dot(scanB, c)
        ));
        float residSat = 1.0 + (sat - 1.0) * 0.45;
        float lm = dot(m, float3(0.2126, 0.7152, 0.0722));
        m = max(float3(baseFloor), float3(lm) + (m - float3(lm)) * residSat);

        float ol = clamp(dot(m, float3(0.2126, 0.7152, 0.0722)), 0.0, 1.2);
        float smask = exp(-ol * 14.0);
        float hmask = pow(clamp(max(0.0, ol - 0.35) / 0.65, 0.0, 1.0), 1.5);
        outLin = max(float3(0.0), m + smask * shadowTint + hmask * highlightTint);
      }

      return half4(half3(linToSrgb(outLin)), half(1.0));
    }
  """

  fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  fun createRenderEffect(stock: FilmStock, filter: OpticalFilter): RenderEffect {
    val shader = RuntimeShader(AGSL_SOURCE)
    shader.setFloatUniform("isMono", if (stock.isMonochrome) 1f else 0f)
    shader.setFloatUniform("isE6", if (stock.process == EmulsionProcess.E6_SLIDE) 1f else 0f)
    shader.setFloatUniform("negGamma", stock.negGamma)
    shader.setFloatUniform("paperGamma", stock.paperGamma)
    shader.setFloatUniform("toe", stock.toeStrength)
    shader.setFloatUniform("shoulder", stock.shoulderStrength)
    shader.setFloatUniform("sat", stock.saturationBoost)
    shader.setFloatUniform("dirStrength", stock.dirCouplerStrength)
    shader.setFloatUniform("baseFloor", stock.baseFloor)
    shader.setFloatUniform("halThresh", stock.halationThreshold)
    shader.setFloatUniform("halInt", stock.halationIntensity)

    shader.setFloatUniform("filterRgb", filter.rgbR, filter.rgbG, filter.rgbB)
    val sm = stock.spectralMatrix
    shader.setFloatUniform("specR", sm[0], sm[1], sm[2])
    shader.setFloatUniform("specG", sm[3], sm[4], sm[5])
    shader.setFloatUniform("specB", sm[6], sm[7], sm[8])

    val sc = stock.scannerMatrix
    shader.setFloatUniform("scanR", sc[0], sc[1], sc[2])
    shader.setFloatUniform("scanG", sc[3], sc[4], sc[5])
    shader.setFloatUniform("scanB", sc[6], sc[7], sc[8])

    shader.setFloatUniform("toeCh", stock.channelToe[0], stock.channelToe[1], stock.channelToe[2])
    shader.setFloatUniform("gamCh", stock.channelGamma[0], stock.channelGamma[1], stock.channelGamma[2])
    shader.setFloatUniform("panW", stock.monochromeWeights[0], stock.monochromeWeights[1], stock.monochromeWeights[2])
    shader.setFloatUniform("paperTone", stock.monochromePaperTone[0], stock.monochromePaperTone[1], stock.monochromePaperTone[2])
    shader.setFloatUniform("shadowTint", stock.shadowTintRgb[0], stock.shadowTintRgb[1], stock.shadowTintRgb[2])
    shader.setFloatUniform("highlightTint", stock.highlightTintRgb[0], stock.highlightTintRgb[1], stock.highlightTintRgb[2])

    return RenderEffect.createRuntimeShaderEffect(shader, "inputImage")
  }
}
