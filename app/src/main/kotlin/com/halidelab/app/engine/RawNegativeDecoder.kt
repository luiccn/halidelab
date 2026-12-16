package com.halidelab.app.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Decodes RAW negatives (.dng) and standard photographs into linear scene-referred
 * 32-bit floating-point [LinearImage] buffers.
 *
 * - For uncompressed 8/10/12/14/16-bit Bayer DNG files (such as Android Camera2 DngCreator output),
 *   parses the TIFF/DNG IFDs directly, subtracts black level, applies Malvar-He-Cutler 5x5
 *   linear Bayer demosaicing, white-balances via AsShotNeutral, transforms through ColorMatrix1
 *   into linear sRGB, and preserves true >1.0 HDR highlight headroom.
 * - For compressed DNGs (Apple ProRAW, Lossless JPEG DNG) or standard JPEG/PNG/HEIF files,
 *   uses Android's ImageDecoder/BitmapFactory with EXIF orientation and inverse sRGB linearization
 *   with highlight headroom reconstruction.
 */
object RawNegativeDecoder {

  fun decodeToLinear(file: File, maxLongEdge: Int = 2800): LinearImage {
    val ext = file.extension.lowercase()
    if (ext == "dng" || ext == "tif" || ext == "tiff") {
      runCatching {
        parseUncompressedBayerDng(file, maxLongEdge)
      }.getOrNull()?.let { return it }
    }
    return decodeViaAndroidImageDecoder(file, maxLongEdge, isRawHint = ext == "dng")
  }

