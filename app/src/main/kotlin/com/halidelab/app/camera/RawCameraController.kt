package com.halidelab.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PhysicalLensSpec(
  val physicalId: String,
  val focalLengthMm: Float,
  val eq35Mm: Int,
  val opticalZoom: Float,
  val supportsRaw: Boolean,
  val rawSize: Size?,
  val jpegSize: Size?,
)

data class ZoomLensPreset(
  val zoomRatio: Float,
  val label: String,
  val eq35Mm: Int,
  val physicalId: String?,
  val isNativeOptical: Boolean,
)

data class CameraHudState(
  val isOpen: Boolean = false,
  val isCapturing: Boolean = false,
  val supportsRaw: Boolean = false,
  val supportsManualExposure: Boolean = false,
  val activeCameraId: String? = null,
  val activePhysicalId: String? = null,
  val captureResolutionLabel: String = "",
  val sensorOrientation: Int = 90,
  val deviceRotationDegrees: Int = 0,
  val previewAspectRatio: Float = 3f / 4f,
  // Multi-lens & Zoom state
  val zoomRatio: Float = 1.0f,
  val minZoomRatio: Float = 1.0f,
  val maxZoomRatio: Float = 8.0f,
  val baseEq35Mm: Int = 24,
  val currentEq35Mm: Int = 24,
  val lensPresets: List<ZoomLensPreset> = emptyList(),
  // Exposure & Focus state
  val manualMode: Boolean = false,
  val aeAfLocked: Boolean = false,
  val evSteps: Int = 0,
  val evMinSteps: Int = -12,
  val evMaxSteps: Int = 12,
  val evStepSize: Float = 0.333f,
  val manualIso: Int = 640,
  val isoRange: IntRange = 50..3200,
  val manualShutterNs: Long = 16_666_667L,
  val shutterRangeNs: LongRange = 250_000L..500_000_000L,
  // Live metered readouts from sensor
  val meteredIso: Int? = null,
  val meteredShutterNs: Long? = null,
  val errorMessage: String? = null,
) {
  val evDisplayValue: Float get() = evSteps * evStepSize
}

data class CapturedNegativeResult(
  val file: File,
  val isRawDng: Boolean,
  val iso: Int?,
  val shutterNs: Long?,
  val evBias: Float,
  val focalLengthEq35Mm: Int?,
  val cropZoomFactor: Float,
  val cameraModel: String,
)

/**
 * Native Camera2 controller supporting:
 * - Logical multi-camera smooth zoom (CONTROL_ZOOM_RATIO across Ultrawide / Main / Telephoto)
 * - Automatic discovery of physical rear lenses & 35mm-equivalent focal lengths
 * - True per-lens RAW_SENSOR DNG capture via OutputConfiguration.setPhysicalCameraId (with graceful fallback)
 * - Tap-to-focus & spot metering, long-press AE/AF lock, Auto EV, and Manual ISO + Shutter Speed
 * - Physical OrientationEventListener for accurate portrait & landscape EXIF/DNG rotation
 */
class RawCameraController(private val context: Context) {

  private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
  private val _hudState = MutableStateFlow(CameraHudState())
  val hudState: StateFlow<CameraHudState> = _hudState.asStateFlow()

  private var backgroundThread: HandlerThread? = null
  private var backgroundHandler: Handler? = null

  private var cameraDevice: CameraDevice? = null
  private var captureSession: CameraCaptureSession? = null
  private var previewSurfaceTexture: SurfaceTexture? = null
  private var previewSurface: Surface? = null
  private var imageReader: ImageReader? = null

  private var logicalCameraId: String? = null
  private var logicalCharacteristics: CameraCharacteristics? = null
  private var isLogicalMultiCamera: Boolean = false
  private var physicalLenses: List<PhysicalLensSpec> = emptyList()
  private var activePhysicalLens: PhysicalLensSpec? = null
  private var activeStreamPhysicalId: String? = null
  private var useLogicalFallbackJpeg: Boolean = false
  private var activeArray: Rect = Rect(0, 0, 4000, 3000)
  private var pendingRebindRunnable: Runnable? = null

