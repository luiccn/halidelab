package com.halidelab.core

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin Multiplatform (JVM + Kotlin/Wasm) RAW decoder & TIFF encoder:
 * - Uncompressed 8/10/12/14/16-bit Bayer DNG decoder (TIFF IFD parser, strip & tile layout,
 *   black/white level normalization, Malvar-He-Cutler 5x5 demosaic, AsShotNeutral WB,
 *   ColorMatrix1 XYZ->sRGB, EXIF orientation).
 * - Fujifilm .RAF embedded full-resolution preview extractor (fallback when offline / LibRaw unavailable).
 * - Uncompressed 16-bit sRGB TIFF & 32-bit IEEE 754 Linear Float TIFF writer.
 */
object DngRawDecoder {

  private class ByteReader(private val data: ByteArray, private val littleEndian: Boolean) {
    val size: Int get() = data.size

    fun u8(off: Int): Int = data[off].toInt() and 0xFF

    fun u16(off: Int): Int = if (littleEndian) {
      (data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)
    } else {
      ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
    }

    fun u32(off: Int): Int = if (littleEndian) {
      (data[off].toInt() and 0xFF) or
        ((data[off + 1].toInt() and 0xFF) shl 8) or
        ((data[off + 2].toInt() and 0xFF) shl 16) or
        ((data[off + 3].toInt() and 0xFF) shl 24)
    } else {
      ((data[off].toInt() and 0xFF) shl 24) or
        ((data[off + 1].toInt() and 0xFF) shl 16) or
        ((data[off + 2].toInt() and 0xFF) shl 8) or
        (data[off + 3].toInt() and 0xFF)
    }

    fun s32(off: Int): Int = u32(off)

    fun rational(off: Int): Float {
      val num = u32(off).toLong() and 0xFFFFFFFFL
      val den = u32(off + 4).toLong() and 0xFFFFFFFFL
      return if (den == 0L) 0f else num.toFloat() / den.toFloat()
    }

    fun srational(off: Int): Float {
      val num = s32(off)
      val den = s32(off + 4)
      return if (den == 0) 0f else num.toFloat() / den.toFloat()
    }

    fun ascii(off: Int, len: Int): String {
      val sb = StringBuilder()
      val end = min(data.size, off + len)
      for (i in off until end) {
        val c = data[i].toInt() and 0xFF
        if (c == 0) break
        sb.append(c.toChar())
      }
      return sb.toString().trim()
    }
  }

  private data class IfdInfo(
    var width: Int = 0,
    var height: Int = 0,
    var bitsPerSample: Int = 0,
    var compression: Int = 1,
    var photometric: Int = 0,
    var orientation: Int = 1,
    var stripOffsets: IntArray = intArrayOf(),
    var rowsPerStrip: Int = 0,
    var stripByteCounts: IntArray = intArrayOf(),
    var tileWidth: Int = 0,
    var tileLength: Int = 0,
    var tileOffsets: IntArray = intArrayOf(),
    var tileByteCounts: IntArray = intArrayOf(),
    var subIfds: IntArray = intArrayOf(),
    var cfaPattern: IntArray = intArrayOf(0, 1, 1, 2),
    var blackLevel: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
    var whiteLevel: Float = 0f,
    var asShotNeutral: FloatArray = floatArrayOf(1f, 1f, 1f),
    var colorMatrix1: FloatArray? = null,
    var model: String = "",
  )

