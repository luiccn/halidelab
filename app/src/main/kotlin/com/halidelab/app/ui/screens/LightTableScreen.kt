package com.halidelab.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.halidelab.app.model.FilmFrame
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.FrameStatus
import com.halidelab.app.model.StockCategory
import com.halidelab.app.ui.HalideViewModel
import com.halidelab.app.ui.components.DiskImage
import com.halidelab.app.ui.theme.CyanShadow
import com.halidelab.app.ui.theme.DarkroomBorder
import com.halidelab.app.ui.theme.DarkroomElevated
import com.halidelab.app.ui.theme.DarkroomSurface
import com.halidelab.app.ui.theme.DevelopGreen
import com.halidelab.app.ui.theme.DimSlate
import com.halidelab.app.ui.theme.FilmMist
import com.halidelab.app.ui.theme.HalationCrimson
import com.halidelab.app.ui.theme.ObsidianBg
import com.halidelab.app.ui.theme.SafelightAmber
import com.halidelab.app.ui.theme.SilverCream
import kotlin.math.roundToInt

private enum class LightTableFilter(val label: String) {
  ALL("All"),
  DEVELOPING("Developing"),
  CINEMA("Cinema"),
  COLOR_NEG("Color Neg"),
  SLIDE_E6("Slide E-6"),
  BLACK_WHITE("B&W"),
}