  private var pendingOutputFile: File? = null
  private var pendingCaptureCallback: ((Result<CapturedNegativeResult>) -> Unit)? = null
  private var pendingImage: Image? = null
  private var pendingResult: TotalCaptureResult? = null
  private var isRawStreamActive: Boolean = false
  private var lastMeteredIso: Int? = null
  private var lastMeteredShutterNs: Long? = null
  private var activeMeteringRect: MeteringRectangle? = null

  @Volatile
  private var deviceRotationDegrees: Int = 0

  private val orientationListener = object : OrientationEventListener(context) {
    override fun onOrientationChanged(orientation: Int) {
      if (orientation == ORIENTATION_UNKNOWN) return
      val snapped = when {
        orientation >= 315 || orientation < 45 -> 0
        orientation in 45 until 135 -> 90
        orientation in 135 until 225 -> 180
        else -> 270
      }
      if (snapped != deviceRotationDegrees) {
        deviceRotationDegrees = snapped
        _hudState.update { it.copy(deviceRotationDegrees = snapped) }
      }
    }
  }

  private fun computeCaptureRotationDegrees(): Int {
    val sensorOrient = _hudState.value.sensorOrientation
    return (sensorOrient + deviceRotationDegrees) % 360
  }

  fun start(surfaceTexture: SurfaceTexture) {
    previewSurfaceTexture = surfaceTexture
    if (orientationListener.canDetectOrientation()) {
      orientationListener.enable()
    }
    startBackgroundThread()
    val targetId = choosePrimaryRearLogicalCamera()
    if (targetId == null) {
      _hudState.update { it.copy(errorMessage = "No rear camera detected on this device.") }
      return
    }
    logicalCameraId = targetId
    openCamera(targetId)
  }

  fun stop() {
    orientationListener.disable()
    closeSessionAndCamera()
    stopBackgroundThread()
  }