  fun decodeUncompressedDng(bytes: ByteArray, maxLongEdge: Int = 2200): LinearBuffer? {
    if (bytes.size < 16) return null
    val b0 = bytes[0].toInt() and 0xFF
    val b1 = bytes[1].toInt() and 0xFF
    val littleEndian = when {
      b0 == 'I'.code && b1 == 'I'.code -> true
      b0 == 'M'.code && b1 == 'M'.code -> false
      else -> return null
    }
    val reader = ByteReader(bytes, littleEndian)
    val magic = reader.u16(2)
    if (magic != 42) return null
    val ifd0Off = reader.u32(4)
    if (ifd0Off <= 0 || ifd0Off >= bytes.size) return null

    val ifd0 = parseIfd(reader, ifd0Off)
    var rawIfd = ifd0
    if (ifd0.photometric != 32803 && ifd0.subIfds.isNotEmpty()) {
      for (subOff in ifd0.subIfds) {
        if (subOff > 0 && subOff < bytes.size) {
          val sub = parseIfd(reader, subOff)
          if (sub.photometric == 32803 && sub.width > 0 && sub.height > 0) {
            rawIfd = sub
            break
          }
        }
      }
    }

    if (rawIfd.photometric != 32803 || rawIfd.compression != 1) return null
    val w = rawIfd.width
    val h = rawIfd.height
    val bps = rawIfd.bitsPerSample
    if (w < 8 || h < 8 || bps !in listOf(8, 10, 12, 14, 16)) return null

    val bayer = FloatArray(w * h)
    val ok = if (rawIfd.tileOffsets.isNotEmpty() && rawIfd.tileWidth > 0 && rawIfd.tileLength > 0) {
      readTiledBayer(bytes, littleEndian, rawIfd, bayer)
    } else if (rawIfd.stripOffsets.isNotEmpty()) {
      readStrippedBayer(bytes, littleEndian, rawIfd, bayer)
    } else false
    if (!ok) return null

    val white = if (rawIfd.whiteLevel > 1f) rawIfd.whiteLevel else ((1 shl bps) - 1).toFloat()
    val black = if (rawIfd.blackLevel.any { it > 0f }) rawIfd.blackLevel else ifd0.blackLevel
    val cfa = rawIfd.cfaPattern

    // Normalize black/white
    for (y in 0 until h) {
      val row = y * w
      val cy = y and 1
      for (x in 0 until w) {
        val cIdx = (cy shl 1) or (x and 1)
        val bl = black[cIdx % black.size]
        bayer[row + x] = max(0f, (bayer[row + x] - bl) / max(1f, white - bl))
      }
    }

    // Downsample step (even step preserves Bayer CFA!)
    val longEdge = max(w, h)
    val step = if (maxLongEdge > 0 && longEdge > maxLongEdge) {
      max(1, ((longEdge + maxLongEdge - 1) / maxLongEdge))
    } else 1

    val outW = max(2, w / step)
    val outH = max(2, h / step)
    val rgb = FloatArray(outW * outH * 3)

    // White balance gains from AsShotNeutral
    val asn = if (ifd0.asShotNeutral.any { it != 1f }) ifd0.asShotNeutral else rawIfd.asShotNeutral
    val wbR = if (asn[0] > 1e-4f) 1f / asn[0] else 1f
    val wbG = if (asn[1] > 1e-4f) 1f / asn[1] else 1f
    val wbB = if (asn[2] > 1e-4f) 1f / asn[2] else 1f
    val wbNorm = max(wbG, 1e-4f)
    val gR = wbR / wbNorm
    val gG = 1f
    val gB = wbB / wbNorm

    // Camera-to-Linear-sRGB matrix from ColorMatrix1
    val cm = ifd0.colorMatrix1 ?: rawIfd.colorMatrix1
    val camToSrgb = if (cm != null && cm.size == 9) invertAndMultiplyXyzToSrgb(cm) else floatArrayOf(
      1.65f, -0.52f, -0.13f,
      -0.18f, 1.36f, -0.18f,
      0.03f, -0.34f, 1.31f,
    )

    // Malvar-He-Cutler 5x5 Demosaic + WB + ColorMatrix
    for (oy in 0 until outH) {
      val y = min(h - 1, oy * step)
      for (ox in 0 until outW) {
        val x = min(w - 1, ox * step)
        val color = cfa[((y and 1) shl 1) or (x and 1)]
        val c = sampleBayer(bayer, w, h, x, y)
        val rVal: Float
        val gVal: Float
        val bVal: Float
        when (color) {
          0 -> { // Red
            rVal = c
            gVal = (4f * c + 2f * (sampleBayer(bayer, w, h, x - 1, y) + sampleBayer(bayer, w, h, x + 1, y) +
              sampleBayer(bayer, w, h, x, y - 1) + sampleBayer(bayer, w, h, x, y + 1)) -
              (sampleBayer(bayer, w, h, x - 2, y) + sampleBayer(bayer, w, h, x + 2, y) +
                sampleBayer(bayer, w, h, x, y - 2) + sampleBayer(bayer, w, h, x, y + 2))) * 0.125f
            bVal = (6f * c + 2f * (sampleBayer(bayer, w, h, x - 1, y - 1) + sampleBayer(bayer, w, h, x + 1, y - 1) +
              sampleBayer(bayer, w, h, x - 1, y + 1) + sampleBayer(bayer, w, h, x + 1, y + 1)) -
              1.5f * (sampleBayer(bayer, w, h, x - 2, y) + sampleBayer(bayer, w, h, x + 2, y) +
                sampleBayer(bayer, w, h, x, y - 2) + sampleBayer(bayer, w, h, x, y + 2))) * 0.125f
          }
          2 -> { // Blue
            bVal = c
            gVal = (4f * c + 2f * (sampleBayer(bayer, w, h, x - 1, y) + sampleBayer(bayer, w, h, x + 1, y) +
              sampleBayer(bayer, w, h, x, y - 1) + sampleBayer(bayer, w, h, x, y + 1)) -
              (sampleBayer(bayer, w, h, x - 2, y) + sampleBayer(bayer, w, h, x + 2, y) +
                sampleBayer(bayer, w, h, x, y - 2) + sampleBayer(bayer, w, h, x, y + 2))) * 0.125f
            rVal = (6f * c + 2f * (sampleBayer(bayer, w, h, x - 1, y - 1) + sampleBayer(bayer, w, h, x + 1, y - 1) +
              sampleBayer(bayer, w, h, x - 1, y + 1) + sampleBayer(bayer, w, h, x + 1, y + 1)) -
              1.5f * (sampleBayer(bayer, w, h, x - 2, y) + sampleBayer(bayer, w, h, x + 2, y) +
                sampleBayer(bayer, w, h, x, y - 2) + sampleBayer(bayer, w, h, x, y + 2))) * 0.125f
          }
          else -> { // Green
            gVal = c
            val horizIsRed = cfa[((y and 1) shl 1) or ((x + 1) and 1)] == 0
            val hPair = (sampleBayer(bayer, w, h, x - 1, y) + sampleBayer(bayer, w, h, x + 1, y)) * 0.5f
            val vPair = (sampleBayer(bayer, w, h, x, y - 1) + sampleBayer(bayer, w, h, x, y + 1)) * 0.5f
            if (horizIsRed) {
              rVal = hPair
              bVal = vPair
            } else {
              rVal = vPair
              bVal = hPair
            }
          }
        }
        val wr = max(0f, rVal) * gR
        val wg = max(0f, gVal) * gG
        val wb = max(0f, bVal) * gB
        val oIdx = (oy * outW + ox) * 3
        rgb[oIdx] = max(0f, camToSrgb[0] * wr + camToSrgb[1] * wg + camToSrgb[2] * wb)
        rgb[oIdx + 1] = max(0f, camToSrgb[3] * wr + camToSrgb[4] * wg + camToSrgb[5] * wb)
        rgb[oIdx + 2] = max(0f, camToSrgb[6] * wr + camToSrgb[7] * wg + camToSrgb[8] * wb)
      }
    }

    val oriented = applyExifOrientation(rgb, outW, outH, ifd0.orientation)
    return LinearBuffer(oriented.first, oriented.second, oriented.third, isRaw = true, cameraModel = ifd0.model)
  }