@Composable
fun LightTableScreen(viewModel: HalideViewModel) {
  val frames by viewModel.frames.collectAsState()
  val queuePaused by viewModel.queuePaused.collectAsState()
  val livePreviews by viewModel.livePreviews.collectAsState()
  val imageVersion by viewModel.imageVersion.collectAsState()
  var filter by remember { mutableStateOf(LightTableFilter.ALL) }

  val importLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) viewModel.importNegative(uri)
  }

  val filteredFrames = remember(frames, filter) {
    when (filter) {
      LightTableFilter.ALL -> frames
      LightTableFilter.DEVELOPING -> frames.filter { it.isInQueue }
      LightTableFilter.CINEMA -> frames.filter { it.settings.stock.category == StockCategory.CINEMA }
      LightTableFilter.COLOR_NEG -> frames.filter { it.settings.stock.category == StockCategory.COLOR_NEGATIVE }
      LightTableFilter.SLIDE_E6 -> frames.filter { it.settings.stock.category == StockCategory.SLIDE_E6 }
      LightTableFilter.BLACK_WHITE -> frames.filter { it.settings.stock.category == StockCategory.BLACK_WHITE }
    }
  }

  val queueFrames = frames.filter { it.isInQueue }
  val activeFrame = frames.firstOrNull { it.status == FrameStatus.DEVELOPING || it.status == FrameStatus.PAUSED }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBg)
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    // Top Bar
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { viewModel.popBack() }) {
          Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to camera", tint = SilverCream)
        }
        Column {
          Text("LIGHT TABLE", style = MaterialTheme.typography.labelLarge, color = SilverCream)
          Text(
            "${frames.size} frame${if (frames.size == 1) "" else "s"} · Negatives preserved",
            style = MaterialTheme.typography.labelSmall,
            color = DimSlate,
          )
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        // Synthetic HDR Neon Test Negative
        Row(
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(DarkroomElevated)
            .border(1.dp, DarkroomBorder, RoundedCornerShape(8.dp))
            .clickable { viewModel.generateSyntheticSample() }
            .padding(horizontal = 9.dp, vertical = 7.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = CyanShadow, modifier = Modifier.size(15.dp))
          Spacer(Modifier.width(5.dp))
          Text("TEST RAW", style = MaterialTheme.typography.labelSmall, color = SilverCream)
        }

        // Import RAW / DNG / Photo
        Row(
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(SafelightAmber)
            .clickable {
              importLauncher.launch(arrayOf("image/*", "image/x-adobe-dng", "application/octet-stream"))
            }
            .padding(horizontal = 10.dp, vertical = 7.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, tint = ObsidianBg, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(5.dp))
          Text("IMPORT", style = MaterialTheme.typography.labelSmall, color = ObsidianBg)
        }
      }
    }

    // Active Darkroom Development Queue Banner
    if (queueFrames.isNotEmpty()) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 4.dp)
          .clip(RoundedCornerShape(12.dp))
          .background(DarkroomSurface)
          .border(1.dp, SafelightAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
          .padding(12.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = if (queuePaused) {
                "DARKROOM PAUSED · ${queueFrames.size} IN QUEUE"
              } else {
                "DEVELOPING ${queueFrames.size} FRAME${if (queueFrames.size == 1) "" else "S"}"
              },
              style = MaterialTheme.typography.labelMedium,
              color = SafelightAmber,
            )
            Spacer(Modifier.height(2.dp))
            Text(
              text = activeFrame?.let { "${it.stageLabel} · ~${it.etaSeconds}s left" }
                ?: "Waiting in darkroom tray…",
              style = MaterialTheme.typography.bodySmall,
              color = FilmMist,
            )
          }

          Row(
            modifier = Modifier
              .clip(RoundedCornerShape(8.dp))
              .background(DarkroomElevated)
              .border(1.dp, DarkroomBorder, RoundedCornerShape(8.dp))
              .clickable { viewModel.toggleQueuePaused() }
              .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = if (queuePaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
              contentDescription = null,
              tint = SilverCream,
              modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
              text = if (queuePaused) "RESUME" else "PAUSE",
              style = MaterialTheme.typography.labelSmall,
              color = SilverCream,
            )
          }
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
          progress = { activeFrame?.progress ?: 0.05f },
          modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp)),
          color = SafelightAmber,
          trackColor = DarkroomBorder,
        )
        Spacer(Modifier.height(5.dp))
        Text(
          "Tap a developing frame to open Fast Develop mode. Development resumes automatically if you leave the app.",
          style = MaterialTheme.typography.labelSmall,
          color = DimSlate,
        )
      }
    }

    // Filter Chips
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      LightTableFilter.entries.forEach { item ->
        val selected = filter == item
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) SafelightAmber.copy(alpha = 0.2f) else DarkroomSurface)
            .border(1.dp, if (selected) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
            .clickable { filter = item }
            .padding(horizontal = 11.dp, vertical = 6.dp),
        ) {
          Text(
            text = item.label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) SafelightAmber else FilmMist,
          )
        }
      }
    }

    // Contact Sheet Grid or Empty State
    if (filteredFrames.isEmpty()) {
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(28.dp),
        contentAlignment = Alignment.Center,
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          Text("Your Light Table is Empty", style = MaterialTheme.typography.titleLarge)
          Spacer(Modifier.height(8.dp))
          Text(
            "Shoot a RAW negative with the rear camera, import a DNG or photo from Files, or generate a 14-bit HDR neon street negative to inspect silver-halide grain and halation.",
            style = MaterialTheme.typography.bodyMedium,
          )
          Spacer(Modifier.height(20.dp))
          Button(
            onClick = { viewModel.generateSyntheticSample() },
            colors = ButtonDefaults.buttonColors(containerColor = SafelightAmber, contentColor = ObsidianBg),
          ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Generate Neon Street Test RAW")
          }
          Spacer(Modifier.height(10.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { viewModel.popBack() }) {
              Icon(Icons.Rounded.CameraAlt, contentDescription = null, tint = SilverCream, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Camera", color = SilverCream)
            }
            OutlinedButton(
              onClick = {
                importLauncher.launch(arrayOf("image/*", "image/x-adobe-dng", "application/octet-stream"))
              },
            ) {
              Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, tint = SilverCream, modifier = Modifier.size(16.dp))
              Spacer(Modifier.width(6.dp))
              Text("Import RAW", color = SilverCream)
            }
          }
        }
      }
    } else {
      LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.weight(1f),
      ) {
        items(filteredFrames, key = { it.id }) { frame ->
          LightTableFrameCard(
            frame = frame,
            viewModel = viewModel,
            livePreview = livePreviews[frame.id],
            versionKey = imageVersion[frame.id] ?: 0L,
            onClick = {
              // Tapping a developing/queued frame enters Fast Develop mode!
              viewModel.openFrameDetail(frame.id, autoFastDevelop = frame.isInQueue)
            },
          )
        }
      }
    }
  }
}

