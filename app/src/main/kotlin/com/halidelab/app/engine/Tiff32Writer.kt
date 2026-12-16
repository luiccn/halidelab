package com.halidelab.app.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Standard-compliant uncompressed 32-bit IEEE 754 Floating-Point RGB TIFF encoder.
 * Compatible with Adobe Lightroom, Photoshop, Darktable, Affinity Photo, and macOS Preview.
 */
object Tiff32Writer {
  private const val TYPE_SHORT = 3
  private const val TYPE_LONG = 4
  private const val TYPE_RATIONAL = 5

  fun writeFloat32Tiff(image: LinearImage, outFile: File) {
    val w = image.width
    val h = image.height
    val numEntries = 13

    // Layout:
    // 0..7       : TIFF Header (II, 42, offset=8)
    // 8..173     : IFD (2 bytes count + 13*12 bytes entries + 4 bytes nextIFD = 162 bytes)
    // 174..179   : BitsPerSample [32, 32, 32] (6 bytes)
    // 180..185   : SampleFormat [3, 3, 3] (6 bytes)
    // 186..193   : XResolution (72/1) (8 bytes)
    // 194..201   : YResolution (72/1) (8 bytes)
    // 204..end   : Raw 32-bit float RGB pixel strip
    val ifdOffset = 8
    val ifdSize = 2 + numEntries * 12 + 4
    val bpsOffset = ifdOffset + ifdSize // 170
    val sampleFmtOffset = bpsOffset + 6 // 176
    val xResOffset = sampleFmtOffset + 6 // 182
    val yResOffset = xResOffset + 8 // 190
    val pixelDataOffset = (yResOffset + 8 + 3) and 3.inv() // 4-byte aligned (200)
    val stripByteCount = w * h * 3 * 4

    val headerBuf = ByteBuffer.allocate(pixelDataOffset).order(ByteOrder.LITTLE_ENDIAN)

    // TIFF Header
    headerBuf.put('I'.code.toByte())
    headerBuf.put('I'.code.toByte())
    headerBuf.putShort(42)
    headerBuf.putInt(ifdOffset)

    // IFD Entry Count
    headerBuf.putShort(numEntries.toShort())

    fun putTag(tag: Int, type: Int, count: Int, valueOrOffset: Int) {
      headerBuf.putShort(tag.toShort())
      headerBuf.putShort(type.toShort())
      headerBuf.putInt(count)
      headerBuf.putInt(valueOrOffset)
    }

    // Tags MUST be sorted in ascending tag ID order per TIFF 6.0 spec
    putTag(256, TYPE_LONG, 1, w)                  // ImageWidth
    putTag(257, TYPE_LONG, 1, h)                  // ImageLength
    putTag(258, TYPE_SHORT, 3, bpsOffset)         // BitsPerSample = [32, 32, 32]
    putTag(259, TYPE_SHORT, 1, 1)                 // Compression = 1 (None)
    putTag(262, TYPE_SHORT, 1, 2)                 // PhotometricInterpretation = 2 (RGB)
    putTag(273, TYPE_LONG, 1, pixelDataOffset)    // StripOffsets
    putTag(277, TYPE_SHORT, 1, 3)                 // SamplesPerPixel = 3
    putTag(278, TYPE_LONG, 1, h)                  // RowsPerStrip = height
    putTag(279, TYPE_LONG, 1, stripByteCount)     // StripByteCounts
    putTag(282, TYPE_RATIONAL, 1, xResOffset)     // XResolution
    putTag(283, TYPE_RATIONAL, 1, yResOffset)     // YResolution
    putTag(284, TYPE_SHORT, 1, 1)                 // PlanarConfiguration = 1 (Chunky RGB)
    putTag(339, TYPE_SHORT, 3, sampleFmtOffset)   // SampleFormat = [3, 3, 3] (IEEE FP)

    // Next IFD = 0
    headerBuf.putInt(0)

    // Extra tag values
    headerBuf.position(bpsOffset)
    headerBuf.putShort(32)
    headerBuf.putShort(32)
    headerBuf.putShort(32)

    headerBuf.position(sampleFmtOffset)
    headerBuf.putShort(3) // IEEE floating point
    headerBuf.putShort(3)
    headerBuf.putShort(3)

    headerBuf.position(xResOffset)
    headerBuf.putInt(300)
    headerBuf.putInt(1)

    headerBuf.position(yResOffset)
    headerBuf.putInt(300)
    headerBuf.putInt(1)

    BufferedOutputStream(FileOutputStream(outFile), 65536).use { out ->
      out.write(headerBuf.array())

      val rowBytes = ByteArray(w * 3 * 4)
      val rowBuf = ByteBuffer.wrap(rowBytes).order(ByteOrder.LITTLE_ENDIAN)
      val src = image.rgb
      var idx = 0
      for (y in 0 until h) {
        rowBuf.clear()
        for (x in 0 until w) {
          rowBuf.putFloat(src[idx++])
          rowBuf.putFloat(src[idx++])
          rowBuf.putFloat(src[idx++])
        }
        out.write(rowBytes)
      }
      out.flush()
    }
  }
}