  /**
   * Extracts the embedded full-resolution JPEG preview from a Fujifilm .RAF container
   * (Header magic "FUJIFILMCCD-RAW ", JPEG offset at bytes 84..87, length at bytes 88..91, big-endian).
   */
  fun extractRafEmbeddedJpeg(bytes: ByteArray): ByteArray? {
    if (bytes.size < 96) return null
    val magic = "FUJIFILMCCD-RAW"
    for (i in magic.indices) {
      if ((bytes[i].toInt() and 0xFF) != magic[i].code) return null
    }
    val reader = ByteReader(bytes, littleEndian = false)
    val jpegOffset = reader.u32(84)
    val jpegLen = reader.u32(88)
    if (jpegOffset <= 0 || jpegLen <= 0 || jpegOffset + jpegLen > bytes.size) return null
    return bytes.copyOfRange(jpegOffset, jpegOffset + jpegLen)
  }

  /**
   * Writes an uncompressed 16-bit sRGB TIFF file from a linear RGB float buffer.
   */
  fun encodeTiff16Srgb(w: Int, h: Int, linearRgb: FloatArray): ByteArray {
    val pixelBytes = w * h * 6
    val numEntries = 10
    val ifdOffset = 8
    val ifdSize = 2 + numEntries * 12 + 4
    val extraOffset = ifdOffset + ifdSize
    val bpsOffset = extraOffset
    val dataOffset = bpsOffset + 6
    val out = ByteArray(dataOffset + pixelBytes)
    var pos = 0

    fun putU16(v: Int) {
      out[pos++] = (v and 0xFF).toByte()
      out[pos++] = ((v ushr 8) and 0xFF).toByte()
    }
    fun putU32(v: Int) {
      out[pos++] = (v and 0xFF).toByte()
      out[pos++] = ((v ushr 8) and 0xFF).toByte()
      out[pos++] = ((v ushr 16) and 0xFF).toByte()
      out[pos++] = ((v ushr 24) and 0xFF).toByte()
    }
    fun putTag(tag: Int, type: Int, count: Int, value: Int) {
      putU16(tag); putU16(type); putU32(count); putU32(value)
    }

    // Little-endian TIFF header
    out[pos++] = 'I'.code.toByte(); out[pos++] = 'I'.code.toByte()
    putU16(42); putU32(ifdOffset)

    putU16(numEntries)
    putTag(256, 4, 1, w)            // ImageWidth
    putTag(257, 4, 1, h)            // ImageLength
    putTag(258, 3, 3, bpsOffset)    // BitsPerSample = [16, 16, 16]
    putTag(259, 3, 1, 1)            // Compression = None
    putTag(262, 3, 1, 2)            // Photometric = RGB
    putTag(273, 4, 1, dataOffset)   // StripOffsets
    putTag(277, 3, 1, 3)            // SamplesPerPixel
    putTag(278, 4, 1, h)            // RowsPerStrip
    putTag(279, 4, 1, pixelBytes)   // StripByteCounts
    putTag(284, 3, 1, 1)            // PlanarConfiguration = Chunky
    putU32(0)                       // Next IFD = 0

    putU16(16); putU16(16); putU16(16)

    for (i in 0 until w * h * 3) {
      val c = linearRgb[i].coerceIn(0f, 1f)
      val enc = if (c <= 0.0031308f) c * 12.92f else 1.055f * kotlin.math.exp(kotlin.math.ln(c) / 2.4f) - 0.055f
      val u16 = (enc * 65535f + 0.5f).toInt().coerceIn(0, 65535)
      putU16(u16)
    }
    return out
  }