  private fun choosePrimaryRearLogicalCamera(): String? {
    var bestLogical: String? = null
    var bestRaw: String? = null
    var firstBack: String? = null
    runCatching {
      for (id in cameraManager.cameraIdList) {
        val chars = cameraManager.getCameraCharacteristics(id)
        if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
        if (firstBack == null) firstBack = id
        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val hasRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        val isMulti = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)
        if (isMulti && hasRaw && bestLogical == null) bestLogical = id
        if (hasRaw && bestRaw == null) bestRaw = id
      }
    }
    return bestLogical ?: bestRaw ?: firstBack
  }

  private fun computeEq35Mm(chars: CameraCharacteristics): Int {
    val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return 24
    val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return 24
    val diag = hypot(physSize.width.toDouble(), physSize.height.toDouble())
    if (diag <= 0.1) return 24
    return (focal * (43.266615 / diag)).roundToInt().coerceIn(10, 400)
  }

  private fun discoverPhysicalLensesAndPresets(chars: CameraCharacteristics) {
    val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
    isLogicalMultiCamera = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)

    val zoomRange: Range<Float> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1.0f, 8.0f)
    } else {
      val maxDig = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4.0f
      Range(1.0f, maxDig)
    }
    val minZ = zoomRange.lower.coerceIn(0.3f, 1.0f)
    val maxZ = zoomRange.upper.coerceIn(1.0f, 30.0f)
    val baseEq35 = computeEq35Mm(chars)

    val discovered = mutableListOf<PhysicalLensSpec>()
    if (isLogicalMultiCamera) {
      val physIds = runCatching { chars.physicalCameraIds }.getOrDefault(emptySet())
      for (pid in physIds) {
        val pChars = runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull() ?: continue
        val pCaps = pChars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val pRaw = pCaps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        val pMap = pChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
        val pRawSize = if (pRaw) pMap.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height } else null
        val pJpegSize = pMap.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
        val pFocal = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.5f
        val pEq35 = computeEq35Mm(pChars)
        val ratio = (pEq35.toFloat() / baseEq35.toFloat()).coerceIn(minZ, maxZ)
        // Snap ratio near 1.0 to exact 1.0, and ultrawide near minZ to exact minZ
        val cleanRatio = when {
          abs(ratio - 1.0f) < 0.08f -> 1.0f
          ratio < 0.85f && abs(ratio - minZ) < 0.12f -> minZ
          else -> (ratio * 10f).roundToInt() / 10f
        }
        discovered.add(
          PhysicalLensSpec(
            physicalId = pid,
            focalLengthMm = pFocal,
            eq35Mm = pEq35,
            opticalZoom = cleanRatio,
            supportsRaw = pRaw && pRawSize != null,
            rawSize = pRawSize,
            jpegSize = pJpegSize,
          ),
        )
      }
    }

    physicalLenses = discovered
      .distinctBy { (it.opticalZoom * 10f).roundToInt() }
      .sortedBy { it.opticalZoom }

    // Build clean optical + intermediate crop presets (e.g., 0.6x · 1x · 2x · 3.2x · 5x)
    val presets = mutableListOf<ZoomLensPreset>()
    if (physicalLenses.isNotEmpty()) {
      physicalLenses.forEach { lens ->
        presets.add(
          ZoomLensPreset(
            zoomRatio = lens.opticalZoom,
            label = formatZoomLabel(lens.opticalZoom),
            eq35Mm = lens.eq35Mm,
            physicalId = lens.physicalId,
            isNativeOptical = true,
          ),
        )
      }
      // Add helpful 2x (46mm) portrait crop if no physical lens sits near 2x
      if (maxZ >= 2.0f && presets.none { abs(it.zoomRatio - 2.0f) < 0.35f }) {
        val mainLens = physicalLenses.minByOrNull { abs(it.opticalZoom - 1.0f) }
        presets.add(
          ZoomLensPreset(
            zoomRatio = 2.0f,
            label = "2×",
            eq35Mm = (baseEq35 * 2),
            physicalId = mainLens?.physicalId,
            isNativeOptical = false,
          ),
        )
      }
      // Add 5x telephoto step if zoom range allows and no optical lens sits near 5x
      if (maxZ >= 5.0f && presets.none { abs(it.zoomRatio - 5.0f) < 0.6f }) {
        val teleLens = physicalLenses.lastOrNull()
        presets.add(
          ZoomLensPreset(
            zoomRatio = 5.0f,
            label = "5×",
            eq35Mm = (baseEq35 * 5),
            physicalId = teleLens?.physicalId,
            isNativeOptical = false,
          ),
        )
      }
    } else {
      // Single-lens or non-logical multi-camera fallback using zoom range
      if (minZ < 0.9f) {
        presets.add(ZoomLensPreset(minZ, formatZoomLabel(minZ), (baseEq35 * minZ).roundToInt(), null, true))
      }
      presets.add(ZoomLensPreset(1.0f, "1×", baseEq35, null, true))
      if (maxZ >= 2.0f) presets.add(ZoomLensPreset(2.0f, "2×", baseEq35 * 2, null, false))
      if (maxZ >= 3.0f) presets.add(ZoomLensPreset(3.0f, "3×", baseEq35 * 3, null, false))
      if (maxZ >= 5.0f) presets.add(ZoomLensPreset(5.0f, "5×", baseEq35 * 5, null, false))
    }

    val sortedPresets = presets.sortedBy { it.zoomRatio }
    val initialZoom = _hudState.value.zoomRatio.coerceIn(minZ, maxZ)
    activePhysicalLens = pickPhysicalLensForZoom(initialZoom)

    _hudState.update {
      it.copy(
        zoomRatio = initialZoom,
        minZoomRatio = minZ,
        maxZoomRatio = maxZ,
        baseEq35Mm = baseEq35,
        currentEq35Mm = (baseEq35 * initialZoom).roundToInt(),
        lensPresets = sortedPresets,
        activePhysicalId = activePhysicalLens?.physicalId,
      )
    }
  }

  private fun pickPhysicalLensForZoom(zoom: Float): PhysicalLensSpec? {
    if (physicalLenses.isEmpty()) return null
    // Pick the highest optical zoom lens whose opticalZoom <= zoom + 0.04f (or widest lens if below all)
    return physicalLenses.lastOrNull { zoom + 0.04f >= it.opticalZoom } ?: physicalLenses.first()
  }

  private fun formatZoomLabel(z: Float): String {
    val rounded = (z * 10f).roundToInt() / 10f
    return if (abs(rounded - rounded.roundToInt()) < 0.05f) {
      "${rounded.roundToInt()}×"
    } else {
      String.format("%.1f×", rounded)
    }
  }

  @SuppressLint("MissingPermission")
  private fun openCamera(cameraId: String) {
    val handler = backgroundHandler ?: return
    try {
      val chars = cameraManager.getCameraCharacteristics(cameraId)
      logicalCharacteristics = chars
      activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)
      discoverPhysicalLensesAndPresets(chars)

      val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
      val supportsManual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
      val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(-12, 12)
      val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.333f
      val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(50, 3200)
      val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        ?: Range(250_000L, 500_000_000L)
      val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

      _hudState.update {
        it.copy(
          activeCameraId = cameraId,
          supportsManualExposure = supportsManual,
          sensorOrientation = sensorOrient,
          evMinSteps = evRange.lower,
          evMaxSteps = evRange.upper,
          evStepSize = evStep,
          evSteps = it.evSteps.coerceIn(evRange.lower, evRange.upper),
          isoRange = isoRange.lower..min(isoRange.upper, 12800),
          manualIso = it.manualIso.coerceIn(isoRange.lower, min(isoRange.upper, 12800)),
          shutterRangeNs = max(125_000L, expRange.lower)..min(2_000_000_000L, expRange.upper),
          manualShutterNs = it.manualShutterNs.coerceIn(max(125_000L, expRange.lower), min(2_000_000_000L, expRange.upper)),
          errorMessage = null,
        )
      }

      cameraManager.openCamera(
        cameraId,
        object : CameraDevice.StateCallback() {
          override fun onOpened(camera: CameraDevice) {
            cameraDevice = camera
            _hudState.update { it.copy(isOpen = true, errorMessage = null) }
            configureSessionForActiveLens(preferPhysicalRaw = true)
          }

          override fun onDisconnected(camera: CameraDevice) {
            camera.close()
            cameraDevice = null
            _hudState.update { it.copy(isOpen = false) }
          }

          override fun onError(camera: CameraDevice, error: Int) {
            camera.close()
            cameraDevice = null
            _hudState.update { it.copy(isOpen = false, errorMessage = "Camera error ($error)") }
          }
        },
        handler,
      )
    } catch (e: Throwable) {
      _hudState.update { it.copy(isOpen = false, errorMessage = e.message ?: "Failed to open camera") }
    }
  }

  private fun configureSessionForActiveLens(preferPhysicalRaw: Boolean) {
    val device = cameraDevice ?: return
    val st = previewSurfaceTexture ?: return
    val handler = backgroundHandler ?: return
    val logChars = logicalCharacteristics ?: return

    val targetPhys = activePhysicalLens
    val bindPhysicalRaw = preferPhysicalRaw && isLogicalMultiCamera && targetPhys != null && targetPhys.supportsRaw && targetPhys.rawSize != null

    val logCaps = logChars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
    val logSupportsRaw = logCaps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
    val logMap = logChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return

    val captureSize: Size
    val captureFormat: Int

    if (bindPhysicalRaw) {
      val physSize = targetPhys.rawSize
      captureSize = physSize
      captureFormat = ImageFormat.RAW_SENSOR
      isRawStreamActive = true
      activeStreamPhysicalId = targetPhys.physicalId
      useLogicalFallbackJpeg = false
    } else if (preferPhysicalRaw && !isLogicalMultiCamera && logSupportsRaw) {
      val rSize = logMap.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
      if (rSize != null) {
        captureSize = rSize
        captureFormat = ImageFormat.RAW_SENSOR
        isRawStreamActive = true
      } else {
        captureSize = logMap.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: Size(1920, 1440)
        captureFormat = ImageFormat.JPEG
        isRawStreamActive = false
      }
      activeStreamPhysicalId = null
      useLogicalFallbackJpeg = !isRawStreamActive
    } else {
      // Fallback: Logical high-res JPEG natively honors CONTROL_ZOOM_RATIO across all rear lenses!
      captureSize = logMap.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: Size(1920, 1440)
      captureFormat = ImageFormat.JPEG
      isRawStreamActive = false
      activeStreamPhysicalId = null
      useLogicalFallbackJpeg = true
    }

    val mp = (captureSize.width.toLong() * captureSize.height) / 1_000_000f
    val resLabel = "${String.format("%.0f", mp)}MP ${if (isRawStreamActive) "RAW DNG" else "HQ"}"

    val previewSizes = logMap.getOutputSizes(SurfaceTexture::class.java)
    val targetAspect = captureSize.width.toFloat() / captureSize.height.toFloat()
    val bestPreview = previewSizes
      ?.filter { it.width <= 1920 && it.height <= 1440 }
      ?.minByOrNull { abs((it.width.toFloat() / it.height.toFloat()) - targetAspect) + abs(it.width - 1440) * 0.0002f }
      ?: Size(1440, 1080)

    st.setDefaultBufferSize(bestPreview.width, bestPreview.height)
    val sensorOrient = _hudState.value.sensorOrientation
    _hudState.update {
      it.copy(
        supportsRaw = isRawStreamActive,
        captureResolutionLabel = resLabel,
        activePhysicalId = targetPhys?.physicalId,
        previewAspectRatio = if (sensorOrient == 90 || sensorOrient == 270) {
          bestPreview.height.toFloat() / bestPreview.width.toFloat()
        } else {
          bestPreview.width.toFloat() / bestPreview.height.toFloat()
        },
      )
    }

    runCatching { captureSession?.close() }
    captureSession = null

    imageReader?.close()
    imageReader = ImageReader.newInstance(captureSize.width, captureSize.height, captureFormat, 2).apply {
      setOnImageAvailableListener({ reader ->
        val img = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
        synchronized(this@RawCameraController) {
          pendingImage?.close()
          pendingImage = img
          tryCompletePendingCaptureLocked()
        }
      }, handler)
    }

    previewSurface?.release()
    previewSurface = Surface(st)
    val reader = imageReader!!

    val previewOut = OutputConfiguration(previewSurface!!)
    val captureOut = OutputConfiguration(reader.surface).apply {
      if (bindPhysicalRaw && activeStreamPhysicalId != null) {
        setPhysicalCameraId(activeStreamPhysicalId)
      }
    }

    val executor = Executor { command -> handler.post(command) }
    val sessionConfig = SessionConfiguration(
      SessionConfiguration.SESSION_REGULAR,
      listOf(previewOut, captureOut),
      executor,
      object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(session: CameraCaptureSession) {
          captureSession = session
          updateRepeatingPreview()
        }

        override fun onConfigureFailed(session: CameraCaptureSession) {
          if (bindPhysicalRaw) {
            // HAL declined physical RAW binding for this sub-lens -> seamlessly fall back to logical HQ JPEG
            configureSessionForActiveLens(preferPhysicalRaw = false)
          } else {
            _hudState.update { it.copy(errorMessage = "Camera preview configuration failed") }
          }
        }
      },
    )

    runCatching {
      device.createCaptureSession(sessionConfig)
    }.onFailure {
      if (bindPhysicalRaw) {
        configureSessionForActiveLens(preferPhysicalRaw = false)
      } else {
        _hudState.update { s -> s.copy(errorMessage = it.message ?: "Session failed") }
      }
    }
  }

  fun setZoomRatio(targetZoom: Float, immediateRebind: Boolean = false) {
    val s = _hudState.value
    val clamped = targetZoom.coerceIn(s.minZoomRatio, s.maxZoomRatio)
    val newPhys = pickPhysicalLensForZoom(clamped)
    val physChanged = isLogicalMultiCamera && newPhys?.physicalId != activePhysicalLens?.physicalId

    activePhysicalLens = newPhys
    _hudState.update {
      it.copy(
        zoomRatio = clamped,
        currentEq35Mm = (it.baseEq35Mm * clamped).roundToInt(),
        activePhysicalId = newPhys?.physicalId,
      )
    }

    // Update live preview zoom immediately at 60fps
    updateRepeatingPreview()

    // Debounce physical RAW stream rebinding so smooth pinching never thrashes CaptureSessions
    if (physChanged && cameraDevice != null && !_hudState.value.isCapturing) {
      val handler = backgroundHandler ?: return
      pendingRebindRunnable?.let { handler.removeCallbacks(it) }
      val runnable = Runnable {
        if (cameraDevice != null && !_hudState.value.isCapturing) {
          configureSessionForActiveLens(preferPhysicalRaw = true)
        }
      }
      pendingRebindRunnable = runnable
      handler.postDelayed(runnable, if (immediateRebind) 0L else 280L)
    }
  }

  private fun applyExposureAndZoomSettings(builder: CaptureRequest.Builder) {
    val state = _hudState.value
    builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
    builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)

    // Smooth optical + digital zoom across all rear lenses
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, state.zoomRatio)
    } else if (state.zoomRatio > 1.01f) {
      val cropW = (activeArray.width() / state.zoomRatio).roundToInt()
      val cropH = (activeArray.height() / state.zoomRatio).roundToInt()
      val left = (activeArray.width() - cropW) / 2
      val top = (activeArray.height() - cropH) / 2
      builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
    }

    if (state.manualMode && state.supportsManualExposure) {
      builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
      builder.set(CaptureRequest.SENSOR_SENSITIVITY, state.manualIso)
      builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, state.manualShutterNs)
    } else {
      builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
      builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, state.evSteps)
      builder.set(CaptureRequest.CONTROL_AE_LOCK, state.aeAfLocked)
    }

    activeMeteringRect?.let { rect ->
      builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(rect))
      builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(rect))
    }

    builder.set(
      CaptureRequest.CONTROL_AF_MODE,
      if (state.aeAfLocked) CaptureRequest.CONTROL_AF_MODE_AUTO else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
    )
  }

  private fun updateRepeatingPreview() {
    val device = cameraDevice ?: return
    val session = captureSession ?: return
    val surface = previewSurface ?: return
    val handler = backgroundHandler ?: return

    runCatching {
      val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
      builder.addTarget(surface)
      applyExposureAndZoomSettings(builder)
      session.setRepeatingRequest(
        builder.build(),
        object : CameraCaptureSession.CaptureCallback() {
          override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
          ) {
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            if (iso != lastMeteredIso || exp != lastMeteredShutterNs) {
              lastMeteredIso = iso
              lastMeteredShutterNs = exp
              _hudState.update { it.copy(meteredIso = iso, meteredShutterNs = exp) }
            }
          }
        },
        handler,
      )
    }
  }

  fun setEvSteps(steps: Int) {
    val s = _hudState.value
    val clamped = steps.coerceIn(s.evMinSteps, s.evMaxSteps)
    _hudState.update { it.copy(evSteps = clamped, manualMode = false) }
    updateRepeatingPreview()
  }

  fun setManualMode(enabled: Boolean) {
    val s = _hudState.value
    if (enabled && !s.supportsManualExposure) return
    val seedIso = (s.meteredIso ?: s.manualIso).coerceIn(s.isoRange.first, s.isoRange.last)
    val seedShutter = (s.meteredShutterNs ?: s.manualShutterNs).coerceIn(s.shutterRangeNs.first, s.shutterRangeNs.last)
    _hudState.update {
      it.copy(
        manualMode = enabled,
        aeAfLocked = false,
        manualIso = if (enabled) seedIso else it.manualIso,
        manualShutterNs = if (enabled) seedShutter else it.manualShutterNs,
      )
    }
    updateRepeatingPreview()
  }

  fun setManualIso(iso: Int) {
    val s = _hudState.value
    _hudState.update { it.copy(manualMode = true, manualIso = iso.coerceIn(s.isoRange.first, s.isoRange.last)) }
    updateRepeatingPreview()
  }

  fun setManualShutterNs(shutterNs: Long) {
    val s = _hudState.value
    _hudState.update {
      it.copy(
        manualMode = true,
        manualShutterNs = shutterNs.coerceIn(s.shutterRangeNs.first, s.shutterRangeNs.last),
      )
    }
    updateRepeatingPreview()
  }

  fun tapToFocusAndMeter(normX: Float, normY: Float, lock: Boolean) {
    val device = cameraDevice ?: return
    val session = captureSession ?: return
    val surface = previewSurface ?: return
    val handler = backgroundHandler ?: return

    val sensorOrient = _hudState.value.sensorOrientation
    val sx: Float
    val sy: Float
    when (sensorOrient) {
      90 -> { sx = normY; sy = 1f - normX }
      270 -> { sx = 1f - normY; sy = normX }
      180 -> { sx = 1f - normX; sy = 1f - normY }
      else -> { sx = normX; sy = normY }
    }
    val cx = (activeArray.left + sx * activeArray.width()).roundToInt()
    val cy = (activeArray.top + sy * activeArray.height()).roundToInt()
    val halfW = (activeArray.width() * 0.08f).roundToInt()
    val halfH = (activeArray.height() * 0.08f).roundToInt()
    val rect = Rect(
      (cx - halfW).coerceIn(activeArray.left, activeArray.right - 2),
      (cy - halfH).coerceIn(activeArray.top, activeArray.bottom - 2),
      (cx + halfW).coerceIn(activeArray.left + 2, activeArray.right),
      (cy + halfH).coerceIn(activeArray.top + 2, activeArray.bottom),
    )
    activeMeteringRect = MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    _hudState.update { it.copy(aeAfLocked = lock) }

    runCatching {
      val trigger = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
      trigger.addTarget(surface)
      applyExposureAndZoomSettings(trigger)
      trigger.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
      if (!_hudState.value.manualMode) {
        trigger.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
      }
      session.capture(trigger.build(), null, handler)
      updateRepeatingPreview()
    }
  }

  fun unlockAeAf() {
    activeMeteringRect = null
    _hudState.update { it.copy(aeAfLocked = false) }
    updateRepeatingPreview()
  }

  fun captureNegative(outputFile: File, onComplete: (Result<CapturedNegativeResult>) -> Unit) {
    val device = cameraDevice
    val session = captureSession
    val reader = imageReader
    val handler = backgroundHandler
    if (device == null || session == null || reader == null || handler == null) {
      onComplete(Result.failure(IllegalStateException("Camera is not ready")))
      return
    }
    if (_hudState.value.isCapturing) return

    _hudState.update { it.copy(isCapturing = true) }
    synchronized(this) {
      pendingOutputFile = outputFile
      pendingCaptureCallback = onComplete
      pendingImage?.close()
      pendingImage = null
      pendingResult = null
    }

    try {
      val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
      builder.addTarget(reader.surface)
      previewSurface?.let { builder.addTarget(it) }
      applyExposureAndZoomSettings(builder)
      builder.set(CaptureRequest.JPEG_ORIENTATION, computeCaptureRotationDegrees())
      builder.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)

      session.capture(
        builder.build(),
        object : CameraCaptureSession.CaptureCallback() {
          override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
          ) {
            synchronized(this@RawCameraController) {
              pendingResult = result
              tryCompletePendingCaptureLocked()
            }
          }

          override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: android.hardware.camera2.CaptureFailure,
          ) {
            failPendingCapture(IllegalStateException("Capture failed (reason=${failure.reason})"))
          }
        },
        handler,
      )
    } catch (e: Throwable) {
      failPendingCapture(e)
    }
  }

  private fun tryCompletePendingCaptureLocked() {
    val img = pendingImage ?: return
    val res = pendingResult ?: return
    val outFile = pendingOutputFile ?: return
    val cb = pendingCaptureCallback ?: return

    pendingImage = null
    pendingResult = null
    pendingOutputFile = null
    pendingCaptureCallback = null

    try {
      val physId = activeStreamPhysicalId
      val dngChars = if (physId != null) {
        runCatching { cameraManager.getCameraCharacteristics(physId) }.getOrNull() ?: logicalCharacteristics
      } else {
        logicalCharacteristics
      }
      val dngResult: CaptureResult = if (physId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        res.physicalCameraTotalResults[physId] ?: res
      } else {
        res
      }

      if (isRawStreamActive && dngChars != null) {
        DngCreator(dngChars, dngResult).use { dngCreator ->
          val orientation = when (computeCaptureRotationDegrees()) {
            90 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90
            180 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180
            270 -> androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270
            else -> androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
          }
          dngCreator.setOrientation(orientation)
          FileOutputStream(outFile).use { fos ->
            dngCreator.writeImage(fos, img)
          }
        }
      } else {
        val buf = img.planes[0].buffer
        val bytes = ByteArray(buf.remaining())
        buf.get(bytes)
        FileOutputStream(outFile).use { it.write(bytes) }
      }
      img.close()

      // For RAW captures, sensor output is uncropped -> compute residual digital crop above the physical lens's optical zoom.
      // For JPEG fallback, the HAL already cropped the JPEG to CONTROL_ZOOM_RATIO.
      val state = _hudState.value
      val opticalBase = activePhysicalLens?.opticalZoom ?: 1.0f
      val residualCrop = if (isRawStreamActive) {
        (state.zoomRatio / opticalBase).coerceAtLeast(1.0f)
      } else {
        1.0f
      }

      val capturedIso = dngResult.get(CaptureResult.SENSOR_SENSITIVITY) ?: res.get(CaptureResult.SENSOR_SENSITIVITY) ?: state.meteredIso
      val capturedShutter = dngResult.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: state.meteredShutterNs
      val model = "${Build.MANUFACTURER} ${Build.MODEL}"
      _hudState.update { it.copy(isCapturing = false) }
      cb(
        Result.success(
          CapturedNegativeResult(
            file = outFile,
            isRawDng = isRawStreamActive,
            iso = capturedIso,
            shutterNs = capturedShutter,
            evBias = state.evDisplayValue,
            focalLengthEq35Mm = state.currentEq35Mm,
            cropZoomFactor = residualCrop,
            cameraModel = model,
          ),
        ),
      )
    } catch (e: Throwable) {
      img.close()
      _hudState.update { it.copy(isCapturing = false) }
      cb(Result.failure(e))
    }
  }

  private fun failPendingCapture(t: Throwable) {
    val cb: ((Result<CapturedNegativeResult>) -> Unit)?
    synchronized(this) {
      pendingImage?.close()
      pendingImage = null
      pendingResult = null
      pendingOutputFile = null
      cb = pendingCaptureCallback
      pendingCaptureCallback = null
    }
    _hudState.update { it.copy(isCapturing = false) }
    cb?.invoke(Result.failure(t))
  }

  private fun closeSessionAndCamera() {
    pendingRebindRunnable?.let { backgroundHandler?.removeCallbacks(it) }
    pendingRebindRunnable = null
    runCatching { captureSession?.close() }
    captureSession = null
    runCatching { cameraDevice?.close() }
    cameraDevice = null
    runCatching { imageReader?.close() }
    imageReader = null
    runCatching { previewSurface?.release() }
    previewSurface = null
    _hudState.update { it.copy(isOpen = false, isCapturing = false) }
  }

  private fun startBackgroundThread() {
    if (backgroundThread != null) return
    backgroundThread = HandlerThread("HalideCamera2").also {
      it.start()
      backgroundHandler = Handler(it.looper)
    }
  }

  private fun stopBackgroundThread() {
    backgroundThread?.quitSafely()
    runCatching { backgroundThread?.join(500) }
    backgroundThread = null
    backgroundHandler = null
  }
}
