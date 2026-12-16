@file:OptIn(kotlin.js.ExperimentalJsExport::class)

package com.halidelab.web

import com.halidelab.core.DevelopRecipeDto
import com.halidelab.core.DevelopTelemetryDto
import com.halidelab.core.DngRawDecoder
import com.halidelab.core.FilmStockCatalog
import com.halidelab.core.LinearBuffer
import com.halidelab.core.MicroscopeChannel
import com.halidelab.core.MicroscopeTelemetryDto
import com.halidelab.core.SilverHalideCoreEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.js.JsExport

external class Uint8Array : JsAny {
  val length: Int
}

external class Uint16Array : JsAny {
  val length: Int
}

external class Uint8ClampedArray : JsAny {
  val length: Int
}

private fun u8Get(arr: Uint8Array, i: Int): Int = js("arr[i]")
private fun u16Get(arr: Uint16Array, i: Int): Int = js("arr[i]")
private fun newUint8Array(len: Int): Uint8Array = js("new Uint8Array(len)")
private fun u8Set(arr: Uint8Array, i: Int, v: Int): Unit = js("arr[i] = v")
private fun newUint8ClampedArray(len: Int): Uint8ClampedArray = js("new Uint8ClampedArray(len)")
private fun clampedSet(arr: Uint8ClampedArray, i: Int, v: Int): Unit = js("arr[i] = v")

@Serializable
private data class LoadResultDto(
  val ok: Boolean,
  val width: Int = 0,
  val height: Int = 0,
  val isRaw: Boolean = false,
  val cameraModel: String = "",
  val error: String = "",
)

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private var activeBuffer: LinearBuffer? = null
private var lastDeveloped: SilverHalideCoreEngine.DevelopedFrame? = null
private var lastMicroTelemetry: MicroscopeTelemetryDto? = null

@JsExport
fun initCatalog(catalogJson: String): Int {
  return FilmStockCatalog.loadFromJson(catalogJson)
}

@JsExport
fun loadSrgbRgba(rgba: Uint8Array, width: Int, height: Int, cameraModel: String): String {
  val count = width * height
  val rgb = FloatArray(count * 3)
  var si = 0
  var di = 0
  for (p in 0 until count) {
    rgb[di] = SilverHalideCoreEngine.srgbToLinear(u8Get(rgba, si))
    rgb[di + 1] = SilverHalideCoreEngine.srgbToLinear(u8Get(rgba, si + 1))
    rgb[di + 2] = SilverHalideCoreEngine.srgbToLinear(u8Get(rgba, si + 2))
    si += 4
    di += 3
  }
  activeBuffer = LinearBuffer(width, height, rgb, isRaw = false, cameraModel = cameraModel)
  return json.encodeToString(LoadResultDto(ok = true, width = width, height = height, isRaw = false, cameraModel = cameraModel))
}

@JsExport
fun loadLinearRgb16(rgb16: Uint16Array, width: Int, height: Int, channels: Int, cameraModel: String): String {
  val count = width * height
  val rgb = FloatArray(count * 3)
  val inv = 1.0f / 65535.0f
  var si = 0
  var di = 0
  for (p in 0 until count) {
    rgb[di] = u16Get(rgb16, si) * inv
    rgb[di + 1] = u16Get(rgb16, si + 1) * inv
    rgb[di + 2] = u16Get(rgb16, si + 2) * inv
    si += channels
    di += 3
  }
  activeBuffer = LinearBuffer(width, height, rgb, isRaw = true, cameraModel = cameraModel)
  return json.encodeToString(LoadResultDto(ok = true, width = width, height = height, isRaw = true, cameraModel = cameraModel))
}

@JsExport
fun decodeDngBytes(bytes: Uint8Array, maxLongEdge: Int): String {
  val raw = ByteArray(bytes.length) { i -> u8Get(bytes, i).toByte() }
  val decoded = DngRawDecoder.decodeUncompressedDng(raw, maxLongEdge)
    ?: return json.encodeToString(LoadResultDto(ok = false, error = "Compressed or unsupported DNG layout"))
  activeBuffer = decoded
  return json.encodeToString(
    LoadResultDto(
      ok = true,
      width = decoded.width,
      height = decoded.height,
      isRaw = true,
      cameraModel = decoded.cameraModel,
    )
  )
}

@JsExport
fun extractRafPreviewBytes(bytes: Uint8Array): Uint8Array {
  val raw = ByteArray(bytes.length) { i -> u8Get(bytes, i).toByte() }
  val jpg = DngRawDecoder.extractRafEmbeddedJpeg(raw) ?: return newUint8Array(0)
  val out = newUint8Array(jpg.size)
  for (i in jpg.indices) {
    u8Set(out, i, jpg[i].toInt() and 0xFF)
  }
  return out
}

@JsExport
fun developActive(recipeJson: String): Uint8ClampedArray {
  val buf = activeBuffer ?: return newUint8ClampedArray(0)
  val recipe = json.decodeFromString<DevelopRecipeDto>(recipeJson)
  val frame = SilverHalideCoreEngine.develop(buf, recipe)
  lastDeveloped = frame
  val out = newUint8ClampedArray(frame.rgba.size)
  for (i in frame.rgba.indices) {
    clampedSet(out, i, frame.rgba[i].toInt() and 0xFF)
  }
  return out
}

@JsExport
fun getLastTelemetryJson(): String {
  val tel = lastDeveloped?.telemetry ?: DevelopTelemetryDto(0, 0, emptyList(), emptyList(), emptyList())
  return json.encodeToString(tel)
}

@JsExport
fun renderMicroscope(
  recipeJson: String,
  normX: Float,
  normY: Float,
  outSize: Int,
  zoomFactor: Float,
  channelKey: String,
): Uint8ClampedArray {
  val buf = activeBuffer ?: return newUint8ClampedArray(0)
  val recipe = json.decodeFromString<DevelopRecipeDto>(recipeJson)
  val ch = MicroscopeChannel.fromKey(channelKey)
  val frame = SilverHalideCoreEngine.renderMicroscope(buf, recipe, normX, normY, outSize, zoomFactor, ch)
  lastMicroTelemetry = frame.telemetry
  val out = newUint8ClampedArray(frame.rgba.size)
  for (i in frame.rgba.indices) {
    clampedSet(out, i, frame.rgba[i].toInt() and 0xFF)
  }
  return out
}

@JsExport
fun getMicroscopeTelemetryJson(): String {
  val tel = lastMicroTelemetry ?: MicroscopeTelemetryDto("MIDTONE · Zone V", 0, 1.0f, 0f, "T-GRAIN · DYE CLOUD")
  return json.encodeToString(tel)
}

@JsExport
fun exportLastAsTiff16(): Uint8Array {
  val frame = lastDeveloped ?: return newUint8Array(0)
  val tiff = DngRawDecoder.encodeTiff16Srgb(frame.width, frame.height, frame.linearRgb)
  val out = newUint8Array(tiff.size)
  for (i in tiff.indices) {
    u8Set(out, i, tiff[i].toInt() and 0xFF)
  }
  return out
}

fun main() {
  // Entrypoint required by binaries.executable(); functions are exported via @JsExport.
}
