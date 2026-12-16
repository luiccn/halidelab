package com.halidelab.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.halidelab.app.camera.CapturedNegativeResult
import com.halidelab.app.data.DarkroomRepository
import com.halidelab.app.engine.MicroscopeResult
import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.FilmAspectRatio
import com.halidelab.app.model.FilmFormat
import com.halidelab.app.model.FilmFrame
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.MicroscopeChannel
import com.halidelab.app.model.OpticalFilter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed interface HalideRoute {
  data object Camera : HalideRoute
  data object LightTable : HalideRoute
  data class FrameDetail(val frameId: String) : HalideRoute
  data class GrainMicroscope(val frameId: String) : HalideRoute
}

class HalideViewModel(application: Application) : AndroidViewModel(application) {
  init {
    com.halidelab.app.model.FilmStockCatalog.initialize(application.applicationContext)
  }

  val repository = DarkroomRepository(application.applicationContext)

  val frames: StateFlow<List<FilmFrame>> = repository.frames
  val queuePaused: StateFlow<Boolean> = repository.queuePaused
  val livePreviews = repository.livePreviews
  val imageVersion = repository.imageVersion

  private val _selectedStock = MutableStateFlow(FilmStock.defaultStock)
  val selectedStock: StateFlow<FilmStock> = _selectedStock.asStateFlow()

  private val _selectedOpticalFilter = MutableStateFlow(OpticalFilter.NONE)
  val selectedOpticalFilter: StateFlow<OpticalFilter> = _selectedOpticalFilter.asStateFlow()

  private val _selectedFilmFormat = MutableStateFlow(FilmFormat.FULL_FRAME_35MM)
  val selectedFilmFormat: StateFlow<FilmFormat> = _selectedFilmFormat.asStateFlow()

  private val _selectedAspectRatio = MutableStateFlow(FilmAspectRatio.NATIVE)
  val selectedAspectRatio: StateFlow<FilmAspectRatio> = _selectedAspectRatio.asStateFlow()

  private val _swapAspectOrientation = MutableStateFlow(false)
  val swapAspectOrientation: StateFlow<Boolean> = _swapAspectOrientation.asStateFlow()

  private val _backStack = MutableStateFlow<List<HalideRoute>>(listOf(HalideRoute.Camera))
  val backStack: StateFlow<List<HalideRoute>> = _backStack.asStateFlow()

  private val _busyExport = MutableStateFlow<String?>(null)
  val busyExport: StateFlow<String?> = _busyExport.asStateFlow()

  private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
  val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

  fun selectStock(stock: FilmStock) {
    _selectedStock.value = stock
  }

  fun selectOpticalFilter(filter: OpticalFilter) {
    _selectedOpticalFilter.value = filter
  }

  fun selectFilmFormat(format: FilmFormat) {
    _selectedFilmFormat.value = format
  }

  fun selectAspectRatio(aspectRatio: FilmAspectRatio) {
    _selectedAspectRatio.value = aspectRatio
    if (aspectRatio == FilmAspectRatio.NATIVE || aspectRatio == FilmAspectRatio.SQUARE_6X6) {
      _swapAspectOrientation.value = false
    }
  }

  fun toggleSwapAspectOrientation() {
    _swapAspectOrientation.value = !_swapAspectOrientation.value
  }

  fun navigateTo(route: HalideRoute) {
    _backStack.value = _backStack.value + route
  }

  fun popBack(): Boolean {
    val stack = _backStack.value
    return if (stack.size > 1) {
      _backStack.value = stack.dropLast(1)
      true
    } else {
      false
    }
  }

  fun openFrameDetail(frameId: String, autoFastDevelop: Boolean = false) {
    if (autoFastDevelop) {
      repository.enableFastDevelop(frameId)
    }
    navigateTo(HalideRoute.FrameDetail(frameId))
  }

  fun allocateCameraTarget(isRawDng: Boolean): Pair<String, File> =
    repository.allocateCameraNegativeFile(isRawDng)

