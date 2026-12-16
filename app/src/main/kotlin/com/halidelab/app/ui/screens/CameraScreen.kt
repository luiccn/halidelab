package com.halidelab.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.halidelab.app.camera.LiveFilmViewfinderShader
import com.halidelab.app.camera.RawCameraController
import com.halidelab.app.model.FilmAspectRatio
import com.halidelab.app.model.FilmFormat
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.FrameStatus
import com.halidelab.app.model.OpticalFilter
import com.halidelab.app.model.StockCategory
import com.halidelab.app.ui.HalideRoute
import com.halidelab.app.ui.HalideViewModel
import com.halidelab.app.ui.components.DiskImage
import com.halidelab.app.ui.components.formatEv
import com.halidelab.app.ui.components.formatShutterSpeed
import com.halidelab.app.ui.theme.CyanShadow
import com.halidelab.app.ui.theme.DarkroomBorder
import com.halidelab.app.ui.theme.DarkroomElevated
import com.halidelab.app.ui.theme.DarkroomSurface
import com.halidelab.app.ui.theme.DimSlate
import com.halidelab.app.ui.theme.FilmMist
import com.halidelab.app.ui.theme.HalationCrimson
import com.halidelab.app.ui.theme.ObsidianBg
import com.halidelab.app.ui.theme.SafelightAmber
import com.halidelab.app.ui.theme.SilverCream
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(viewModel: HalideViewModel) {
  val context = LocalContext.current
  val selectedStock by viewModel.selectedStock.collectAsState()
  val selectedOpticalFilter by viewModel.selectedOpticalFilter.collectAsState()
  val selectedFilmFormat by viewModel.selectedFilmFormat.collectAsState()
  val selectedAspectRatio by viewModel.selectedAspectRatio.collectAsState()
  val swapAspectOrientation by viewModel.swapAspectOrientation.collectAsState()
  val frames by viewModel.frames.collectAsState()
  val livePreviews by viewModel.livePreviews.collectAsState()
  val imageVersion by viewModel.imageVersion.collectAsState()

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    )
  }

  val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    hasCameraPermission = granted
  }

  val importLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      viewModel.importNegative(uri)
    }
  }

  LaunchedEffect(Unit) {
    if (!hasCameraPermission) {
      permissionLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  val cameraController = remember { RawCameraController(context) }
  val hud by cameraController.hudState.collectAsState()
  val lifecycleOwner = LocalLifecycleOwner.current
  var activeSurfaceTexture by remember { mutableStateOf<SurfaceTexture?>(null) }

  DisposableEffect(lifecycleOwner, hasCameraPermission) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          val st = activeSurfaceTexture
          if (hasCameraPermission && st != null && !cameraController.hudState.value.isOpen) {
            cameraController.start(st)
          }
        }
        Lifecycle.Event.ON_PAUSE -> {
          cameraController.stop()
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      cameraController.stop()
    }
  }

  var showStockSheet by remember { mutableStateOf(false) }
  var showAspectPicker by remember { mutableStateOf(false) }
  var showZoomSlider by remember { mutableStateOf(false) }
  var isPinchingZoom by remember { mutableStateOf(false) }
  var liveFilmPreview by remember { mutableStateOf(LiveFilmViewfinderShader.isSupported()) }
  var gridMode by remember { mutableStateOf(1) } // 0 = OFF, 1 = 3x3, 2 = GOLDEN
  var showHorizonLevel by remember { mutableStateOf(true) }
  var rollDegrees by remember { mutableFloatStateOf(0f) }
  var shutterFlashAlpha by remember { mutableFloatStateOf(0f) }
  var focusPoint by remember { mutableStateOf<Offset?>(null) }
  var viewfinderSize by remember { mutableStateOf(IntSize(1, 1)) }
  val currentZoomState by rememberUpdatedState(hud.zoomRatio)
  val minZoomState by rememberUpdatedState(hud.minZoomRatio)
  val maxZoomState by rememberUpdatedState(hud.maxZoomRatio)

  // Electronic horizon spirit level via Gravity/Accelerometer sensor
  DisposableEffect(showHorizonLevel) {
    if (!showHorizonLevel) {
      onDispose {}
    } else {
      val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
      val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
      val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
          val gx = event.values[0]
          val gy = event.values[1]
          val deg = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
          // Normalize relative to nearest 90° cardinal so portrait & landscape both zero out cleanly
          val nearestCardinal = ((deg / 90f).roundToInt() * 90f)
          val rel = deg - nearestCardinal
          rollDegrees = rollDegrees * 0.72f + rel * 0.28f
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
      }
      if (sm != null && sensor != null) {
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
      }
      onDispose {
        sm?.unregisterListener(listener)
      }
    }
  }

  LaunchedEffect(shutterFlashAlpha) {
    if (shutterFlashAlpha > 0f) {
      delay(95)
      shutterFlashAlpha = 0f
    }
  }

  LaunchedEffect(focusPoint, hud.aeAfLocked) {
    if (focusPoint != null && !hud.aeAfLocked) {
      delay(1800)
      focusPoint = null
    }
  }

  val activeQueueCount = frames.count { it.isInQueue }
  val developingFrame = frames.firstOrNull { it.status == FrameStatus.DEVELOPING || it.status == FrameStatus.PAUSED }
  val latestFrame = frames.firstOrNull()

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBg)
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    // -----------------------------------------------------------------
    // TOP TELEMETRY BAR: Film Stock · RAW Badge · Live Queue Status
    // -----------------------------------------------------------------
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      // Stock Pill Selector
      Row(
        modifier = Modifier
          .clip(RoundedCornerShape(8.dp))
          .background(DarkroomElevated)
          .border(1.dp, Color(selectedStock.accentHex).copy(alpha = 0.55f), RoundedCornerShape(8.dp))
          .clickable { showStockSheet = true }
          .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(Color(selectedStock.accentHex)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
          text = if (selectedOpticalFilter != OpticalFilter.NONE) {
            "${selectedStock.shortCode} · ${selectedOpticalFilter.shortLabel}"
          } else {
            selectedStock.displayName.uppercase()
          },
          style = MaterialTheme.typography.labelLarge,
          color = SilverCream,
        )
      }

      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hud.captureResolutionLabel.isNotBlank()) {
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(6.dp))
              .background(if (hud.supportsRaw) HalationCrimson.copy(alpha = 0.22f) else DarkroomElevated)
              .border(
                1.dp,
                if (hud.supportsRaw) HalationCrimson.copy(alpha = 0.6f) else DarkroomBorder,
                RoundedCornerShape(6.dp),
              )
              .padding(horizontal = 7.dp, vertical = 4.dp),
          ) {
            Text(
              text = if (hud.supportsRaw) "RAW DNG" else "JPEG",
              style = MaterialTheme.typography.labelSmall,
              color = if (hud.supportsRaw) SafelightAmber else FilmMist,
            )
          }
        }

        // Live developing queue badge (tap -> Light Table!)
        if (activeQueueCount > 0) {
          Row(
            modifier = Modifier
              .clip(RoundedCornerShape(8.dp))
              .background(SafelightAmber.copy(alpha = 0.16f))
              .border(1.dp, SafelightAmber.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
              .clickable {
                if (developingFrame != null) {
                  viewModel.openFrameDetail(developingFrame.id, autoFastDevelop = true)
                } else {
                  viewModel.navigateTo(HalideRoute.LightTable)
                }
              }
              .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            CircularProgressIndicator(
              progress = { developingFrame?.progress ?: 0.15f },
              modifier = Modifier.size(13.dp),
              strokeWidth = 2.dp,
              color = SafelightAmber,
              trackColor = DarkroomBorder,
            )
            Spacer(Modifier.width(6.dp))
            Text(
              text = if (developingFrame != null) {
                "${(developingFrame.progress * 100).roundToInt()}% · ${developingFrame.etaSeconds}s"
              } else {
                "$activeQueueCount QUEUED"
              },
              style = MaterialTheme.typography.labelSmall,
              color = SafelightAmber,
            )
          }
        }
      }
    }

    // -----------------------------------------------------------------
    // VIEWFINDER FRAME (3:4 Analog Ground Glass + Tap Focus / Long-Press Lock)
    // -----------------------------------------------------------------
    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .padding(horizontal = 8.dp)
        .clip(RoundedCornerShape(14.dp))
        .background(Color.Black)
        .border(1.dp, DarkroomBorder, RoundedCornerShape(14.dp))
        .onSizeChanged { viewfinderSize = it },
      contentAlignment = Alignment.Center,
    ) {
      if (hasCameraPermission) {
        val isHeldLandscape = hud.deviceRotationDegrees == 90 || hud.deviceRotationDegrees == 270
        val previewRatio = hud.previewAspectRatio.coerceIn(0.5f, 1.8f)

        // Lock TextureView + Optical Crop Frame Lines to exact sensor preview aspect ratio (zero stretching!)
        Box(
          modifier = Modifier
            .aspectRatio(previewRatio)
            .fillMaxSize()
            .onSizeChanged { viewfinderSize = it },
          contentAlignment = Alignment.Center,
        ) {
          AndroidView(
            factory = { ctx ->
              TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                  override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    activeSurfaceTexture = st
                    cameraController.start(st)
                  }

                  override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                  override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    activeSurfaceTexture = null
                    cameraController.stop()
                    return true
                  }

                  override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
              }
            },
            update = { tv ->
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (liveFilmPreview) {
                  runCatching {
                    tv.setRenderEffect(LiveFilmViewfinderShader.createRenderEffect(selectedStock, selectedOpticalFilter))
                  }.onFailure { tv.setRenderEffect(null) }
                } else {
                  tv.setRenderEffect(null)
                }
              }
            },
            modifier = Modifier
              .fillMaxSize()
              .pointerInput(hud.isOpen) {
                detectTransformGestures { _, _, zoomChange, _ ->
                  if (kotlin.math.abs(zoomChange - 1f) > 0.004f) {
                    isPinchingZoom = true
                    val nextZoom = (currentZoomState * zoomChange).coerceIn(minZoomState, maxZoomState)
                    cameraController.setZoomRatio(nextZoom)
                  }
                }
              }
              .pointerInput(hud.isOpen) {
                detectTapGestures(
                  onTap = { offset ->
                    isPinchingZoom = false
                    val nx = (offset.x / viewfinderSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val ny = (offset.y / viewfinderSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    focusPoint = offset
                    cameraController.tapToFocusAndMeter(nx, ny, lock = false)
                  },
                  onLongPress = { offset ->
                    isPinchingZoom = false
                    val nx = (offset.x / viewfinderSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val ny = (offset.y / viewfinderSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    focusPoint = offset
                    cameraController.tapToFocusAndMeter(nx, ny, lock = true)
                  },
                )
              },
          )

          // Orientation-Aware Sensor-Maximizing Panoramic Crop Mask + Grid + Horizon Level
          Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // On a portrait-locked 3:4 viewfinder, `h` is ALWAYS the sensor's 4000px long edge!
            // - swapAspectOrientation == false (MAX SENSOR): aligns aspect ratio's long side with sensor long edge (`h`),
            //   maximizing sensor pixels (+78%!) vertically (24:65 / 9:16 / 2:3) AND horizontally (65:24 / 16:9 / 3:2) when held sideways!
            // - swapAspectOrientation == true (CROSS-CROP): aligns along sensor short edge (`w`) for one-handed horizontal strip.
            var cLeft = 0f
            var cTop = 0f
            var cW = w
            var cH = h
            val baseRatio = selectedAspectRatio.ratioLongToShort
            if (baseRatio != null) {
              val sensorBoxIsTall = h >= w
              val useTallBox = if (swapAspectOrientation) !sensorBoxIsTall else sensorBoxIsTall
              val targetWOverH = if (useTallBox) (1f / baseRatio) else baseRatio
              val curWOverH = w / h.coerceAtLeast(1f)
              if (curWOverH > targetWOverH) {
                cH = h
                cW = (h * targetWOverH).coerceIn(16f, w)
                cLeft = (w - cW) * 0.5f
              } else {
                cW = w
                cH = (w / targetWOverH).coerceIn(16f, h)
                cTop = (h - cH) * 0.5f
              }
            }
            val cRight = cLeft + cW
            val cBottom = cTop + cH

            if (selectedAspectRatio != FilmAspectRatio.NATIVE) {
              val maskColor = Color(0xD9070709)
              if (cTop > 0.5f) {
                drawRect(maskColor, topLeft = Offset(0f, 0f), size = Size(w, cTop))
                drawRect(maskColor, topLeft = Offset(0f, cBottom), size = Size(w, h - cBottom))
              }
              if (cLeft > 0.5f) {
                drawRect(maskColor, topLeft = Offset(0f, cTop), size = Size(cLeft, cH))
                drawRect(maskColor, topLeft = Offset(cRight, cTop), size = Size(w - cRight, cH))
              }
              val frameStroke = if (selectedAspectRatio == FilmAspectRatio.XPAN_65_24) {
                SafelightAmber.copy(alpha = 0.85f)
              } else {
                SilverCream.copy(alpha = 0.72f)
              }
              drawRect(frameStroke, topLeft = Offset(cLeft, cTop), size = Size(cW, cH), style = Stroke(width = 1.6f))
              val tick = 16f
              val cornerCol = SafelightAmber
              drawLine(cornerCol, Offset(cLeft, cTop), Offset(cLeft + tick, cTop), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cLeft, cTop), Offset(cLeft, cTop + tick), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cRight - tick, cTop), Offset(cRight, cTop), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cRight, cTop), Offset(cRight, cTop + tick), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cLeft, cBottom), Offset(cLeft + tick, cBottom), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cLeft, cBottom - tick), Offset(cLeft, cBottom), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cRight - tick, cBottom), Offset(cRight, cBottom), strokeWidth = 3f)
              drawLine(cornerCol, Offset(cRight, cBottom - tick), Offset(cRight, cBottom), strokeWidth = 3f)
            }

            if (gridMode == 1) {
              val strokeColor = Color.White.copy(alpha = 0.16f)
              drawLine(strokeColor, Offset(cLeft + cW / 3f, cTop), Offset(cLeft + cW / 3f, cBottom), strokeWidth = 1f)
              drawLine(strokeColor, Offset(cLeft + 2f * cW / 3f, cTop), Offset(cLeft + 2f * cW / 3f, cBottom), strokeWidth = 1f)
              drawLine(strokeColor, Offset(cLeft, cTop + cH / 3f), Offset(cRight, cTop + cH / 3f), strokeWidth = 1f)
              drawLine(strokeColor, Offset(cLeft, cTop + 2f * cH / 3f), Offset(cRight, cTop + 2f * cH / 3f), strokeWidth = 1f)
            } else if (gridMode == 2) {
              val strokeColor = SafelightAmber.copy(alpha = 0.18f)
              val phi1 = 0.382f
              val phi2 = 0.618f
              drawLine(strokeColor, Offset(cLeft + cW * phi1, cTop), Offset(cLeft + cW * phi1, cBottom), strokeWidth = 1f)
              drawLine(strokeColor, Offset(cLeft + cW * phi2, cTop), Offset(cLeft + cW * phi2, cBottom), strokeWidth = 1f)
              drawLine(strokeColor, Offset(cLeft, cTop + cH * phi1), Offset(cRight, cTop + cH * phi1), strokeWidth = 1f)
              drawLine(strokeColor, Offset(cLeft, cTop + cH * phi2), Offset(cRight, cTop + cH * phi2), strokeWidth = 1f)
            }

            val cx = cLeft + cW / 2f
            val cy = cTop + cH / 2f
            drawCircle(Color.White.copy(alpha = 0.16f), radius = 14f, center = Offset(cx, cy), style = Stroke(width = 1f))

            if (showHorizonLevel) {
              val isLevel = abs(rollDegrees) <= 1.5f
              val levelCol = if (isLevel) Color(0xFF4ADE80).copy(alpha = 0.88f) else SafelightAmber.copy(alpha = 0.65f)
              val rad = Math.toRadians((-rollDegrees).toDouble())
              val dx = (cos(rad) * 58.0).toFloat()
              val dy = (sin(rad) * 58.0).toFloat()
              val innerDx = (cos(rad) * 20.0).toFloat()
              val innerDy = (sin(rad) * 20.0).toFloat()
              drawLine(Color.White.copy(alpha = 0.35f), Offset(cx - 72f, cy), Offset(cx - 62f, cy), strokeWidth = 1.5f)
              drawLine(Color.White.copy(alpha = 0.35f), Offset(cx + 62f, cy), Offset(cx + 72f, cy), strokeWidth = 1.5f)
              drawLine(levelCol, Offset(cx - dx, cy - dy), Offset(cx - innerDx, cy - innerDy), strokeWidth = if (isLevel) 2.5f else 1.8f)
              drawLine(levelCol, Offset(cx + innerDx, cy + innerDy), Offset(cx + dx, cy + dy), strokeWidth = if (isLevel) 2.5f else 1.8f)
            }
          }

          // Focus / Metering reticle aligned directly to sensor coordinates
          focusPoint?.let { pt ->
            val reticleColor = if (hud.aeAfLocked) SafelightAmber else SilverCream
            val reticlePx = with(LocalDensity.current) { 64.dp.toPx() }
            Box(
              modifier = Modifier
                .align(Alignment.TopStart)
                .offset {
                  IntOffset(
                    (pt.x - reticlePx / 2f).roundToInt(),
                    (pt.y - reticlePx / 2f).roundToInt(),
                  )
                }
                .size(64.dp)
                .border(1.5.dp, reticleColor, RoundedCornerShape(4.dp)),
            )
          }
        }

        // Top-Left Aspect Ratio / Orientation-Aware Panoramic Crop Pill + Max/Flip Toggle
        Column(
          modifier = Modifier
            .align(Alignment.TopStart)
            .padding(top = 10.dp, start = 10.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(
                  if (selectedAspectRatio != FilmAspectRatio.NATIVE || showAspectPicker) {
                    SafelightAmber.copy(alpha = 0.90f)
                  } else {
                    ObsidianBg.copy(alpha = 0.72f)
                  },
                )
                .border(
                  1.dp,
                  if (selectedAspectRatio != FilmAspectRatio.NATIVE || showAspectPicker) SafelightAmber else DarkroomBorder,
                  RoundedCornerShape(6.dp),
                )
                .clickable { showAspectPicker = !showAspectPicker }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
              Text(
                text = selectedAspectRatio.badgeFor(isHeldLandscape, swapAspectOrientation),
                style = MaterialTheme.typography.labelSmall,
                color = if (selectedAspectRatio != FilmAspectRatio.NATIVE || showAspectPicker) ObsidianBg else SilverCream,
              )
            }

            if (selectedAspectRatio != FilmAspectRatio.NATIVE && selectedAspectRatio != FilmAspectRatio.SQUARE_6X6) {
              Box(
                modifier = Modifier
                  .clip(RoundedCornerShape(6.dp))
                  .background(if (swapAspectOrientation) CyanShadow.copy(alpha = 0.85f) else ObsidianBg.copy(alpha = 0.76f))
                  .border(1.dp, if (swapAspectOrientation) CyanShadow else DarkroomBorder, RoundedCornerShape(6.dp))
                  .clickable { viewModel.toggleSwapAspectOrientation() }
                  .padding(horizontal = 6.dp, vertical = 4.dp),
              ) {
                Text(
                  text = if (swapAspectOrientation) "↻ CROP" else "MAX",
                  style = MaterialTheme.typography.labelSmall,
                  color = if (swapAspectOrientation) ObsidianBg else Color(0xFF4ADE80),
                )
              }
            }
          }

          if (showAspectPicker) {
            Row(
              modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(ObsidianBg.copy(alpha = 0.88f))
                .border(1.dp, DarkroomBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 5.dp, vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              FilmAspectRatio.entries.forEach { ar ->
                val active = selectedAspectRatio == ar
                Box(
                  modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (active) SafelightAmber else Color.Transparent)
                    .clickable {
                      viewModel.selectAspectRatio(ar)
                      showAspectPicker = false
                    }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                  Text(
                    text = ar.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) ObsidianBg else SilverCream,
                  )
                }
              }
            }
          }
        }

        // Compact Viewfinder HUD Pills (Top-Right: LIVE FILM GPU toggle · GRID · LEVEL)
        Row(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 10.dp, end = 10.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (LiveFilmViewfinderShader.isSupported()) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(if (liveFilmPreview) SafelightAmber.copy(alpha = 0.88f) else ObsidianBg.copy(alpha = 0.72f))
                .border(1.dp, if (liveFilmPreview) SafelightAmber else DarkroomBorder, RoundedCornerShape(6.dp))
                .clickable { liveFilmPreview = !liveFilmPreview }
                .padding(horizontal = 7.dp, vertical = 4.dp),
            ) {
              Text(
                text = if (liveFilmPreview) "LIVE FILM" else "RAW VIEW",
                style = MaterialTheme.typography.labelSmall,
                color = if (liveFilmPreview) ObsidianBg else SilverCream,
              )
            }
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(6.dp))
              .background(if (gridMode > 0) DarkroomElevated.copy(alpha = 0.85f) else ObsidianBg.copy(alpha = 0.65f))
              .border(1.dp, if (gridMode > 0) CyanShadow.copy(alpha = 0.6f) else DarkroomBorder, RoundedCornerShape(6.dp))
              .clickable { gridMode = (gridMode + 1) % 3 }
              .padding(horizontal = 7.dp, vertical = 4.dp),
          ) {
            Text(
              text = when (gridMode) {
                1 -> "3×3"
                2 -> "PHI"
                else -> "NO GRID"
              },
              style = MaterialTheme.typography.labelSmall,
              color = if (gridMode > 0) SilverCream else FilmMist,
            )
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(6.dp))
              .background(if (showHorizonLevel) DarkroomElevated.copy(alpha = 0.85f) else ObsidianBg.copy(alpha = 0.65f))
              .border(1.dp, if (showHorizonLevel) CyanShadow.copy(alpha = 0.6f) else DarkroomBorder, RoundedCornerShape(6.dp))
              .clickable { showHorizonLevel = !showHorizonLevel }
              .padding(horizontal = 7.dp, vertical = 4.dp),
          ) {
            Text(
              text = "LVL",
              style = MaterialTheme.typography.labelSmall,
              color = if (showHorizonLevel) SilverCream else FilmMist,
            )
          }
        }

        // AE/AF Lock badge (tap to release)
        if (hud.aeAfLocked) {
          Row(
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(top = 12.dp)
              .clip(RoundedCornerShape(6.dp))
              .background(SafelightAmber)
              .clickable {
                cameraController.unlockAeAf()
                focusPoint = null
              }
              .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(Icons.Rounded.Lock, contentDescription = null, tint = ObsidianBg, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(4.dp))
            Text("AE/AF LOCK · TAP TO RESET", style = MaterialTheme.typography.labelSmall, color = ObsidianBg)
          }
        }

        // Live Optical Lens Picker & Continuous Zoom Controls (bottom of viewfinder)
        if (hud.lensPresets.isNotEmpty() || hud.maxZoomRatio > 1.05f) {
          Column(
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .padding(bottom = 12.dp, start = 12.dp, end = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            // Optional continuous zoom slider (toggled by tapping active zoom pill or pinching)
            if (showZoomSlider || isPinchingZoom) {
              Row(
                modifier = Modifier
                  .fillMaxWidth(0.88f)
                  .clip(RoundedCornerShape(14.dp))
                  .background(ObsidianBg.copy(alpha = 0.80f))
                  .border(1.dp, DarkroomBorder, RoundedCornerShape(14.dp))
                  .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = String.format("%.1f×", hud.zoomRatio),
                  style = MaterialTheme.typography.labelSmall,
                  color = SafelightAmber,
                )
                val logMin = ln(hud.minZoomRatio.toDouble().coerceAtLeast(0.1)).toFloat()
                val logMax = ln(hud.maxZoomRatio.toDouble().coerceAtLeast(1.1)).toFloat()
                val logCur = ln(hud.zoomRatio.toDouble().coerceAtLeast(0.1)).toFloat().coerceIn(logMin, logMax)
                Slider(
                  value = logCur,
                  onValueChange = { v ->
                    cameraController.setZoomRatio(kotlin.math.exp(v.toDouble()).toFloat())
                  },
                  valueRange = logMin..logMax,
                  modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
                  colors = SliderDefaults.colors(
                    thumbColor = SafelightAmber,
                    activeTrackColor = SafelightAmber,
                    inactiveTrackColor = DarkroomBorder,
                  ),
                )
                Text(
                  text = "${hud.currentEq35Mm}mm",
                  style = MaterialTheme.typography.labelSmall,
                  color = SilverCream,
                )
              }
              Spacer(Modifier.height(6.dp))
            }

            // Optical Lens & Zoom Preset Pills (e.g., 0.6× 14mm · 1× 23mm · 2× · 3.2× 75mm · 5×)
            Row(
              modifier = Modifier
                .clip(RoundedCornerShape(22.dp))
                .background(ObsidianBg.copy(alpha = 0.76f))
                .border(1.dp, DarkroomBorder, RoundedCornerShape(22.dp))
                .padding(horizontal = 5.dp, vertical = 4.dp),
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              val closestPreset = hud.lensPresets.minByOrNull { kotlin.math.abs(it.zoomRatio - hud.zoomRatio) }
              hud.lensPresets.forEach { preset ->
                val isSelected = closestPreset == preset && kotlin.math.abs(preset.zoomRatio - hud.zoomRatio) < 0.25f
                Box(
                  modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (isSelected) SafelightAmber else Color.Transparent)
                    .clickable {
                      if (isSelected) {
                        showZoomSlider = !showZoomSlider
                        isPinchingZoom = false
                      } else {
                        isPinchingZoom = false
                        cameraController.setZoomRatio(preset.zoomRatio, immediateRebind = true)
                      }
                    }
                    .padding(horizontal = if (isSelected) 11.dp else 9.dp, vertical = 5.dp),
                ) {
                  Text(
                    text = if (isSelected) "${preset.label} · ${hud.currentEq35Mm}mm" else preset.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) ObsidianBg else SilverCream,
                  )
                }
              }

              // If user pinched to a custom zoom far from any preset, show live custom zoom pill
              if (closestPreset != null && kotlin.math.abs(closestPreset.zoomRatio - hud.zoomRatio) >= 0.25f) {
                Box(
                  modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(SafelightAmber)
                    .clickable {
                      showZoomSlider = !showZoomSlider
                      isPinchingZoom = false
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                  Text(
                    text = "${String.format("%.1f×", hud.zoomRatio)} · ${hud.currentEq35Mm}mm",
                    style = MaterialTheme.typography.labelSmall,
                    color = ObsidianBg,
                  )
                }
              }
            }
          }
        }

        // Mechanical shutter blink feedback
        androidx.compose.animation.AnimatedVisibility(
          visible = shutterFlashAlpha > 0f,
          enter = fadeIn(),
          exit = fadeOut(),
          modifier = Modifier.fillMaxSize(),
        ) {
          Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.78f)))
        }

        // Camera error overlay
        hud.errorMessage?.let { err ->
          Column(
            modifier = Modifier
              .align(Alignment.Center)
              .padding(24.dp)
              .clip(RoundedCornerShape(12.dp))
              .background(DarkroomSurface.copy(alpha = 0.94f))
              .border(1.dp, DarkroomBorder, RoundedCornerShape(12.dp))
              .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Text("Camera unavailable", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(err, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(
                onClick = {
                  activeSurfaceTexture?.let { cameraController.start(it) }
                },
                colors = ButtonDefaults.buttonColors(containerColor = SafelightAmber, contentColor = ObsidianBg),
              ) {
                Text("Retry Camera")
              }
              OutlinedButton(onClick = { viewModel.navigateTo(HalideRoute.LightTable) }) {
                Text("Light Table", color = SilverCream)
              }
            }
          }
        }
      } else {
        // Permission needed card (Import RAW works independently!)
        Column(
          modifier = Modifier.padding(28.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = SafelightAmber, modifier = Modifier.size(44.dp))
          Spacer(Modifier.height(12.dp))
          Text("Camera Access Required for Shooting", style = MaterialTheme.typography.titleMedium)
          Spacer(Modifier.height(6.dp))
          Text(
            "HalideLab captures linear RAW negatives from your rear camera. You can also import existing DNG/RAW files without camera access.",
            style = MaterialTheme.typography.bodySmall,
          )
          Spacer(Modifier.height(16.dp))
          Button(
            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            colors = ButtonDefaults.buttonColors(containerColor = SafelightAmber, contentColor = ObsidianBg),
          ) {
            Text("Grant Camera Permission")
          }
          Spacer(Modifier.height(8.dp))
          OutlinedButton(onClick = { viewModel.navigateTo(HalideRoute.LightTable) }) {
            Text("Open Light Table & Import RAW", color = SilverCream)
          }
        }
      }
    }

    // -----------------------------------------------------------------
    // EXPOSURE CONTROL DECK (Auto EV vs Manual ISO + Shutter Speed)
    // -----------------------------------------------------------------
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        // AUTO / MANUAL toggle
        Row(
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(DarkroomSurface)
            .border(1.dp, DarkroomBorder, RoundedCornerShape(8.dp))
            .padding(2.dp),
        ) {
          val autoActive = !hud.manualMode
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(6.dp))
              .background(if (autoActive) DarkroomElevated else Color.Transparent)
              .clickable { cameraController.setManualMode(false) }
              .padding(horizontal = 10.dp, vertical = 5.dp),
          ) {
            Text("AUTO EV", style = MaterialTheme.typography.labelSmall, color = if (autoActive) SafelightAmber else DimSlate)
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(6.dp))
              .background(if (!autoActive) DarkroomElevated else Color.Transparent)
              .clickable(enabled = hud.supportsManualExposure) { cameraController.setManualMode(true) }
              .padding(horizontal = 10.dp, vertical = 5.dp),
          ) {
            Text(
              "MANUAL",
              style = MaterialTheme.typography.labelSmall,
              color = when {
                !hud.supportsManualExposure -> DimSlate.copy(alpha = 0.45f)
                !autoActive -> SafelightAmber
                else -> FilmMist
              },
            )
          }
        }

        // Live Metered Telemetry
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
          val shownIso = if (hud.manualMode) hud.manualIso else (hud.meteredIso ?: selectedStock.isoRating)
          val shownShutter = if (hud.manualMode) hud.manualShutterNs else hud.meteredShutterNs
          Text("ISO $shownIso", style = MaterialTheme.typography.labelMedium, color = SilverCream)
          Text(formatShutterSpeed(shownShutter), style = MaterialTheme.typography.labelMedium, color = SilverCream)
          if (!hud.manualMode) {
            Text(
              formatEv(hud.evDisplayValue),
              style = MaterialTheme.typography.labelMedium,
              color = if (hud.evSteps == 0) FilmMist else SafelightAmber,
            )
          }
        }
      }

      Spacer(Modifier.height(6.dp))

      if (!hud.manualMode) {
        // Auto EV compensation slider
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text("EV", style = MaterialTheme.typography.labelSmall, color = DimSlate)
          Slider(
            value = hud.evSteps.toFloat(),
            onValueChange = { cameraController.setEvSteps(it.roundToInt()) },
            valueRange = hud.evMinSteps.toFloat()..hud.evMaxSteps.toFloat(),
            modifier = Modifier
              .weight(1f)
              .padding(horizontal = 8.dp),
            colors = SliderDefaults.colors(
              thumbColor = SafelightAmber,
              activeTrackColor = SafelightAmber,
              inactiveTrackColor = DarkroomBorder,
            ),
          )
          Text(
            "RESET",
            style = MaterialTheme.typography.labelSmall,
            color = if (hud.evSteps != 0) SafelightAmber else DimSlate,
            modifier = Modifier.clickable { cameraController.setEvSteps(0) },
          )
        }
      } else {
        // Manual Mode: Lock ISO + Dial Shutter Speed
        val isoPresets = listOf(100, 200, 400, 640, 800, 1600, 3200)
          .filter { it in hud.isoRange }
          .ifEmpty { listOf(hud.isoRange.first, hud.isoRange.last) }

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("ISO", style = MaterialTheme.typography.labelSmall, color = DimSlate)
          isoPresets.forEach { isoVal ->
            val selected = hud.manualIso == isoVal
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(if (selected) SafelightAmber else DarkroomSurface)
                .border(1.dp, if (selected) SafelightAmber else DarkroomBorder, RoundedCornerShape(6.dp))
                .clickable { cameraController.setManualIso(isoVal) }
                .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
              Text(
                "$isoVal",
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) ObsidianBg else SilverCream,
              )
            }
          }
        }

        // Logarithmic shutter speed slider (1/4000s .. 1/2s)
        val minLog = ln(hud.shutterRangeNs.first.toDouble()).toFloat()
        val maxLog = ln(hud.shutterRangeNs.last.toDouble()).toFloat()
        val curLog = ln(hud.manualShutterNs.toDouble()).toFloat().coerceIn(minLog, maxLog)

        Row(verticalAlignment = Alignment.CenterVertically) {
          Text("SS", style = MaterialTheme.typography.labelSmall, color = DimSlate)
          Slider(
            value = curLog,
            onValueChange = { v ->
              val ns = kotlin.math.exp(v.toDouble()).toLong()
              cameraController.setManualShutterNs(ns)
            },
            valueRange = minLog..maxLog,
            modifier = Modifier
              .weight(1f)
              .padding(horizontal = 8.dp),
            colors = SliderDefaults.colors(
              thumbColor = SafelightAmber,
              activeTrackColor = SafelightAmber,
              inactiveTrackColor = DarkroomBorder,
            ),
          )
          Text(
            formatShutterSpeed(hud.manualShutterNs),
            style = MaterialTheme.typography.labelSmall,
            color = SafelightAmber,
          )
        }
      }
    }

    // -----------------------------------------------------------------
    // BOTTOM SHUTTER BAR: Light Table · Mechanical Shutter · Import RAW
    // -----------------------------------------------------------------
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 24.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      // Light Table Thumbnail Button
      Box(
        modifier = Modifier
          .size(56.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(DarkroomSurface)
          .border(1.5.dp, if (activeQueueCount > 0) SafelightAmber else DarkroomBorder, RoundedCornerShape(10.dp))
          .clickable { viewModel.navigateTo(HalideRoute.LightTable) },
        contentAlignment = Alignment.Center,
      ) {
        val liveThumb = latestFrame?.let { livePreviews[it.id] }
        val fileThumb = latestFrame?.let {
          viewModel.repository.previewFileFor(it)?.takeIf { f -> f.exists() }
            ?: viewModel.repository.developedFileFor(it)?.takeIf { f -> f.exists() }
            ?: viewModel.repository.originalPreviewFileFor(it)?.takeIf { f -> f.exists() }
        }
        when {
          liveThumb != null -> Image(
            bitmap = liveThumb.asImageBitmap(),
            contentDescription = "Light table",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
          fileThumb != null -> DiskImage(
            file = fileThumb,
            versionKey = imageVersion[latestFrame.id] ?: 0L,
            maxDimension = 200,
            contentDescription = "Light table",
            modifier = Modifier.fillMaxSize(),
          )
          else -> Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Light Table", tint = FilmMist)
        }
        if (frames.isNotEmpty()) {
          Box(
            modifier = Modifier
              .align(Alignment.BottomEnd)
              .padding(3.dp)
              .clip(RoundedCornerShape(4.dp))
              .background(ObsidianBg.copy(alpha = 0.82f))
              .padding(horizontal = 4.dp, vertical = 1.dp),
          ) {
            Text("${frames.size}", style = MaterialTheme.typography.labelSmall, color = SilverCream)
          }
        }
      }

      // Tactile Mechanical Shutter Release
      val shutterRingScale by animateFloatAsState(if (hud.isCapturing) 0.88f else 1f, label = "shutter")
      Box(
        modifier = Modifier
          .size((76 * shutterRingScale).dp)
          .clip(CircleShape)
          .border(3.dp, SilverCream, CircleShape)
          .padding(5.dp)
          .clip(CircleShape)
          .background(if (hud.isCapturing) SafelightAmber else SilverCream)
          .clickable(enabled = hasCameraPermission && hud.isOpen && !hud.isCapturing) {
            shutterFlashAlpha = 1f
            val (id, outFile) = viewModel.allocateCameraTarget(hud.supportsRaw)
            cameraController.captureNegative(outFile) { res ->
              res.onSuccess { captured ->
                viewModel.onPhotoCaptured(id, captured)
              }
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        if (hud.isCapturing) {
          CircularProgressIndicator(
            modifier = Modifier.size(26.dp),
            strokeWidth = 2.5.dp,
            color = ObsidianBg,
          )
        } else {
          Box(
            modifier = Modifier
              .size(22.dp)
              .clip(CircleShape)
              .background(Color(selectedStock.accentHex).copy(alpha = 0.18f)),
          )
        }
      }

      // Bring Your Own Negatives (Import RAW / DNG / Photo)
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
          .size(56.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(DarkroomSurface)
          .border(1.dp, DarkroomBorder, RoundedCornerShape(10.dp))
          .clickable {
            importLauncher.launch(arrayOf("image/*", "image/x-adobe-dng", "application/octet-stream"))
          },
        verticalArrangement = Arrangement.Center,
      ) {
        Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "Import RAW", tint = SilverCream, modifier = Modifier.size(22.dp))
        Text("IMPORT", style = MaterialTheme.typography.labelSmall, color = FilmMist)
      }
    }
  }

  // -----------------------------------------------------------------
  // FILM STOCK SELECTOR SHEET (10 Stocks Grouped by Emulsion Family)
  // -----------------------------------------------------------------
  if (showStockSheet) {
    ModalBottomSheet(
      onDismissRequest = { showStockSheet = false },
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
      containerColor = DarkroomSurface,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp, vertical = 8.dp)
          .navigationBarsPadding(),
      ) {
        Text("LOAD FILM STOCK (${FilmStock.entries.size} EMULSIONS)", style = MaterialTheme.typography.labelLarge, color = SafelightAmber)
        Spacer(Modifier.height(4.dp))
        Text(
          "Every stock simulates multi-layer silver halide crystals, spectral sensitivity, subtractive CMY DIR couplers, H&D curves, and gelatin MTF.",
          style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(10.dp))

        // Optical Filter & Film Format Strip
        Text("OPTICAL LENS FILTER & FORMAT", style = MaterialTheme.typography.labelSmall, color = CyanShadow)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
          FilmFormat.entries.forEach { fmt ->
            val sel = selectedFilmFormat == fmt
            Box(
              modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(if (sel) SafelightAmber else ObsidianBg)
                .border(1.dp, if (sel) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
                .clickable { viewModel.selectFilmFormat(fmt) }
                .padding(vertical = 7.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(fmt.shortLabel, style = MaterialTheme.typography.labelSmall, color = if (sel) ObsidianBg else FilmMist)
            }
          }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
          OpticalFilter.entries.forEach { filt ->
            val sel = selectedOpticalFilter == filt
            Box(
              modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(7.dp))
                .background(if (sel) SafelightAmber else ObsidianBg)
                .border(1.dp, if (sel) SafelightAmber else DarkroomBorder, RoundedCornerShape(7.dp))
                .clickable { viewModel.selectOpticalFilter(filt) }
                .padding(vertical = 6.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(filt.shortLabel, style = MaterialTheme.typography.labelSmall, color = if (sel) ObsidianBg else FilmMist)
            }
          }
        }
        Spacer(Modifier.height(8.dp))

        StockCategory.entries.forEach { category ->
          val stocksInCat = FilmStock.entries.filter { it.category == category }
          Spacer(Modifier.height(10.dp))
          Text(
            text = category.title,
            style = MaterialTheme.typography.labelSmall,
            color = CyanShadow,
            modifier = Modifier.padding(bottom = 4.dp),
          )
          stocksInCat.forEach { stock ->
            val isSelected = stock == selectedStock
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (isSelected) DarkroomElevated else ObsidianBg)
                .border(
                  1.5.dp,
                  if (isSelected) Color(stock.accentHex) else DarkroomBorder,
                  RoundedCornerShape(12.dp),
                )
                .clickable {
                  viewModel.selectStock(stock)
                  showStockSheet = false
                }
                .padding(13.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Box(
                    modifier = Modifier
                      .size(10.dp)
                      .clip(CircleShape)
                      .background(Color(stock.accentHex)),
                  )
                  Spacer(Modifier.width(8.dp))
                  Text(stock.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Text("ISO ${stock.isoRating}", style = MaterialTheme.typography.labelMedium, color = Color(stock.accentHex))
              }
              Spacer(Modifier.height(3.dp))
              Text(stock.balanceLabel, style = MaterialTheme.typography.labelSmall, color = FilmMist)
              Spacer(Modifier.height(3.dp))
              Text(stock.description, style = MaterialTheme.typography.bodySmall)
            }
          }
        }
        Spacer(Modifier.height(18.dp))
      }
    }
  }
}