@Composable
private fun LightTableFrameCard(
  frame: FilmFrame,
  viewModel: HalideViewModel,
  livePreview: android.graphics.Bitmap?,
  versionKey: Long,
  onClick: () -> Unit,
) {
  val stockColor = Color(frame.settings.stock.accentHex)
  val thumbFile = remember(frame.previewFileName, frame.developedFileName, frame.originalPreviewFileName, versionKey) {
    viewModel.repository.previewFileFor(frame)?.takeIf { it.exists() }
      ?: viewModel.repository.developedFileFor(frame)?.takeIf { it.exists() }
      ?: viewModel.repository.originalPreviewFileFor(frame)?.takeIf { it.exists() }
  }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(12.dp))
      .background(DarkroomSurface)
      .border(
        1.dp,
        if (frame.isInQueue) SafelightAmber.copy(alpha = 0.65f) else DarkroomBorder,
        RoundedCornerShape(12.dp),
      )
      .clickable(onClick = onClick),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .aspectRatio(3f / 4f)
        .background(Color.Black),
    ) {
      when {
        livePreview != null -> Image(
          bitmap = livePreview.asImageBitmap(),
          contentDescription = frame.title,
          contentScale = ContentScale.Crop,
          modifier = Modifier.fillMaxSize(),
        )
        thumbFile != null -> DiskImage(
          file = thumbFile,
          versionKey = versionKey,
          maxDimension = 640,
          contentDescription = frame.title,
          modifier = Modifier.fillMaxSize(),
        )
        else -> Box(Modifier.fillMaxSize().background(Color(0xFF151210)))
      }

      // Top Badges: Stock & RAW indicator
      Row(
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        Box(
          modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(ObsidianBg.copy(alpha = 0.78f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        ) {
          Text(frame.settings.stock.shortCode, style = MaterialTheme.typography.labelSmall, color = stockColor)
        }
        if (frame.isRawNegative) {
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(5.dp))
              .background(ObsidianBg.copy(alpha = 0.78f))
              .padding(horizontal = 5.dp, vertical = 3.dp),
          ) {
            Text("RAW", style = MaterialTheme.typography.labelSmall, color = SilverCream)
          }
        }
      }

      // Developing / Failed overlay
      if (frame.isInQueue) {
        Box(
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(
              Brush.verticalGradient(listOf(Color.Transparent, ObsidianBg.copy(alpha = 0.92f))),
            )
            .padding(8.dp),
        ) {
          Column {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                if (frame.fastDevelop) {
                  Icon(Icons.Rounded.Bolt, contentDescription = null, tint = SafelightAmber, modifier = Modifier.size(13.dp))
                }
                Text(
                  text = if (frame.status == FrameStatus.PAUSED) "PAUSED" else "${(frame.progress * 100).roundToInt()}%",
                  style = MaterialTheme.typography.labelSmall,
                  color = SafelightAmber,
                )
              }
              if (frame.etaSeconds > 0 && frame.status != FrameStatus.PAUSED) {
                Text("~${frame.etaSeconds}s", style = MaterialTheme.typography.labelSmall, color = FilmMist)
              }
            }
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
              progress = { frame.progress.coerceIn(0.03f, 1f) },
              modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp)),
              color = SafelightAmber,
              trackColor = DarkroomBorder,
            )
          }
        }
      } else if (frame.status == FrameStatus.FAILED) {
        Box(
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(HalationCrimson.copy(alpha = 0.85f))
            .padding(6.dp),
        ) {
          Text("FAILED · TAP TO RETRY", style = MaterialTheme.typography.labelSmall, color = SilverCream)
        }
      }
    }

    // Contact Sheet Film Edge Footer
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 9.dp, vertical = 7.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = frame.title,
        style = MaterialTheme.typography.labelSmall,
        color = SilverCream,
        maxLines = 1,
        modifier = Modifier.weight(1f),
      )
      Box(
        modifier = Modifier
          .size(6.dp)
          .clip(CircleShape)
          .background(if (frame.isFinished) DevelopGreen else SafelightAmber),
      )
    }
  }
}
