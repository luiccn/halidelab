package com.halidelab.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.halidelab.app.engine.LinearImage
import com.halidelab.app.engine.MicroscopeResult
import com.halidelab.app.engine.RawNegativeDecoder
import com.halidelab.app.engine.SilverHalidePhysicsEngine
import com.halidelab.app.engine.Tiff32Writer
import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.FilmAspectRatio
import com.halidelab.app.model.FilmFormat
import com.halidelab.app.model.FilmFrame
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.FrameStatus
import com.halidelab.app.model.MicroscopeChannel
import com.halidelab.app.model.OpticalFilter
import com.halidelab.app.model.SourceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DarkroomRepository(private val context: Context) {

  init {
    com.halidelab.app.model.FilmStockCatalog.initialize(context)
  }

  private val json = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
  }

  private val rootDir = File(context.filesDir, "darkroom").apply { mkdirs() }
  private val negativesDir = File(rootDir, "negatives").apply { mkdirs() }
  private val developedDir = File(rootDir, "developed").apply { mkdirs() }
  private val previewsDir = File(rootDir, "previews").apply { mkdirs() }
  private val metadataFile = File(rootDir, "frames.json")

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val persistMutex = Mutex()
  private val decodeCache = object : LinkedHashMap<String, LinearImage>(3, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinearImage>?): Boolean = size > 2
  }

  private val _frames = MutableStateFlow<List<FilmFrame>>(emptyList())
  val frames: StateFlow<List<FilmFrame>> = _frames.asStateFlow()

  private val _queuePaused = MutableStateFlow(false)
  val queuePaused: StateFlow<Boolean> = _queuePaused.asStateFlow()

  // Live in-memory progressive preview bitmaps keyed by frame ID (avoids disk thrashing in UI)
  private val _livePreviews = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
  val livePreviews: StateFlow<Map<String, Bitmap>> = _livePreviews.asStateFlow()

  // Incrementing version counter whenever a developed file is overwritten (forces Compose image refresh)
  private val _imageVersion = MutableStateFlow<Map<String, Long>>(emptyMap())
  val imageVersion: StateFlow<Map<String, Long>> = _imageVersion.asStateFlow()

  private val fastOverrides = ConcurrentHashMap<String, Boolean>()
  private var workerJob: Job? = null

  init {
    loadFramesAndResumeQueue()
  }

  fun rawFileFor(frame: FilmFrame): File = File(negativesDir, frame.rawFileName)
  fun developedFileFor(frame: FilmFrame): File? = frame.developedFileName?.let { File(developedDir, it) }
  fun previewFileFor(frame: FilmFrame): File? = frame.previewFileName?.let { File(previewsDir, it) }
  fun originalPreviewFileFor(frame: FilmFrame): File? = frame.originalPreviewFileName?.let { File(previewsDir, it) }

  private fun loadFramesAndResumeQueue() {
    scope.launch(Dispatchers.IO) {
      val loaded = if (metadataFile.exists()) {
        runCatching {
          json.decodeFromString<List<FilmFrame>>(metadataFile.readText())
        }.getOrElse { emptyList() }
      } else {
        emptyList()
      }

      // Any frame that was mid-development when the app closed automatically resumes!
      val restored = loaded.map { frame ->
        if (frame.status == FrameStatus.DEVELOPING) {
          frame.copy(status = FrameStatus.QUEUED, stageLabel = "Resuming development…")
        } else {
          frame
        }
      }.sortedByDescending { it.createdAtMs }

      _frames.value = restored
      saveFramesLocked(restored)
      ensureWorkerRunning()
    }
  }

  private suspend fun saveFramesLocked(list: List<FilmFrame>) {
    persistMutex.withLock {
      withContext(Dispatchers.IO) {
        val tmp = File(rootDir, "frames.json.tmp")
        tmp.writeText(json.encodeToString(list))
        tmp.renameTo(metadataFile)
      }
    }
  }

  private fun updateFrame(id: String, transform: (FilmFrame) -> FilmFrame) {
    var updatedList: List<FilmFrame> = emptyList()
    _frames.update { current ->
      updatedList = current.map { if (it.id == id) transform(it) else it }
      updatedList
    }
    scope.launch(Dispatchers.IO) { saveFramesLocked(updatedList) }
  }

  fun toggleQueuePaused() {
    val next = !_queuePaused.value
    _queuePaused.value = next
    _frames.update { list ->
      list.map { f ->
        when {
          next && f.status == FrameStatus.DEVELOPING -> f.copy(status = FrameStatus.PAUSED, stageLabel = "Queue paused")
          !next && f.status == FrameStatus.PAUSED -> f.copy(status = FrameStatus.DEVELOPING, stageLabel = "Resuming development…")
          else -> f
        }
      }
    }
    if (!next) ensureWorkerRunning()
  }

  fun enableFastDevelop(frameId: String) {
    fastOverrides[frameId] = true
    updateFrame(frameId) { it.copy(fastDevelop = true) }
    if (_queuePaused.value) {
      toggleQueuePaused()
    } else {
      ensureWorkerRunning()
    }
  }

  fun allocateCameraNegativeFile(isRawDng: Boolean): Pair<String, File> {
    val id = UUID.randomUUID().toString().take(12)
    val ext = if (isRawDng) "dng" else "jpg"
    val fileName = "neg_$id.$ext"
    return id to File(negativesDir, fileName)
  }

  suspend fun enqueueCapturedFrame(
    id: String,
    rawFile: File,
    isRawDng: Boolean,
    stock: FilmStock,
    opticalFilter: OpticalFilter = OpticalFilter.NONE,
    filmFormat: FilmFormat = FilmFormat.FULL_FRAME_35MM,
    aspectRatio: FilmAspectRatio = FilmAspectRatio.NATIVE,
    swapAspectOrientation: Boolean = false,
    iso: Int?,
    shutterNs: Long?,
    evBias: Float,
    focalLengthEq35Mm: Int?,
    cropZoomFactor: Float,
    cameraModel: String?,
  ): FilmFrame {
    val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
    val focalTag = focalLengthEq35Mm?.let { " · ${it}mm" } ?: ""
    val cropTag = if (aspectRatio != FilmAspectRatio.NATIVE) " · ${aspectRatio.shortLabel}" else ""
    val frame = FilmFrame(
      id = id,
      createdAtMs = System.currentTimeMillis(),
      title = "${stock.shortCode}$focalTag$cropTag · $stamp",
      sourceType = if (isRawDng) SourceType.CAMERA_RAW else SourceType.CAMERA_JPEG,
      rawFileName = rawFile.name,
      iso = iso,
      shutterNs = shutterNs,
      evBias = evBias,
      focalLengthEq35Mm = focalLengthEq35Mm,
      cropZoomFactor = cropZoomFactor,
      cameraModel = cameraModel,
      isRawNegative = isRawDng,
      settings = DevelopSettings(
        stock = stock,
        opticalFilter = opticalFilter,
        filmFormat = filmFormat,
        aspectRatio = aspectRatio,
        swapAspectOrientation = swapAspectOrientation,
      ),
      status = FrameStatus.QUEUED,
      stageLabel = "Queued for darkroom",
      etaSeconds = 8,
    )
    val next = listOf(frame) + _frames.value
    _frames.value = next
    saveFramesLocked(next)
    ensureWorkerRunning()
    return frame
  }

  suspend fun importNegativeFromUri(uri: Uri, stock: FilmStock): FilmFrame = withContext(Dispatchers.IO) {
    val displayName = queryDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.dng"
    val rawExt = displayName.substringAfterLast('.', "").lowercase()
    val isDng = rawExt == "dng" || rawExt == "raw" || rawExt == "nef" || rawExt == "cr2" || rawExt == "arw"
    val safeExt = when {
      rawExt.isNotBlank() && rawExt.length <= 5 -> rawExt
      else -> "dng"
    }
    val id = UUID.randomUUID().toString().take(12)
    val outFile = File(negativesDir, "imp_$id.$safeExt")

    context.contentResolver.openInputStream(uri)?.use { input ->
      FileOutputStream(outFile).use { output ->
        input.copyTo(output, bufferSize = 65536)
      }
    } ?: error("Unable to open selected file")

    val frame = FilmFrame(
      id = id,
      createdAtMs = System.currentTimeMillis(),
      title = displayName.substringBeforeLast('.').take(28),
      sourceType = if (isDng) SourceType.IMPORTED_DNG else SourceType.IMPORTED_IMAGE,
      rawFileName = outFile.name,
      isRawNegative = isDng,
      settings = DevelopSettings(stock = stock),
      status = FrameStatus.QUEUED,
      stageLabel = "Queued for darkroom",
      etaSeconds = 8,
    )
    val next = listOf(frame) + _frames.value
    _frames.value = next
    saveFramesLocked(next)
    ensureWorkerRunning()
    frame
  }

  /**
   * Generates and queues an HDR 14-bit-equivalent synthetic nocturnal street RAW negative
   * so users can immediately inspect red halation, H&D roll-off, and grain microscope!
   */
  suspend fun createSyntheticNeonSample(stock: FilmStock): FilmFrame = withContext(Dispatchers.Default) {
    val id = UUID.randomUUID().toString().take(12)
    val synthetic = LinearImage.createSyntheticNeonNegative(1080, 1440)
    val hrawFile = File(negativesDir, "synth_$id.hraw")
    writeHrawFile(synthetic, hrawFile)

    val origPreviewName = "orig_$id.jpg"
    val origBmp = synthetic.toDisplayBitmap(maxDimension = 900)
    saveJpeg(origBmp, File(previewsDir, origPreviewName), 90)
    origBmp.recycle()

    val frame = FilmFrame(
      id = id,
      createdAtMs = System.currentTimeMillis(),
      title = "Neon Street · ${stock.shortCode}",
      sourceType = SourceType.SYNTHETIC_RAW,
      rawFileName = hrawFile.name,
      originalPreviewFileName = origPreviewName,
      width = synthetic.width,
      height = synthetic.height,
      iso = 640,
      shutterNs = 16_666_667L,
      cameraModel = synthetic.cameraModel,
      isRawNegative = true,
      settings = DevelopSettings(stock = stock),
      status = FrameStatus.QUEUED,
      stageLabel = "Queued for darkroom",
      etaSeconds = 6,
    )
    synchronized(decodeCache) { decodeCache[frame.rawFileName] = synthetic }
    val next = listOf(frame) + _frames.value
    _frames.value = next
    saveFramesLocked(next)
    ensureWorkerRunning()
    frame
  }

  suspend fun redevelopFrame(frameId: String, newSettings: DevelopSettings, fastDevelop: Boolean = true) {
    if (fastDevelop) fastOverrides[frameId] = true
    updateFrame(frameId) {
      it.copy(
        settings = newSettings,
        status = FrameStatus.QUEUED,
        progress = 0f,
        stageLabel = "Queued for re-development",
        etaSeconds = 5,
        fastDevelop = fastDevelop,
        errorMessage = null,
      )
    }
    if (_queuePaused.value) toggleQueuePaused() else ensureWorkerRunning()
  }

  suspend fun developNewCopy(sourceFrameId: String, newSettings: DevelopSettings): FilmFrame? {
    val orig = _frames.value.firstOrNull { it.id == sourceFrameId } ?: return null
    val copyId = UUID.randomUUID().toString().take(12)
    val copy = orig.copy(
      id = copyId,
      createdAtMs = System.currentTimeMillis(),
      title = "${orig.title.substringBefore(" · Copy")} · ${newSettings.stock.shortCode}",
      developedFileName = null,
      previewFileName = null,
      settings = newSettings,
      status = FrameStatus.QUEUED,
      progress = 0f,
      stageLabel = "Queued new copy",
      etaSeconds = 6,
      fastDevelop = true,
      errorMessage = null,
      parentFrameId = orig.id,
    )
    fastOverrides[copyId] = true
    val next = listOf(copy) + _frames.value
    _frames.value = next
    saveFramesLocked(next)
    if (_queuePaused.value) toggleQueuePaused() else ensureWorkerRunning()
    return copy
  }

  suspend fun deleteFrame(frameId: String) = withContext(Dispatchers.IO) {
    val target = _frames.value.firstOrNull { it.id == frameId } ?: return@withContext
    val remaining = _frames.value.filterNot { it.id == frameId }
    _frames.value = remaining
    saveFramesLocked(remaining)

    target.developedFileName?.let { File(developedDir, it).delete() }
    target.previewFileName?.let { File(previewsDir, it).delete() }
    // Only delete raw negative if no other copies share it
    val stillReferenced = remaining.any { it.rawFileName == target.rawFileName }
    if (!stillReferenced) {
      File(negativesDir, target.rawFileName).delete()
      target.originalPreviewFileName?.let { File(previewsDir, it).delete() }
    }
    _livePreviews.update { it - frameId }
  }

  suspend fun loadOrDecodeLinearNegative(frame: FilmFrame, maxLongEdge: Int = 2400): LinearImage =
    withContext(Dispatchers.Default) {
      val cacheKey = "${frame.rawFileName}@${String.format("%.2f", frame.cropZoomFactor)}@${frame.settings.aspectRatio.name}@${frame.settings.swapAspectOrientation}"
      synchronized(decodeCache) {
        decodeCache[cacheKey]?.let { return@withContext it }
      }
      val file = rawFileFor(frame)
      val decodedRaw = if (file.extension.lowercase() == "hraw") {
        readHrawFile(file)
      } else {
        // Decode slightly larger if we're going to apply a digital zoom crop so final resolution stays sharp
        val decodeEdge = if (frame.cropZoomFactor > 1.05f) {
          (maxLongEdge * frame.cropZoomFactor.coerceAtMost(2.0f)).toInt()
        } else {
          maxLongEdge
        }
        RawNegativeDecoder.decodeToLinear(file, maxLongEdge = decodeEdge)
      }
      val decoded = decodedRaw
        .centerCropZoom(frame.cropZoomFactor)
        .centerCropAspectRatio(frame.settings.aspectRatio, frame.settings.swapAspectOrientation)
      synchronized(decodeCache) {
        decodeCache[cacheKey] = decoded
      }
      decoded
    }

  /**
   * Decodes a fast, un-aspect-cropped 640px linear negative for real-time split-screen editing.
   * Keeping aspect crop out of the base buffer makes switching 4:3 / 3:2 / 1:1 / 16:9 / XPAN instantaneous!
   */
  suspend fun loadEditPreviewBaseNegative(frame: FilmFrame, maxLongEdge: Int = 640): LinearImage =
    withContext(Dispatchers.Default) {
      val file = rawFileFor(frame)
      val decodedRaw = if (file.extension.lowercase() == "hraw") {
        val full = readHrawFile(file)
        full.downsampleTo(maxLongEdge)
      } else {
        val decodeEdge = if (frame.cropZoomFactor > 1.05f) {
          (maxLongEdge * frame.cropZoomFactor.coerceAtMost(2.0f)).toInt()
        } else {
          maxLongEdge
        }
        RawNegativeDecoder.decodeToLinear(file, maxLongEdge = decodeEdge)
      }
      decodedRaw.centerCropZoom(frame.cropZoomFactor)
    }

  suspend fun renderMicroscope(
    frame: FilmFrame,
    normX: Float,
    normY: Float,
    magnification: Float,
    channel: MicroscopeChannel,
  ): MicroscopeResult = withContext(Dispatchers.Default) {
    val source = loadOrDecodeLinearNegative(frame)
    SilverHalidePhysicsEngine.renderMicroscopePatch(
      source = source,
      settings = frame.settings,
      normX = normX,
      normY = normY,
      magnification = magnification,
      channel = channel,
    )
  }

  // -------------------------------------------------------------------------
  // Export Helpers: Full-res JPEG, Original RAW, 32-bit Float TIFF, Share URI
  // -------------------------------------------------------------------------

  suspend fun exportJpegToGallery(frameId: String): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
      val frame = _frames.value.firstOrNull { it.id == frameId } ?: error("Frame not found")
      val devFile = developedFileFor(frame)?.takeIf { it.exists() } ?: error("Frame is not developed yet")
      val fileName = "HalideLab_${frame.settings.stock.shortCode.replace(" ", "")}_${frame.id}.jpg"
      val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/HalideLab")
        put(MediaStore.Images.Media.IS_PENDING, 1)
      }
      val resolver = context.contentResolver
      val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: error("Unable to create MediaStore image entry")
      resolver.openOutputStream(uri)?.use { out ->
        FileInputStream(devFile).use { input -> input.copyTo(out, 65536) }
      } ?: error("Unable to write to gallery")
      values.clear()
      values.put(MediaStore.Images.Media.IS_PENDING, 0)
      resolver.update(uri, values, null, null)
      "Saved JPEG to Pictures/HalideLab/$fileName"
    }
  }

  suspend fun exportOriginalRawToDownloads(frameId: String): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
      val frame = _frames.value.firstOrNull { it.id == frameId } ?: error("Frame not found")
      val rawFile = rawFileFor(frame)
      if (!rawFile.exists()) error("Original negative file missing")

      if (rawFile.extension.lowercase() == "hraw") {
        // Export synthetic linear float negative as a 32-bit float TIFF negative!
        val linear = loadOrDecodeLinearNegative(frame)
        val tmpTiff = File(context.cacheDir, "exports").apply { mkdirs() }.let { File(it, "raw_${frame.id}.tiff") }
        Tiff32Writer.writeFloat32Tiff(linear, tmpTiff)
        return@runCatching writeToDownloads(tmpTiff, "HalideLab_RAW_${frame.id}.tiff", "image/tiff")
      }

      val ext = rawFile.extension.lowercase().ifBlank { "dng" }
      val mime = if (ext == "dng") "image/x-adobe-dng" else "image/jpeg"
      writeToDownloads(rawFile, "HalideLab_ORIG_${frame.id}.$ext", mime)
    }
  }

  suspend fun exportTiff32ToDownloads(frameId: String): Result<String> = withContext(Dispatchers.Default) {
    runCatching {
      val frame = _frames.value.firstOrNull { it.id == frameId } ?: error("Frame not found")
      val source = loadOrDecodeLinearNegative(frame)
      val result = SilverHalidePhysicsEngine.develop(
        source = source,
        settings = frame.settings,
        fastMode = true,
        isPaused = { false },
        onProgress = {},
      )
      result.finalBitmap.recycle()

      val exportCache = File(context.cacheDir, "exports").apply { mkdirs() }
      val tmpTiff = File(exportCache, "HalideLab_32f_${frame.id}.tiff")
      Tiff32Writer.writeFloat32Tiff(result.linearScanned, tmpTiff)
      val msg = writeToDownloads(
        tmpTiff,
        "HalideLab_${frame.settings.stock.shortCode.replace(" ", "")}_32bit_${frame.id}.tiff",
        "image/tiff",
      )
      tmpTiff.delete()
      msg
    }
  }

  fun getShareUri(frameId: String): Uri? {
    val frame = _frames.value.firstOrNull { it.id == frameId } ?: return null
    val devFile = developedFileFor(frame)?.takeIf { it.exists() } ?: return null
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", devFile)
  }

  private fun writeToDownloads(srcFile: File, displayName: String, mimeType: String): String {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, displayName)
      put(MediaStore.Downloads.MIME_TYPE, mimeType)
      put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/HalideLab")
      put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      ?: error("Unable to create Download entry")
    resolver.openOutputStream(uri)?.use { out ->
      FileInputStream(srcFile).use { input -> input.copyTo(out, 65536) }
    } ?: error("Unable to write to Downloads")
    values.clear()
    values.put(MediaStore.Downloads.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    return "Saved to Downloads/HalideLab/$displayName"
  }

  // -------------------------------------------------------------------------
  // Background Darkroom Queue Worker
  // -------------------------------------------------------------------------

  private fun ensureWorkerRunning() {
    if (workerJob?.isActive == true) return
    workerJob = scope.launch {
      while (true) {
        if (_queuePaused.value) {
          delay(350)
          continue
        }
        val currentList = _frames.value
        // Prioritize any frame marked Fast Develop, then oldest queued frame (FIFO)
        val nextFrame = currentList
          .filter { it.status == FrameStatus.QUEUED }
          .sortedWith(compareByDescending<FilmFrame> { it.fastDevelop || (fastOverrides[it.id] == true) }.thenBy { it.createdAtMs })
          .firstOrNull()

        if (nextFrame == null) {
          break
        }

        processFrame(nextFrame.id)
      }
    }
  }

  private suspend fun processFrame(frameId: String) {
    val frame = _frames.value.firstOrNull { it.id == frameId } ?: return
    val isFast = frame.fastDevelop || (fastOverrides[frameId] == true)

    updateFrame(frameId) {
      it.copy(
        status = if (_queuePaused.value) FrameStatus.PAUSED else FrameStatus.DEVELOPING,
        progress = 0.02f,
        stageLabel = "Decoding linear RAW negative…",
        etaSeconds = if (isFast) 4 else 9,
        errorMessage = null,
      )
    }

    try {
      val source = loadOrDecodeLinearNegative(frame)

      // Generate or refresh original negative preview so Hold-to-Compare always matches orientation!
      val origPreviewName = frame.originalPreviewFileName ?: "orig_${frame.id}.jpg"
      val origFile = File(previewsDir, origPreviewName)
      val needsOrigRefresh = if (!origFile.exists()) {
        true
      } else {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(origFile.absolutePath, opts)
        val origRatio = opts.outWidth.toFloat() / maxOf(1, opts.outHeight).toFloat()
        val srcRatio = source.width.toFloat() / maxOf(1, source.height).toFloat()
        kotlin.math.abs(origRatio - srcRatio) > 0.04f
      }
      if (needsOrigRefresh) {
        val origBmp = source.toDisplayBitmap(maxDimension = 1200)
        saveJpeg(origBmp, origFile, 90)
        origBmp.recycle()
      }

      updateFrame(frameId) {
        it.copy(
          width = source.width,
          height = source.height,
          iso = it.iso ?: source.iso,
          shutterNs = it.shutterNs ?: source.shutterNs,
          cameraModel = it.cameraModel ?: source.cameraModel,
          originalPreviewFileName = origPreviewName,
        )
      }

      val result = SilverHalidePhysicsEngine.develop(
        source = source,
        settings = frame.settings,
        fastMode = isFast || (fastOverrides[frameId] == true),
        isPaused = { _queuePaused.value },
        onProgress = { prog ->
          prog.previewBitmap?.let { bmp ->
            _livePreviews.update { map -> map + (frameId to bmp) }
          }
          updateFrame(frameId) {
            it.copy(
              status = if (_queuePaused.value) FrameStatus.PAUSED else FrameStatus.DEVELOPING,
              progress = prog.progress,
              stageLabel = if (_queuePaused.value) "Queue paused" else prog.stageLabel,
              etaSeconds = prog.etaSeconds,
            )
          }
        },
      )

      val devName = "dev_${frameId}.jpg"
      val devFile = File(developedDir, devName)
      withContext(Dispatchers.IO) {
        saveJpeg(result.finalBitmap, devFile, 96)
      }
      val prevName = "prev_${frameId}.jpg"
      val thumb = Bitmap.createScaledBitmap(
        result.finalBitmap,
        minOf(720, result.finalBitmap.width),
        maxOf(1, (result.finalBitmap.height * (minOf(720, result.finalBitmap.width).toFloat() / result.finalBitmap.width)).toInt()),
        true,
      )
      withContext(Dispatchers.IO) {
        saveJpeg(thumb, File(previewsDir, prevName), 90)
      }
      thumb.recycle()
      result.finalBitmap.recycle()

      fastOverrides.remove(frameId)
      _livePreviews.update { it - frameId }
      _imageVersion.update { it + (frameId to System.currentTimeMillis()) }

      updateFrame(frameId) {
        it.copy(
          developedFileName = devName,
          previewFileName = prevName,
          status = FrameStatus.READY,
          progress = 1f,
          stageLabel = "Developed",
          etaSeconds = 0,
          fastDevelop = false,
          simulatedCrystalsMillions = result.simulatedCrystalsMillions,
        )
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (e: Throwable) {
      fastOverrides.remove(frameId)
      _livePreviews.update { it - frameId }
      updateFrame(frameId) {
        it.copy(
          status = FrameStatus.FAILED,
          stageLabel = "Development failed",
          errorMessage = e.message ?: "Unknown error",
        )
      }
    }
  }

  private fun saveJpeg(bitmap: Bitmap, file: File, quality: Int) {
    val tmp = File(file.parentFile, "${file.name}.tmp")
    FileOutputStream(tmp).use { out ->
      bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
    }
    tmp.renameTo(file)
  }

  private fun writeHrawFile(img: LinearImage, file: File) {
    DataOutputStream(BufferedOutputStream(FileOutputStream(file), 65536)).use { dos ->
      dos.writeInt(0x48524157) // "HRAW"
      dos.writeInt(img.width)
      dos.writeInt(img.height)
      val rgb = img.rgb
      for (v in rgb) {
        dos.writeFloat(v)
      }
    }
  }

  private fun readHrawFile(file: File): LinearImage {
    DataInputStream(BufferedInputStream(FileInputStream(file), 65536)).use { dis ->
      val magic = dis.readInt()
      require(magic == 0x48524157) { "Invalid HRAW file" }
      val w = dis.readInt()
      val h = dis.readInt()
      val rgb = FloatArray(w * h * 3)
      for (i in rgb.indices) {
        rgb[i] = dis.readFloat()
      }
      return LinearImage(w, h, rgb, isRaw = true, iso = 640, shutterNs = 16_666_667L, cameraModel = "HalideLab Synthetic 14-bit RAW")
    }
  }

  private fun queryDisplayName(uri: Uri): String? {
    return runCatching {
      context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
      }
    }.getOrNull()
  }
}
