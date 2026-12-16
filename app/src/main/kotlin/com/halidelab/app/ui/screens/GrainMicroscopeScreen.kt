package com.halidelab.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.halidelab.app.engine.MicroscopeResult
import com.halidelab.app.model.MicroscopeChannel
import com.halidelab.app.ui.HalideViewModel
import com.halidelab.app.ui.components.DiskImage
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

/**
 * Interactive Grain Microscope ("Look Inside the Film"):
 * Pan anywhere across the negative to inspect simulated silver halide crystals & CMY dye clouds
 * up close and observe how grain density and crystal diameter shift from shadows to highlights.
 */
@Composable
fun GrainMicroscopeScreen(frameId: String, viewModel: HalideViewModel) {
  val frames by viewModel.frames.collectAsState()
  val imageVersion by viewModel.imageVersion.collectAsState()
  val frame = frames.firstOrNull { it.id == frameId } ?: return

  var normX by remember { mutableFloatStateOf(0.5f) }
  var normY by remember { mutableFloatStateOf(0.45f) }
  var magnification by remember { mutableFloatStateOf(12f) }
  var channel by remember { mutableStateOf(MicroscopeChannel.COMPOSITE) }

  var result by remember { mutableStateOf<MicroscopeResult?>(null) }
  var isRendering by remember { mutableStateOf(true) }
  var minimapSize by remember { mutableStateOf(IntSize(1, 1)) }
  var viewportSize by remember { mutableStateOf(IntSize(1, 1)) }

  LaunchedEffect(frame.id, normX, normY, magnification, channel, frame.settings) {
    isRendering = true
    delay(28) // Smooth debounce during fast drag
    result = runCatching {
      viewModel.renderMicroscope(frame, normX, normY, magnification, channel)
    }.getOrNull()
    isRendering = false
  }

  val overviewFile = remember(frame.previewFileName, frame.developedFileName, frame.originalPreviewFileName) {
    viewModel.repository.previewFileFor(frame)?.takeIf { it.exists() }
      ?: viewModel.repository.developedFileFor(frame)?.takeIf { it.exists() }
      ?: viewModel.repository.originalPreviewFileFor(frame)?.takeIf { it.exists() }
  }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBg)
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    // Header
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { viewModel.popBack() }) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = SilverCream)
        }
        Column {
          Text("GRAIN MICROSCOPE", style = MaterialTheme.typography.labelLarge, color = SafelightAmber)
          Text(
            "${frame.settings.stock.displayName} · Drag frame or minimap to explore",
            style = MaterialTheme.typography.labelSmall,
            color = FilmMist,
          )
        }
      }
      Box(
        modifier = Modifier
          .clip(RoundedCornerShape(6.dp))
          .background(DarkroomElevated)
          .border(1.dp, SafelightAmber.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
          .padding(horizontal = 9.dp, vertical = 4.dp),
      ) {
        Text("${magnification.toInt()}×", style = MaterialTheme.typography.labelLarge, color = SafelightAmber)
      }
    }

    // Film Plane Minimap + Live Crystal Telemetry Side-by-Side
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 4.dp)
        .height(116.dp),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Draggable Film Plane Minimap
      Box(
        modifier = Modifier
          .aspectRatio(3f / 4f)
          .clip(RoundedCornerShape(8.dp))
          .background(Color.Black)
          .border(1.dp, DarkroomBorder, RoundedCornerShape(8.dp))
          .onSizeChanged { minimapSize = it }
          .pointerInput(Unit) {
            detectTapGestures { offset ->
              normX = (offset.x / minimapSize.width.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
              normY = (offset.y / minimapSize.height.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
            }
          }
          .pointerInput(Unit) {
            detectDragGestures { change, _ ->
              change.consume()
              normX = (change.position.x / minimapSize.width.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
              normY = (change.position.y / minimapSize.height.coerceAtLeast(1)).coerceIn(0.02f, 0.98f)
            }
          },
      ) {
        DiskImage(
          file = overviewFile,
          versionKey = imageVersion[frame.id] ?: 0L,
          maxDimension = 400,
          contentDescription = "Film plane overview",
          modifier = Modifier.fillMaxSize(),
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
          val cx = normX * size.width
          val cy = normY * size.height
          val boxW = (size.width / (magnification * 0.45f)).coerceIn(14f, size.width * 0.5f)
          val boxH = boxW
          drawRect(
            color = SafelightAmber,
            topLeft = Offset(cx - boxW / 2f, cy - boxH / 2f),
            size = Size(boxW, boxH),
            style = Stroke(width = 2.5f),
          )
          drawCircle(SafelightAmber, radius = 3f, center = Offset(cx, cy))
        }
      }

      // Live Silver Halide Physics Readout Card
      val tel = result?.telemetry
      Column(
        modifier = Modifier
          .weight(1f)
          .fillMaxSize()
          .clip(RoundedCornerShape(10.dp))
          .background(DarkroomSurface)
          .border(1.dp, DarkroomBorder, RoundedCornerShape(10.dp))
          .padding(11.dp),
        verticalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = tel?.zoneLabel ?: "SAMPLING EMULSION…",
          style = MaterialTheme.typography.labelLarge,
          color = CyanShadow,
        )
        tel?.crystalLabel?.let { cLbl ->
          Text(
            text = cLbl,
            style = MaterialTheme.typography.labelSmall,
            color = SafelightAmber,
          )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          TelemetryStat("AgX DENSITY", tel?.let { "${it.developedDensityPercent}%" } ?: "--")
          TelemetryStat("GRAIN SIZE", tel?.let { String.format("%.2f μm", it.meanGrainMicrons) } ?: "--")
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          TelemetryStat("COORDS", String.format("%.0f%%, %.0f%%", normX * 100f, normY * 100f))
          TelemetryStat(
            "HALATION",
            tel?.let { if (it.halationEnergy > 0.05f) String.format("%.2f E", it.halationEnergy) else "LOW" } ?: "--",
            highlight = (tel?.halationEnergy ?: 0f) > 0.08f,
          )
        }
      }
    }

    Spacer(Modifier.height(8.dp))

    // Main Super-Sampled Crystal Loupe Viewport (Pan directly here too!)
    Box(
      modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .padding(horizontal = 14.dp)
        .clip(RoundedCornerShape(14.dp))
        .background(Color.Black)
        .border(1.5.dp, SafelightAmber.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
        .onSizeChanged { viewportSize = it }
        .pointerInput(magnification) {
          detectDragGestures { change, dragAmount ->
            change.consume()
            val sensitivity = 0.35f / magnification.coerceAtLeast(4f)
            normX = (normX - (dragAmount.x / viewportSize.width.coerceAtLeast(1)) * sensitivity).coerceIn(0.02f, 0.98f)
            normY = (normY - (dragAmount.y / viewportSize.height.coerceAtLeast(1)) * sensitivity).coerceIn(0.02f, 0.98f)
          }
        },
      contentAlignment = Alignment.Center,
    ) {
      val bmp = result?.bitmap
      if (bmp != null) {
        Image(
          bitmap = bmp.asImageBitmap(),
          contentDescription = "Simulated silver halide crystals",
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
      }

      // Optical loupe reticle + micron scale bar
      Canvas(modifier = Modifier.fillMaxSize()) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val reticle = Color.White.copy(alpha = 0.25f)
        drawLine(reticle, Offset(cx - 22f, cy), Offset(cx - 6f, cy), strokeWidth = 1.5f)
        drawLine(reticle, Offset(cx + 6f, cy), Offset(cx + 22f, cy), strokeWidth = 1.5f)
        drawLine(reticle, Offset(cx, cy - 22f), Offset(cx, cy - 6f), strokeWidth = 1.5f)
        drawLine(reticle, Offset(cx, cy + 6f), Offset(cx, cy + 22f), strokeWidth = 1.5f)
      }

      // Scale bar readout (bottom-left)
      Box(
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(10.dp)
          .clip(RoundedCornerShape(6.dp))
          .background(ObsidianBg.copy(alpha = 0.78f))
          .padding(horizontal = 8.dp, vertical = 4.dp),
      ) {
        val barMicrons = (120f / magnification).toInt().coerceAtLeast(5)
        Text("├─ ${barMicrons} μm film plane ─┤", style = MaterialTheme.typography.labelSmall, color = SilverCream)
      }

      if (isRendering) {
        Box(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(10.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(ObsidianBg.copy(alpha = 0.78f))
            .padding(6.dp),
        ) {
          CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = SafelightAmber)
        }
      }
    }

    // Magnification Controls
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        listOf(4f, 8f, 12f, 18f, 24f).forEach { zoom ->
          val active = magnification == zoom
          Box(
            modifier = Modifier
              .weight(1f)
              .clip(RoundedCornerShape(8.dp))
              .background(if (active) SafelightAmber else DarkroomSurface)
              .border(1.dp, if (active) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
              .clickable { magnification = zoom }
              .padding(vertical = 8.dp),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              "${zoom.toInt()}×",
              style = MaterialTheme.typography.labelMedium,
              color = if (active) ObsidianBg else SilverCream,
            )
          }
        }
      }

      // Emulsion Dye Layer Channel Inspector
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        MicroscopeChannel.entries.forEach { ch ->
          val active = channel == ch
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(8.dp))
              .background(if (active) CyanShadow.copy(alpha = 0.22f) else DarkroomSurface)
              .border(1.dp, if (active) CyanShadow else DarkroomBorder, RoundedCornerShape(8.dp))
              .clickable { channel = ch }
              .padding(horizontal = 11.dp, vertical = 7.dp),
          ) {
            Text(
              ch.label.uppercase(),
              style = MaterialTheme.typography.labelSmall,
              color = if (active) CyanShadow else FilmMist,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun TelemetryStat(label: String, value: String, highlight: Boolean = false) {
  Column {
    Text(label, style = MaterialTheme.typography.labelSmall, color = DimSlate)
    Text(
      value,
      style = MaterialTheme.typography.labelMedium,
      color = if (highlight) HalationCrimson else SilverCream,
    )
  }
}