  private fun decodeViaAndroidImageDecoder(
    file: File,
    maxLongEdge: Int,
    isRawHint: Boolean,
  ): LinearImage {
    val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
    val tiffMeta = if (isRawHint || file.extension.lowercase() in setOf("dng", "tif", "tiff")) {
      runCatching { readTiffDimensionsAndOrientation(file) }.getOrNull()
    } else null

    val exifOrientation = exif?.getAttributeInt(
      ExifInterface.TAG_ORIENTATION,
      ExifInterface.ORIENTATION_UNDEFINED,
    ) ?: ExifInterface.ORIENTATION_UNDEFINED
    val orientation = when {
      tiffMeta != null && tiffMeta.orientation != ExifInterface.ORIENTATION_UNDEFINED -> tiffMeta.orientation
      exifOrientation != ExifInterface.ORIENTATION_UNDEFINED -> exifOrientation
      else -> ExifInterface.ORIENTATION_NORMAL
    }

    val iso = exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)?.takeIf { it > 0 }
    val exposureSec = exif?.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)?.takeIf { it > 0.0 }
    val shutterNs = exposureSec?.let { (it * 1_000_000_000.0).toLong() }
    val model = exif?.getAttribute(ExifInterface.TAG_MODEL)

    var decodedWithImageDecoder = false
    var rawInfoWidth = 0
    var rawInfoHeight = 0

    var bitmap: Bitmap = runCatching {
      val source = ImageDecoder.createSource(file)
      val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = false
        val w = info.size.width
        val h = info.size.height
        rawInfoWidth = w
        rawInfoHeight = h
        val longEdge = max(w, h)
        if (longEdge > maxLongEdge && maxLongEdge > 0) {
          val scale = maxLongEdge.toFloat() / longEdge.toFloat()
          decoder.setTargetSize(max(1, (w * scale).toInt()), max(1, (h * scale).toInt()))
        }
      }
      decodedWithImageDecoder = true
      bmp
    }.getOrElse {
      // Fallback to BitmapFactory
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(file.absolutePath, bounds)
      val longEdge = max(bounds.outWidth, bounds.outHeight)
      var sample = 1
      while (maxLongEdge > 0 && longEdge / sample > maxLongEdge * 2) {
        sample *= 2
      }
      val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
      }
      val rawBmp = BitmapFactory.decodeFile(file.absolutePath, opts)
        ?: error("Unable to decode image file: ${file.name}")
      applyExifOrientation(rawBmp, orientation)
    }

    // Android's ImageDecoder auto-rotates JPEG/HEIF/WebP, but Skia's DNG codec ignores IFD0 Orientation!
    // Apply EXIF orientation whenever ImageDecoder returned unrotated sensor coordinates.
    if (decodedWithImageDecoder && orientation != ExifInterface.ORIENTATION_NORMAL) {
      val needsSwap = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
        orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        orientation == ExifInterface.ORIENTATION_TRANSVERSE

      val imageDecoderSkippedRotation = if (tiffMeta != null) {
        if (needsSwap) {
          // If TIFF sensor is landscape (W > H) and decoded bitmap is STILL landscape (W > H), ImageDecoder skipped it
          (tiffMeta.width > tiffMeta.height && bitmap.width > bitmap.height) ||
            (tiffMeta.height > tiffMeta.width && bitmap.height > bitmap.width)
        } else {
          // 180-deg / flip on DNG is also ignored by Skia's DNG decoder
          true
        }
      } else if (isRawHint) {
        true
      } else {
        // For JPEG/HEIF, ImageDecoder already applies EXIF orientation; double-check only if Exif raw dims match unrotated
        val exW = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0) ?: 0
        val exH = exif?.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0) ?: 0
        needsSwap && exW > 0 && exH > 0 && rawInfoWidth == exW && rawInfoHeight == exH &&
          ((exW > exH && bitmap.width > bitmap.height) || (exH > exW && bitmap.height > bitmap.width))
      }

      if (imageDecoderSkippedRotation) {
        bitmap = applyExifOrientation(bitmap, orientation)
      }
    }

    if (bitmap.config != Bitmap.Config.ARGB_8888) {
      val converted = bitmap.copy(Bitmap.Config.ARGB_8888, false)
      bitmap.recycle()
      bitmap = converted
    }

    val w = bitmap.width
    val h = bitmap.height
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    bitmap.recycle()

    val rgb = FloatArray(w * h * 3)
    var outIdx = 0
    for (p in pixels) {
      // Inverse sRGB + gentle highlight expansion so specular peaks >0.92 regain optical headroom
      rgb[outIdx++] = expandHighlight(LinearImage.srgbByteToLinear(p shr 16))
      rgb[outIdx++] = expandHighlight(LinearImage.srgbByteToLinear(p shr 8))
      rgb[outIdx++] = expandHighlight(LinearImage.srgbByteToLinear(p))
    }

    return LinearImage(
      width = w,
      height = h,
      rgb = rgb,
      isRaw = isRawHint,
      iso = iso,
      shutterNs = shutterNs,
      cameraModel = model,
    )
  }

  private fun expandHighlight(linear: Float): Float {
    // Leaves shadows & midtones untouched; restores optical energy above 0.85 so neon/lamps trigger halation
    return if (linear <= 0.82f) {
      linear
    } else {
      val excess = (linear - 0.82f) / 0.18f
      0.82f + excess * 0.18f + excess.pow(2.6f) * 2.1f
    }
  }

  private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
      ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
      ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
      ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
      else -> return bitmap
    }
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
  }

  // -------------------------------------------------------------------------
  // Uncompressed Bayer DNG Parser + Malvar-He-Cutler Linear Demosaicing
  // -------------------------------------------------------------------------

  private data class TiffBasicMeta(
    val width: Int,
    val height: Int,
    val orientation: Int,
  )

  private fun readTiffDimensionsAndOrientation(file: File): TiffBasicMeta? {
    RandomAccessFile(file, "r").use { raf ->
      if (raf.length() < 16) return null
      val header = ByteArray(8)
      raf.readFully(header)
      val order = when {
        header[0] == 'I'.code.toByte() && header[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
        header[0] == 'M'.code.toByte() && header[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
        else -> return null
      }
      val hBuf = ByteBuffer.wrap(header).order(order)
      if (hBuf.getShort(2).toInt() != 42) return null
      val ifd0Offset = hBuf.getInt(4).toLong() and 0xFFFFFFFFL
      val ifd0 = readIfd(raf, ifd0Offset, order) ?: return null
      val w = readIntTag(raf, ifd0[0x0100], order)?.firstOrNull() ?: 0
      val h = readIntTag(raf, ifd0[0x0101], order)?.firstOrNull() ?: 0
      val orient = readIntTag(raf, ifd0[0x0112], order)?.firstOrNull() ?: ExifInterface.ORIENTATION_UNDEFINED
      return TiffBasicMeta(w, h, orient)
    }
  }

  private data class TiffEntry(
    val tag: Int,
    val type: Int,
    val count: Int,
    val valueOffset: Long,
    val inlineBytes: ByteArray,
  )

  private fun parseUncompressedBayerDng(file: File, maxLongEdge: Int): LinearImage? {
    RandomAccessFile(file, "r").use { raf ->
      val fileLen = raf.length()
      if (fileLen < 16) return null

      val header = ByteArray(8)
      raf.readFully(header)
      val order = when {
        header[0] == 'I'.code.toByte() && header[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
        header[0] == 'M'.code.toByte() && header[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
        else -> return null
      }
      val hBuf = ByteBuffer.wrap(header).order(order)
      if (hBuf.getShort(2).toInt() != 42) return null
      val ifd0Offset = hBuf.getInt(4).toLong() and 0xFFFFFFFFL

      val ifd0 = readIfd(raf, ifd0Offset, order) ?: return null
      val orientation = readIntTag(raf, ifd0[0x0112], order)?.firstOrNull() ?: 1
      val asShotNeutral = readRationalTag(raf, ifd0[0xC628], order)
      val colorMatrix1 = readRationalTag(raf, ifd0[0xC621], order)
      val colorMatrix2 = readRationalTag(raf, ifd0[0xC622], order)
      val cameraModel = readAsciiTag(raf, ifd0[0x0110])

      // Locate CFA raw IFD (either IFD0 itself or one of SubIFDs)
      val candidateIfds = mutableListOf(ifd0)
      readIntTag(raf, ifd0[0x014A], order)?.forEach { subOff ->
        readIfd(raf, subOff.toLong() and 0xFFFFFFFFL, order)?.let { candidateIfds.add(it) }
      }

      val rawIfd = candidateIfds.firstOrNull { ifd ->
        val photo = readIntTag(raf, ifd[0x0106], order)?.firstOrNull()
        val compression = readIntTag(raf, ifd[0x0103], order)?.firstOrNull() ?: 1
        val samples = readIntTag(raf, ifd[0x0115], order)?.firstOrNull() ?: 1
        photo == 32803 && compression == 1 && samples == 1
      } ?: return null

      val rawW = readIntTag(raf, rawIfd[0x0100], order)?.firstOrNull() ?: return null
      val rawH = readIntTag(raf, rawIfd[0x0101], order)?.firstOrNull() ?: return null
      val bps = readIntTag(raf, rawIfd[0x0102], order)?.firstOrNull() ?: return null
      if (bps != 16 && bps != 12 && bps != 14 && bps != 10) return null

      val stripOffsets = readIntTag(raf, rawIfd[0x0111], order)
      val stripByteCounts = readIntTag(raf, rawIfd[0x0117], order)
      val rowsPerStrip = readIntTag(raf, rawIfd[0x0116], order)?.firstOrNull() ?: rawH

      val tileW = readIntTag(raf, rawIfd[0x0142], order)?.firstOrNull()
      val tileH = readIntTag(raf, rawIfd[0x0143], order)?.firstOrNull()
      val tileOffsets = readIntTag(raf, rawIfd[0x0144], order)
      val tileByteCounts = readIntTag(raf, rawIfd[0x0145], order)

      val hasStrips = stripOffsets != null && stripByteCounts != null
      val hasTiles = tileW != null && tileH != null && tileOffsets != null && tileByteCounts != null
      if (!hasStrips && !hasTiles) return null

      val cfaPattern = readBytesTag(raf, rawIfd[0x828E]) ?: byteArrayOf(0, 1, 1, 2)
      val blackLevel = readRationalOrIntTag(raf, rawIfd[0xC61A], order)
        ?: readRationalOrIntTag(raf, ifd0[0xC61A], order)
        ?: floatArrayOf(0f, 0f, 0f, 0f)
      val whiteLevel = (readIntTag(raf, rawIfd[0xC61D], order)?.firstOrNull()
        ?: readIntTag(raf, ifd0[0xC61D], order)?.firstOrNull()
        ?: ((1 shl bps) - 1)).toFloat()

      // Read raw Bayer plane into float array (supports both Strip and Tiled uncompressed DNGs)
      val bayer = FloatArray(rawW * rawH)
      val isLittle = order == ByteOrder.LITTLE_ENDIAN

      fun unpackBlock(blockData: ByteArray, dstX0: Int, dstY0: Int, blockW: Int, blockH: Int) {
        val copyW = min(blockW, rawW - dstX0)
        val copyH = min(blockH, rawH - dstY0)
        if (bps == 16) {
          val bb = ByteBuffer.wrap(blockData).order(order)
          for (r in 0 until copyH) {
            val y = dstY0 + r
            val rowBase = y * rawW
            val srcRowByteOff = r * blockW * 2
            if (srcRowByteOff + copyW * 2 > blockData.size) break
            bb.position(srcRowByteOff)
            for (c in 0 until copyW) {
              val x = dstX0 + c
              val rawVal = bb.short.toInt() and 0xFFFF
              val bl = blackLevel[(((y and 1) shl 1) or (x and 1)) % blackLevel.size]
              bayer[rowBase + x] = max(0f, (rawVal - bl) / max(1f, whiteLevel - bl))
            }
          }
        } else {
          val mask = (1 shl bps) - 1
          val rowBits = blockW * bps
          for (r in 0 until copyH) {
            val y = dstY0 + r
            val rowBase = y * rawW
            var bitPos = r * rowBits
            for (c in 0 until copyW) {
              val x = dstX0 + c
              val byteIdx = bitPos ushr 3
              val bitOff = bitPos and 7
              if (byteIdx + 2 >= blockData.size) break
              val packed = if (isLittle) {
                (blockData[byteIdx].toInt() and 0xFF) or
                  ((blockData[byteIdx + 1].toInt() and 0xFF) shl 8) or
                  ((blockData[byteIdx + 2].toInt() and 0xFF) shl 16)
              } else {
                ((blockData[byteIdx].toInt() and 0xFF) shl 16) or
                  ((blockData[byteIdx + 1].toInt() and 0xFF) shl 8) or
                  (blockData[byteIdx + 2].toInt() and 0xFF)
              }
              val rawVal = if (isLittle) (packed ushr bitOff) and mask else (packed ushr (24 - bps - bitOff)) and mask
              bitPos += bps
              val bl = blackLevel[(((y and 1) shl 1) or (x and 1)) % blackLevel.size]
              bayer[rowBase + x] = max(0f, (rawVal - bl) / max(1f, whiteLevel - bl))
            }
          }
        }
      }

      if (hasStrips) {
        val sOffs = stripOffsets
        val sCnts = stripByteCounts
        val rowStrideBytes = if (bps == 16) rawW * 2 else (rawW * bps + 7) / 8
        var currentRow = 0
        for (s in sOffs.indices) {
          val offset = sOffs[s].toLong() and 0xFFFFFFFFL
          val count = sCnts.getOrElse(s) { rowsPerStrip * rowStrideBytes }
          val stripData = ByteArray(count)
          raf.seek(offset)
          raf.readFully(stripData)
          val rowsInStrip = min(rowsPerStrip, rawH - currentRow)
          unpackBlock(stripData, 0, currentRow, rawW, rowsInStrip)
          currentRow += rowsInStrip
        }
      } else {
        val tw = tileW!!; val th = tileH!!
        val tOffs = tileOffsets!!; val tCnts = tileByteCounts!!
        val tilesAcross = (rawW + tw - 1) / tw
        for (t in tOffs.indices) {
          val tx = (t % tilesAcross) * tw
          val ty = (t / tilesAcross) * th
          if (ty >= rawH) break
          val offset = tOffs[t].toLong() and 0xFFFFFFFFL
          val count = tCnts[t]
          val tileData = ByteArray(count)
          raf.seek(offset)
          raf.readFully(tileData)
          unpackBlock(tileData, tx, ty, tw, th)
        }
      }

      // Compute white-balance gains from AsShotNeutral (default daylight neutral)
      val wbR = if (asShotNeutral != null && asShotNeutral.size >= 3 && asShotNeutral[0] > 0.01f) {
        asShotNeutral[1] / asShotNeutral[0]
      } else 1.8f
      val wbG = 1.0f
      val wbB = if (asShotNeutral != null && asShotNeutral.size >= 3 && asShotNeutral[2] > 0.01f) {
        asShotNeutral[1] / asShotNeutral[2]
      } else 1.5f

      // Downsample step (2x2 super-pixel binning if huge sensor > maxLongEdge*1.5, else full Malvar-He-Cutler)
      val longEdge = max(rawW, rawH)
      val useHalfBinning = maxLongEdge > 0 && longEdge > maxLongEdge * 1.45f

      val demosaicedW: Int
      val demosaicedH: Int
      val linearRgb: FloatArray

      if (useHalfBinning) {
        // Super-clean 2x2 Bayer binning (no demosaic zipper artifacts, ultra-fast on 12-50MP RAWs)
        val step = max(2, ((longEdge / maxLongEdge.toFloat()).toInt() + 1) and 1.inv())
        demosaicedW = rawW / step
        demosaicedH = rawH / step
        linearRgb = FloatArray(demosaicedW * demosaicedH * 3)

        for (oy in 0 until demosaicedH) {
          val sy = oy * step
          val outRow = oy * demosaicedW * 3
          for (ox in 0 until demosaicedW) {
            val sx = ox * step
            var rSum = 0f; var gSum = 0f; var bSum = 0f
            var rCnt = 0; var gCnt = 0; var bCnt = 0
            for (dy in 0 until step) {
              val y = min(rawH - 1, sy + dy)
              val rBase = y * rawW
              for (dx in 0 until step) {
                val x = min(rawW - 1, sx + dx)
                val c = cfaPattern[(((y and 1) shl 1) or (x and 1)) % 4].toInt() and 0xFF
                val v = bayer[rBase + x]
                when (c) {
                  0 -> { rSum += v; rCnt++ }
                  1 -> { gSum += v; gCnt++ }
                  else -> { bSum += v; bCnt++ }
                }
              }
            }
            val r = (if (rCnt > 0) rSum / rCnt else 0f) * wbR
            val g = (if (gCnt > 0) gSum / gCnt else 0f) * wbG
            val b = (if (bCnt > 0) bSum / bCnt else 0f) * wbB
            val idx = outRow + ox * 3
            linearRgb[idx] = r
            linearRgb[idx + 1] = g
            linearRgb[idx + 2] = b
          }
        }
      } else {
        // Full-resolution Malvar-He-Cutler linear demosaicing
        demosaicedW = rawW
        demosaicedH = rawH
        linearRgb = FloatArray(rawW * rawH * 3)
        fun sample(x: Int, y: Int): Float = bayer[y.coerceIn(0, rawH - 1) * rawW + x.coerceIn(0, rawW - 1)]

        for (y in 0 until rawH) {
          val outRow = y * rawW * 3
          for (x in 0 until rawW) {
            val c = cfaPattern[(((y and 1) shl 1) or (x and 1)) % 4].toInt() and 0xFF
            val center = sample(x, y)
            val l = sample(x - 1, y); val ri = sample(x + 1, y)
            val u = sample(x, y - 1); val d = sample(x, y + 1)
            val ul = sample(x - 1, y - 1); val ur = sample(x + 1, y - 1)
            val dl = sample(x - 1, y + 1); val dr = sample(x + 1, y + 1)

            var r: Float; var g: Float; var b: Float
            when (c) {
              0 -> { // Red pixel
                r = center
                g = (l + ri + u + d) * 0.25f + (4f * center - sample(x - 2, y) - sample(x + 2, y) - sample(x, y - 2) - sample(x, y + 2)) * 0.125f
                b = (ul + ur + dl + dr) * 0.25f + (6f * center - 1.5f * (sample(x - 2, y) + sample(x + 2, y) + sample(x, y - 2) + sample(x, y + 2))) * 0.125f
              }
              2 -> { // Blue pixel
                b = center
                g = (l + ri + u + d) * 0.25f + (4f * center - sample(x - 2, y) - sample(x + 2, y) - sample(x, y - 2) - sample(x, y + 2)) * 0.125f
                r = (ul + ur + dl + dr) * 0.25f + (6f * center - 1.5f * (sample(x - 2, y) + sample(x + 2, y) + sample(x, y - 2) + sample(x, y + 2))) * 0.125f
              }
              else -> { // Green pixel
                g = center
                val leftColor = cfaPattern[(((y and 1) shl 1) or ((x - 1) and 1)) % 4].toInt() and 0xFF
                if (leftColor == 0) {
                  r = (l + ri) * 0.5f
                  b = (u + d) * 0.5f
                } else {
                  b = (l + ri) * 0.5f
                  r = (u + d) * 0.5f
                }
              }
            }
            val idx = outRow + x * 3
            linearRgb[idx] = max(0f, r) * wbR
            linearRgb[idx + 1] = max(0f, g) * wbG
            linearRgb[idx + 2] = max(0f, b) * wbB
          }
        }
      }

      // Apply camera-to-linear-sRGB color matrix (interpolating ColorMatrix1 + ColorMatrix2 when dual-illuminant)
      val blendedMatrix = if (colorMatrix1 != null && colorMatrix2 != null && colorMatrix1.size >= 9 && colorMatrix2.size >= 9) {
        // Estimate daylight vs tungsten blend from R/B white balance ratio
        val rbRatio = (wbB / max(0.2f, wbR)).coerceIn(0.4f, 1.8f)
        val t = ((rbRatio - 0.55f) / 0.75f).coerceIn(0f, 1f)
        FloatArray(9) { idx -> colorMatrix1[idx] * (1f - t) + colorMatrix2[idx] * t }
      } else {
        colorMatrix1
      }
      val camToSrgb = computeCameraToLinearSrgbMatrix(blendedMatrix)
      var maxPeak = 0.001f
      var sumLuma = 0.0
      val countPx = demosaicedW * demosaicedH
      var i = 0
      while (i < linearRgb.size) {
        val cr = linearRgb[i]
        val cg = linearRgb[i + 1]
        val cb = linearRgb[i + 2]
        val sr = max(0f, camToSrgb[0] * cr + camToSrgb[1] * cg + camToSrgb[2] * cb)
        val sg = max(0f, camToSrgb[3] * cr + camToSrgb[4] * cg + camToSrgb[5] * cb)
        val sb = max(0f, camToSrgb[6] * cr + camToSrgb[7] * cg + camToSrgb[8] * cb)
        linearRgb[i] = sr
        linearRgb[i + 1] = sg
        linearRgb[i + 2] = sb
        val luma = 0.2126f * sr + 0.7152f * sg + 0.0722f * sb
        sumLuma += luma
        if (luma > maxPeak) maxPeak = luma
        i += 3
      }

      // Auto-normalize exposure cleanly into scene-referred linear space (middle gray ~0.22, HDR headroom preserved)
      val meanLuma = (sumLuma / max(1, countPx)).toFloat()
      val exposureScale = if (meanLuma in 0.002f..0.45f) {
        (0.24f / meanLuma).coerceIn(0.65f, 3.8f)
      } else 1.0f

      if (exposureScale != 1.0f) {
        for (k in linearRgb.indices) {
          linearRgb[k] *= exposureScale
        }
      }

      val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
      val iso = exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)?.takeIf { it > 0 }
      val shutterNs = exif?.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
        ?.takeIf { it > 0.0 }?.let { (it * 1_000_000_000.0).toLong() }

      val baseImage = LinearImage(
        width = demosaicedW,
        height = demosaicedH,
        rgb = linearRgb,
        isRaw = true,
        iso = iso,
        shutterNs = shutterNs,
        cameraModel = cameraModel,
      )
      return rotateLinearImage(baseImage, orientation)
    }
  }

  private fun rotateLinearImage(img: LinearImage, orientation: Int): LinearImage {
    val w = img.width
    val h = img.height
    return when (orientation) {
      6 -> { // Rotate 90 CW
        val out = FloatArray(w * h * 3)
        for (y in 0 until h) {
          for (x in 0 until w) {
            val nx = h - 1 - y
            val ny = x
            val src = (y * w + x) * 3
            val dst = (ny * h + nx) * 3
            out[dst] = img.rgb[src]
            out[dst + 1] = img.rgb[src + 1]
            out[dst + 2] = img.rgb[src + 2]
          }
        }
        LinearImage(h, w, out, img.isRaw, img.iso, img.shutterNs, img.cameraModel)
      }
      8 -> { // Rotate 270 CW
        val out = FloatArray(w * h * 3)
        for (y in 0 until h) {
          for (x in 0 until w) {
            val nx = y
            val ny = w - 1 - x
            val src = (y * w + x) * 3
            val dst = (ny * h + nx) * 3
            out[dst] = img.rgb[src]
            out[dst + 1] = img.rgb[src + 1]
            out[dst + 2] = img.rgb[src + 2]
          }
        }
        LinearImage(h, w, out, img.isRaw, img.iso, img.shutterNs, img.cameraModel)
      }
      3 -> { // Rotate 180
        val out = FloatArray(w * h * 3)
        val total = w * h
        for (i in 0 until total) {
          val dst = (total - 1 - i) * 3
          val src = i * 3
          out[dst] = img.rgb[src]
          out[dst + 1] = img.rgb[src + 1]
          out[dst + 2] = img.rgb[src + 2]
        }
        LinearImage(w, h, out, img.isRaw, img.iso, img.shutterNs, img.cameraModel)
      }
      else -> img
    }
  }

  private fun computeCameraToLinearSrgbMatrix(xyzToCam: FloatArray?): FloatArray {
    // Standard XYZ (D65) -> Linear sRGB matrix
    val xyzToSrgb = floatArrayOf(
      3.2406f, -1.5372f, -0.4986f,
      -0.9689f, 1.8758f, 0.0415f,
      0.0557f, -0.2040f, 1.0570f,
    )
    if (xyzToCam == null || xyzToCam.size < 9) {
      return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }
    val camToXyz = invert3x3(xyzToCam) ?: return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    val mat = mul3x3(xyzToSrgb, camToXyz)
    // Normalize each row sum to 1.0 so neutral white stays neutral
    for (row in 0..2) {
      val s = mat[row * 3] + mat[row * 3 + 1] + mat[row * 3 + 2]
      if (s > 0.01f) {
        mat[row * 3] /= s
        mat[row * 3 + 1] /= s
        mat[row * 3 + 2] /= s
      }
    }
    return mat
  }

  private fun invert3x3(m: FloatArray): FloatArray? {
    val a = m[0]; val b = m[1]; val c = m[2]
    val d = m[3]; val e = m[4]; val f = m[5]
    val g = m[6]; val h = m[7]; val i = m[8]
    val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
    if (kotlin.math.abs(det) < 1e-6f) return null
    val inv = 1f / det
    return floatArrayOf(
      (e * i - f * h) * inv, (c * h - b * i) * inv, (b * f - c * e) * inv,
      (f * g - d * i) * inv, (a * i - c * g) * inv, (c * d - a * f) * inv,
      (d * h - e * g) * inv, (b * g - a * h) * inv, (a * e - b * d) * inv,
    )
  }

  private fun mul3x3(a: FloatArray, b: FloatArray): FloatArray {
    val out = FloatArray(9)
    for (r in 0..2) {
      for (c in 0..2) {
        out[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
      }
    }
    return out
  }

  private fun readIfd(raf: RandomAccessFile, offset: Long, order: ByteOrder): Map<Int, TiffEntry>? {
    if (offset <= 0 || offset >= raf.length() - 2) return null
    raf.seek(offset)
    val countBytes = ByteArray(2)
    raf.readFully(countBytes)
    val count = ByteBuffer.wrap(countBytes).order(order).short.toInt() and 0xFFFF
    if (count > 512) return null
    val raw = ByteArray(count * 12)
    raf.readFully(raw)
    val bb = ByteBuffer.wrap(raw).order(order)
    val map = HashMap<Int, TiffEntry>(count)
    for (i in 0 until count) {
      val base = i * 12
      val tag = bb.getShort(base).toInt() and 0xFFFF
      val type = bb.getShort(base + 2).toInt() and 0xFFFF
      val cnt = bb.getInt(base + 4)
      val valOff = bb.getInt(base + 8).toLong() and 0xFFFFFFFFL
      val inline = raw.copyOfRange(base + 8, base + 12)
      map[tag] = TiffEntry(tag, type, cnt, valOff, inline)
    }
    return map
  }

  private fun typeByteSize(type: Int): Int = when (type) {
    1, 2, 6, 7 -> 1
    3, 8 -> 2
    4, 9, 11 -> 4
    5, 10, 12 -> 8
    else -> 1
  }

  private fun readTagRawBytes(raf: RandomAccessFile, entry: TiffEntry): ByteArray {
    val total = entry.count * typeByteSize(entry.type)
    if (total <= 4) return entry.inlineBytes.copyOf(total)
    val buf = ByteArray(total)
    raf.seek(entry.valueOffset)
    raf.readFully(buf)
    return buf
  }

  private fun readIntTag(raf: RandomAccessFile, entry: TiffEntry?, order: ByteOrder): IntArray? {
    if (entry == null || entry.count <= 0) return null
    val bytes = readTagRawBytes(raf, entry)
    val bb = ByteBuffer.wrap(bytes).order(order)
    return IntArray(entry.count) { i ->
      when (entry.type) {
        1 -> bytes[i].toInt() and 0xFF
        3 -> bb.getShort(i * 2).toInt() and 0xFFFF
        4 -> bb.getInt(i * 4)
        else -> 0
      }
    }
  }

  private fun readBytesTag(raf: RandomAccessFile, entry: TiffEntry?): ByteArray? {
    if (entry == null || entry.count <= 0) return null
    return readTagRawBytes(raf, entry)
  }

  private fun readAsciiTag(raf: RandomAccessFile, entry: TiffEntry?): String? {
    if (entry == null || entry.count <= 0) return null
    return String(readTagRawBytes(raf, entry)).trim('\u0000', ' ')
  }

  private fun readRationalTag(raf: RandomAccessFile, entry: TiffEntry?, order: ByteOrder): FloatArray? {
    if (entry == null || entry.count <= 0) return null
    val bytes = readTagRawBytes(raf, entry)
    val bb = ByteBuffer.wrap(bytes).order(order)
    return FloatArray(entry.count) { i ->
      when (entry.type) {
        5 -> {
          val n = (bb.getInt(i * 8).toLong() and 0xFFFFFFFFL).toDouble()
          val d = (bb.getInt(i * 8 + 4).toLong() and 0xFFFFFFFFL).toDouble()
          if (d != 0.0) (n / d).toFloat() else 0f
        }
        10 -> {
          val n = bb.getInt(i * 8).toDouble()
          val d = bb.getInt(i * 8 + 4).toDouble()
          if (d != 0.0) (n / d).toFloat() else 0f
        }
        else -> 0f
      }
    }
  }

  private fun readRationalOrIntTag(raf: RandomAccessFile, entry: TiffEntry?, order: ByteOrder): FloatArray? {
    if (entry == null) return null
    return if (entry.type == 5 || entry.type == 10) {
      readRationalTag(raf, entry, order)
    } else {
      readIntTag(raf, entry, order)?.map { it.toFloat() }?.toFloatArray()
    }
  }
}