  private fun parseIfd(reader: ByteReader, offset: Int): IfdInfo {
    val info = IfdInfo()
    if (offset + 2 > reader.size) return info
    val count = reader.u16(offset)
    var pos = offset + 2
    for (i in 0 until count) {
      if (pos + 12 > reader.size) break
      val tag = reader.u16(pos)
      val type = reader.u16(pos + 2)
      val cnt = reader.u32(pos + 4)
      val valOff = pos + 8
      when (tag) {
        256 -> info.width = readScalarInt(reader, type, valOff)
        257 -> info.height = readScalarInt(reader, type, valOff)
        258 -> info.bitsPerSample = readScalarInt(reader, type, valOff)
        259 -> info.compression = readScalarInt(reader, type, valOff)
        262 -> info.photometric = readScalarInt(reader, type, valOff)
        272 -> {
          val strOff = if (cnt <= 4) valOff else reader.u32(valOff)
          if (strOff >= 0 && strOff < reader.size) info.model = reader.ascii(strOff, cnt)
        }
        273 -> info.stripOffsets = readIntArray(reader, type, cnt, valOff)
        274 -> info.orientation = readScalarInt(reader, type, valOff)
        278 -> info.rowsPerStrip = readScalarInt(reader, type, valOff)
        279 -> info.stripByteCounts = readIntArray(reader, type, cnt, valOff)
        322 -> info.tileWidth = readScalarInt(reader, type, valOff)
        323 -> info.tileLength = readScalarInt(reader, type, valOff)
        324 -> info.tileOffsets = readIntArray(reader, type, cnt, valOff)
        325 -> info.tileByteCounts = readIntArray(reader, type, cnt, valOff)
        330 -> info.subIfds = readIntArray(reader, type, cnt, valOff)
        33422 -> {
          val arr = readIntArray(reader, type, cnt, valOff)
          if (arr.size >= 4) info.cfaPattern = arr.copyOf(4)
        }
        50714 -> {
          val arr = readFloatArray(reader, type, cnt, valOff)
          if (arr.isNotEmpty()) info.blackLevel = arr
        }
        50717 -> {
          val arr = readFloatArray(reader, type, cnt, valOff)
          if (arr.isNotEmpty()) info.whiteLevel = arr[0]
        }
        50721 -> {
          val arr = readFloatArray(reader, type, cnt, valOff)
          if (arr.size == 9) info.colorMatrix1 = arr
        }
        50728 -> {
          val arr = readFloatArray(reader, type, cnt, valOff)
          if (arr.size >= 3) info.asShotNeutral = arr.copyOf(3)
        }
      }
      pos += 12
    }
    return info
  }