  fun onPhotoCaptured(id: String, result: CapturedNegativeResult) {
    viewModelScope.launch {
      repository.enqueueCapturedFrame(
        id = id,
        rawFile = result.file,
        isRawDng = result.isRawDng,
        stock = _selectedStock.value,
        opticalFilter = _selectedOpticalFilter.value,
        filmFormat = _selectedFilmFormat.value,
        aspectRatio = _selectedAspectRatio.value,
        swapAspectOrientation = _swapAspectOrientation.value,
        iso = result.iso,
        shutterNs = result.shutterNs,
        evBias = result.evBias,
        focalLengthEq35Mm = result.focalLengthEq35Mm,
        cropZoomFactor = result.cropZoomFactor,
        cameraModel = result.cameraModel,
      )
      val tag = if (result.isRawDng) "RAW DNG" else "HQ"
      val mm = result.focalLengthEq35Mm?.let { " ${it}mm" } ?: ""
      _toastEvents.tryEmit("$tag$mm queued · Developing in ${_selectedStock.value.displayName}")
    }
  }

  fun importNegative(uri: Uri) {
    viewModelScope.launch {
      runCatching {
        repository.importNegativeFromUri(uri, _selectedStock.value)
      }.onSuccess { frame ->
        _toastEvents.tryEmit("Imported ${frame.title} · Developing…")
      }.onFailure { err ->
        _toastEvents.tryEmit("Import failed: ${err.message}")
      }
    }
  }

  fun generateSyntheticSample() {
    viewModelScope.launch {
      _toastEvents.tryEmit("Generating 14-bit HDR Neon Street test negative…")
      val frame = repository.createSyntheticNeonSample(_selectedStock.value)
      openFrameDetail(frame.id, autoFastDevelop = false)
    }
  }

  fun toggleQueuePaused() {
    repository.toggleQueuePaused()
  }

  fun enableFastDevelop(frameId: String) {
    repository.enableFastDevelop(frameId)
    _toastEvents.tryEmit("Fast Develop enabled")
  }

  fun redevelopFrame(frameId: String, settings: DevelopSettings) {
    viewModelScope.launch {
      repository.redevelopFrame(frameId, settings, fastDevelop = true)
      _toastEvents.tryEmit("Re-developing with ${settings.stock.displayName}…")
    }
  }

  fun developNewCopy(frameId: String, settings: DevelopSettings) {
    viewModelScope.launch {
      val copy = repository.developNewCopy(frameId, settings)
      if (copy != null) {
        _toastEvents.tryEmit("Developing new copy (${settings.stock.shortCode})…")
        _backStack.value = _backStack.value.dropLast(1) + HalideRoute.FrameDetail(copy.id)
      }
    }
  }

  fun deleteFrame(frameId: String) {
    viewModelScope.launch {
      repository.deleteFrame(frameId)
      popBack()
      _toastEvents.tryEmit("Frame deleted")
    }
  }

  fun exportJpeg(frameId: String) {
    viewModelScope.launch {
      _busyExport.value = "Saving full-resolution JPEG…"
      val res = repository.exportJpegToGallery(frameId)
      _busyExport.value = null
      _toastEvents.tryEmit(res.getOrElse { "Export failed: ${it.message}" })
    }
  }

  fun exportOriginalRaw(frameId: String) {
    viewModelScope.launch {
      _busyExport.value = "Exporting original RAW negative…"
      val res = repository.exportOriginalRawToDownloads(frameId)
      _busyExport.value = null
      _toastEvents.tryEmit(res.getOrElse { "RAW export failed: ${it.message}" })
    }
  }

  fun exportTiff32(frameId: String) {
    viewModelScope.launch {
      _busyExport.value = "Rendering 32-bit float TIFF…"
      val res = repository.exportTiff32ToDownloads(frameId)
      _busyExport.value = null
      _toastEvents.tryEmit(res.getOrElse { "TIFF export failed: ${it.message}" })
    }
  }

  fun getShareUri(frameId: String): Uri? = repository.getShareUri(frameId)

  suspend fun renderMicroscope(
    frame: FilmFrame,
    normX: Float,
    normY: Float,
    magnification: Float,
    channel: MicroscopeChannel,
  ): MicroscopeResult = repository.renderMicroscope(frame, normX, normY, magnification, channel)
}