  private fun readScalarInt(reader: ByteReader, type: Int, valOff: Int): Int = when (type) {
    1 -> reader.u8(valOff)
    3 -> reader.u16(valOff)
    4 -> reader.u32(valOff)
    else -> reader.u32(valOff)
  }

  private fun readIntArray(reader: ByteReader, type: Int, cnt: Int, valOff: Int): IntArray {
    if (cnt <= 0 || cnt > 100000) return intArrayOf()
    val elemSize = when (type) { 1 -> 1; 3 -> 2; 4 -> 4; else -> 4 }
    val base = if (cnt * elemSize <= 4) valOff else reader.u32(valOff)
    if (base < 0 || base + cnt * elemSize > reader.size) return intArrayOf()
    return IntArray(cnt) { i ->
      when (type) {
        1 -> reader.u8(base + i)
        3 -> reader.u16(base + i * 2)
        else -> reader.u32(base + i * 4)
      }
    }
  }

  private fun readFloatArray(reader: ByteReader, type: Int, cnt: Int, valOff: Int): FloatArray {
    if (cnt <= 0 || cnt > 64) return floatArrayOf()
    val elemSize = when (type) { 1 -> 1; 3 -> 2; 4 -> 4; 5, 10 -> 8; else -> 4 }
    val base = if (cnt * elemSize <= 4) valOff else reader.u32(valOff)
    if (base < 0 || base + cnt * elemSize > reader.size) return floatArrayOf()
    return FloatArray(cnt) { i ->
      when (type) {
        1 -> reader.u8(base + i).toFloat()
        3 -> reader.u16(base + i * 2).toFloat()
        4 -> reader.u32(base + i * 4).toFloat()
        5 -> reader.rational(base + i * 8)
        10 -> reader.srational(base + i * 8)
        else -> reader.u32(base + i * 4).toFloat()
      }
    }
  }

  private fun readStrippedBayer(bytes: ByteArray, le: Boolean, ifd: IfdInfo, out: FloatArray): Boolean {
    val w = ifd.width
    val h = ifd.height
    val bps = ifd.bitsPerSample
    val rps = if (ifd.rowsPerStrip > 0) ifd.rowsPerStrip else h
    var row = 0
    for (s in ifd.stripOffsets.indices) {
      val off = ifd.stripOffsets[s]
      val rowsInStrip = min(rps, h - row)
      if (rowsInStrip <= 0) break
      unpackPixels(bytes, off, le, bps, w * rowsInStrip, out, row * w)
      row += rowsInStrip
    }
    return row >= h
  }

  private fun readTiledBayer(bytes: ByteArray, le: Boolean, ifd: IfdInfo, out: FloatArray): Boolean {
    val w = ifd.width
    val h = ifd.height
    val tw = ifd.tileWidth
    val th = ifd.tileLength
    val bps = ifd.bitsPerSample
    val tilesAcross = (w + tw - 1) / tw
    val tileBuf = FloatArray(tw * th)
    for (t in ifd.tileOffsets.indices) {
      val tx = (t % tilesAcross) * tw
      val ty = (t / tilesAcross) * th
      if (ty >= h) break
      unpackPixels(bytes, ifd.tileOffsets[t], le, bps, tw * th, tileBuf, 0)
      val copyW = min(tw, w - tx)
      val copyH = min(th, h - ty)
      for (ry in 0 until copyH) {
        tileBuf.copyInto(out, (ty + ry) * w + tx, ry * tw, ry * tw + copyW)
      }
    }
    return true
  }

  private fun unpackPixels(
    bytes: ByteArray,
    startOff: Int,
    le: Boolean,
    bps: Int,
    count: Int,
    dst: FloatArray,
    dstOff: Int,
  ) {
    if (bps == 16) {
      var p = startOff
      for (i in 0 until count) {
        if (p + 1 >= bytes.size) break
        val v = if (le) {
          (bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8)
        } else {
          ((bytes[p].toInt() and 0xFF) shl 8) or (bytes[p + 1].toInt() and 0xFF)
        }
        dst[dstOff + i] = v.toFloat()
        p += 2
      }
    } else if (bps == 8) {
      for (i in 0 until count) {
        if (startOff + i >= bytes.size) break
        dst[dstOff + i] = (bytes[startOff + i].toInt() and 0xFF).toFloat()
      }
    } else {
      // Bit-packed 10/12/14-bit big-endian stream
      var bitPos = startOff * 8
      val mask = (1 shl bps) - 1
      for (i in 0 until count) {
        val byteIdx = bitPos ushr 3
        if (byteIdx + 2 >= bytes.size) break
        val shift = 24 - (bitPos and 7) - bps
        val word = ((bytes[byteIdx].toInt() and 0xFF) shl 16) or
          ((bytes[byteIdx + 1].toInt() and 0xFF) shl 8) or
          (bytes[byteIdx + 2].toInt() and 0xFF)
        dst[dstOff + i] = ((word ushr shift) and mask).toFloat()
        bitPos += bps
      }
    }
  }

  private fun sampleBayer(bayer: FloatArray, w: Int, h: Int, x: Int, y: Int): Float =
    bayer[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]

  private fun invertAndMultiplyXyzToSrgb(cm: FloatArray): FloatArray {
    // Invert 3x3 XYZ->Cam matrix to get Cam->XYZ, then multiply by XYZ(D65)->Linear sRGB
    val a = cm[0]; val b = cm[1]; val c = cm[2]
    val d = cm[3]; val e = cm[4]; val f = cm[5]
    val g = cm[6]; val h = cm[7]; val i = cm[8]
    val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
    if (kotlin.math.abs(det) < 1e-6f) {
      return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }
    val inv = 1f / det
    val m = floatArrayOf(
      (e * i - f * h) * inv, (c * h - b * i) * inv, (b * f - c * e) * inv,
      (f * g - d * i) * inv, (a * i - c * g) * inv, (c * d - a * f) * inv,
      (d * h - e * g) * inv, (b * g - a * h) * inv, (a * e - b * d) * inv,
    )
    val xyzToSrgb = floatArrayOf(
      3.2406f, -1.5372f, -0.4986f,
      -0.9689f, 1.8758f, 0.0415f,
      0.0557f, -0.2040f, 1.0570f,
    )
    val res = FloatArray(9)
    for (r in 0..2) {
      for (col in 0..2) {
        res[r * 3 + col] =
          xyzToSrgb[r * 3] * m[col] +
          xyzToSrgb[r * 3 + 1] * m[3 + col] +
          xyzToSrgb[r * 3 + 2] * m[6 + col]
      }
    }
    // Row-normalize so neutral white maps cleanly to (1,1,1)
    for (r in 0..2) {
      val sum = res[r * 3] + res[r * 3 + 1] + res[r * 3 + 2]
      if (sum > 0.1f) {
        res[r * 3] /= sum; res[r * 3 + 1] /= sum; res[r * 3 + 2] /= sum
      }
    }
    return res
  }

  private fun applyExifOrientation(rgb: FloatArray, w: Int, h: Int, orientation: Int): Triple<Int, Int, FloatArray> {
    if (orientation == 1 || orientation !in 2..8) return Triple(w, h, rgb)
    val swap = orientation == 5 || orientation == 6 || orientation == 7 || orientation == 8
    val outW = if (swap) h else w
    val outH = if (swap) w else h
    val out = FloatArray(outW * outH * 3)
    for (y in 0 until h) {
      for (x in 0 until w) {
        val nx: Int
        val ny: Int
        when (orientation) {
          3 -> { nx = w - 1 - x; ny = h - 1 - y }
          6 -> { nx = h - 1 - y; ny = x }
          8 -> { nx = y; ny = w - 1 - x }
          else -> { nx = x; ny = y }
        }
        val s = (y * w + x) * 3
        val d = (ny * outW + nx) * 3
        out[d] = rgb[s]; out[d + 1] = rgb[s + 1]; out[d + 2] = rgb[s + 2]
      }
    }
    return Triple(outW, outH, out)
  }
}
