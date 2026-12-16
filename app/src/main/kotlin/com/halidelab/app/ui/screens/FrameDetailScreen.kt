package com.halidelab.app.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.halidelab.app.engine.LinearImage
import com.halidelab.app.engine.SilverHalidePhysicsEngine
import com.halidelab.app.model.CrystalTypeOverride
import com.halidelab.app.model.DevelopSettings
import com.halidelab.app.model.FilmAspectRatio
import com.halidelab.app.model.FilmFormat
import com.halidelab.app.model.FilmStock
import com.halidelab.app.model.FrameStatus
import com.halidelab.app.model.OpticalFilter
import com.halidelab.app.model.StockCategory
import com.halidelab.app.ui.HalideRoute
import com.halidelab.app.ui.HalideViewModel
import com.halidelab.app.ui.components.DiskImage
import com.halidelab.app.ui.components.formatCrystalCount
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FrameDetailScreen(frameId: String, viewModel: HalideViewModel) {
  val context = LocalContext.current
  val frames by viewModel.frames.collectAsState()
  val queuePaused by viewModel.queuePaused.collectAsState()
  val livePreviews by viewModel.livePreviews.collectAsState()
  val imageVersion by viewModel.imageVersion.collectAsState()
  val busyExport by viewModel.busyExport.collectAsState()

  val frame = frames.firstOrNull { it.id == frameId }
  if (frame == null) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(ObsidianBg),
      contentAlignment = Alignment.Center,
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Frame not found", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Button(onClick = { viewModel.popBack() }) { Text("Back") }
      }
    }
    return
  }

  var compareRaw by remember { mutableStateOf(false) }
  var holdingCompare by remember { mutableStateOf(false) }
  var isEditing by remember { mutableStateOf(false) }
  var editTab by remember { mutableIntStateOf(0) } // 0 = STOCK, 1 = CROP & FILTER, 2 = CHEM & SCAN
  var draft by remember(frame.id, frame.settings) { mutableStateOf(frame.settings) }
  var editBaseLinear by remember(frame.id) { mutableStateOf<LinearImage?>(null) }
  var editLiveBitmap by remember(frame.id) { mutableStateOf<Bitmap?>(null) }
  var editRawCompareBitmap by remember(frame.id) { mutableStateOf<Bitmap?>(null) }
  var isRenderingLiveEdit by remember { mutableStateOf(false) }
  var showExportSheet by remember { mutableStateOf(false) }

  // Decode lightweight 640px uncropped linear negative once when entering live Edit mode
  LaunchedEffect(isEditing, frame.id) {
    if (isEditing && editBaseLinear == null) {
      isRenderingLiveEdit = true
      editBaseLinear = runCatching {
        viewModel.repository.loadEditPreviewBaseNegative(frame, maxLongEdge = 640)
      }.getOrNull()
    }
  }

  // Re-render live preview immediately on any stock / crop / filter / slider change (~35ms)
  LaunchedEffect(isEditing, editBaseLinear, draft) {
    val base = editBaseLinear
    if (!isEditing || base == null) return@LaunchedEffect
    isRenderingLiveEdit = true
    delay(45) // silky slider debounce
    val rendered = withContext(Dispatchers.Default) {
      SilverHalidePhysicsEngine.renderLiveEditPreview(base, draft)
    }
    editLiveBitmap = rendered
    isRenderingLiveEdit = false
  }

  // Keep raw comparison bitmap matched to the current draft aspect crop while editing
  LaunchedEffect(isEditing, editBaseLinear, draft.aspectRatio, draft.swapAspectOrientation) {
    val base = editBaseLinear
    if (!isEditing || base == null) return@LaunchedEffect
    editRawCompareBitmap = withContext(Dispatchers.Default) {
      base.centerCropAspectRatio(draft.aspectRatio, draft.swapAspectOrientation).toDisplayBitmap()
    }
  }

  val showingOriginal = compareRaw || holdingCompare
  val liveBitmap = livePreviews[frame.id]
  val versionKey = imageVersion[frame.id] ?: 0L
  val developedFile = viewModel.repository.developedFileFor(frame)
  val origFile = viewModel.repository.originalPreviewFileFor(frame)
  val activeStock = if (isEditing) draft.stock else frame.settings.stock
  val stockColor = Color(activeStock.accentHex)

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(ObsidianBg)
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    // -----------------------------------------------------------------
    // TOP BAR (Adapts cleanly between View Mode and Live Darkroom Edit Mode)
    // -----------------------------------------------------------------
    if (isEditing) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = {
            draft = frame.settings
            isEditing = false
          }) {
            Icon(Icons.Rounded.Close, contentDescription = "Cancel edit", tint = SilverCream)
          }
          Column {
            Text(draft.stock.shortCode.uppercase(), style = MaterialTheme.typography.labelLarge, color = stockColor)
            val tag = buildList {
              if (draft.aspectRatio != FilmAspectRatio.NATIVE) add(draft.aspectRatio.shortLabel)
              add(draft.filmFormat.shortLabel)
              if (draft.opticalFilter != OpticalFilter.NONE) add(draft.opticalFilter.shortLabel)
              if (draft.pushPullStops != 0f) add(String.format("%+.1fP", draft.pushPullStops))
            }.joinToString(" · ")
            Text(tag, style = MaterialTheme.typography.labelSmall, color = FilmMist)
          }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          IconButton(
            onClick = { draft = DevelopSettings(stock = draft.stock) },
            modifier = Modifier.size(34.dp),
          ) {
            Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset sliders", tint = FilmMist, modifier = Modifier.size(20.dp))
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(8.dp))
              .background(DarkroomElevated)
              .border(1.dp, DarkroomBorder, RoundedCornerShape(8.dp))
              .clickable {
                isEditing = false
                viewModel.developNewCopy(frame.id, draft)
              }
              .padding(horizontal = 10.dp, vertical = 7.dp),
          ) {
            Text("COPY", style = MaterialTheme.typography.labelSmall, color = SilverCream)
          }
          Box(
            modifier = Modifier
              .clip(RoundedCornerShape(8.dp))
              .background(SafelightAmber)
              .clickable {
                isEditing = false
                viewModel.redevelopFrame(frame.id, draft)
              }
              .padding(horizontal = 12.dp, vertical = 7.dp),
          ) {
            Text("APPLY", style = MaterialTheme.typography.labelSmall, color = ObsidianBg)
          }
        }
      }
    } else {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
          IconButton(onClick = { viewModel.popBack() }) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = SilverCream)
          }
          Column {
            Text(frame.settings.stock.displayName.uppercase(), style = MaterialTheme.typography.labelLarge, color = stockColor)
            val metaParts = buildList {
              frame.focalLengthEq35Mm?.let { add("${it}mm") }
              if (frame.width > 0) add("${frame.width}×${frame.height}")
              frame.iso?.let { add("ISO $it") }
              frame.shutterNs?.let { add(formatShutterSpeed(it)) }
              if (frame.isRawNegative) add("RAW")
            }
            Text(metaParts.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = FilmMist)
          }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          if (origFile?.exists() == true) {
            Row(
              modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (showingOriginal) CyanShadow.copy(alpha = 0.25f) else DarkroomElevated)
                .border(1.dp, if (showingOriginal) CyanShadow else DarkroomBorder, RoundedCornerShape(8.dp))
                .clickable { compareRaw = !compareRaw }
                .padding(horizontal = 9.dp, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(Icons.Rounded.Compare, contentDescription = null, tint = if (showingOriginal) CyanShadow else SilverCream, modifier = Modifier.size(15.dp))
              Spacer(Modifier.width(5.dp))
              Text(
                if (showingOriginal) "RAW NEG" else "FILM",
                style = MaterialTheme.typography.labelSmall,
                color = if (showingOriginal) CyanShadow else SilverCream,
              )
            }
          }
          IconButton(onClick = { viewModel.deleteFrame(frame.id) }) {
            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = FilmMist)
          }
        }
      }
    }

    // -----------------------------------------------------------------
    // MAIN PHOTO VIEWPORT (Always visible! Top half in Live Edit Mode)
    // -----------------------------------------------------------------
    Box(
      modifier = Modifier
        .weight(if (isEditing) 0.95f else 1f)
        .fillMaxWidth()
        .padding(horizontal = 10.dp)
        .clip(RoundedCornerShape(14.dp))
        .background(Color.Black)
        .border(1.dp, if (isEditing) stockColor.copy(alpha = 0.5f) else DarkroomBorder, RoundedCornerShape(14.dp))
        .pointerInput(origFile, isEditing) {
          detectTapGestures(
            onPress = {
              if (isEditing || origFile?.exists() == true) {
                holdingCompare = true
                tryAwaitRelease()
                holdingCompare = false
              }
            },
          )
        },
      contentAlignment = Alignment.Center,
    ) {
      when {
        isEditing && holdingCompare && editRawCompareBitmap != null -> {
          Image(
            bitmap = editRawCompareBitmap!!.asImageBitmap(),
            contentDescription = "Original linear negative",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
        isEditing && editLiveBitmap != null -> {
          Image(
            bitmap = editLiveBitmap!!.asImageBitmap(),
            contentDescription = "Live darkroom preview",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
        showingOriginal && origFile?.exists() == true -> {
          DiskImage(
            file = origFile,
            versionKey = versionKey,
            maxDimension = 1800,
            contentDescription = "Original linear negative",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
        liveBitmap != null -> {
          Image(
            bitmap = liveBitmap.asImageBitmap(),
            contentDescription = "Developing frame",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
        developedFile?.exists() == true -> {
          DiskImage(
            file = developedFile,
            versionKey = versionKey,
            maxDimension = 2048,
            contentDescription = "Developed film photograph",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
        origFile?.exists() == true -> {
          DiskImage(
            file = origFile,
            versionKey = versionKey,
            maxDimension = 1600,
            contentDescription = "Negative preview",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
          )
        }
        else -> {
          CircularProgressIndicator(color = SafelightAmber)
        }
      }

      // Live Edit status / RAW comparison badge
      if (isEditing && holdingCompare) {
        Box(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(CyanShadow)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
          Text("ORIGINAL LINEAR RAW", style = MaterialTheme.typography.labelSmall, color = ObsidianBg)
        }
      } else if (isEditing) {
        Row(
          modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 8.dp, end = 8.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(ObsidianBg.copy(alpha = 0.76f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          if (isRenderingLiveEdit) {
            CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp, color = SafelightAmber)
          }
          Text(
            text = if (isRenderingLiveEdit) "UPDATING…" else "LIVE · HOLD FOR RAW",
            style = MaterialTheme.typography.labelSmall,
            color = if (isRenderingLiveEdit) SafelightAmber else FilmMist,
          )
        }
      } else if (showingOriginal) {
        Box(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(CyanShadow)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
          Text("ORIGINAL LINEAR NEGATIVE", style = MaterialTheme.typography.labelSmall, color = ObsidianBg)
        }
      } else if (frame.isFinished && frame.simulatedCrystalsMillions > 0) {
        Box(
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(bottom = 10.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(ObsidianBg.copy(alpha = 0.72f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
          Text(
            "${formatCrystalCount(frame.simulatedCrystalsMillions)} · Hold image to compare RAW",
            style = MaterialTheme.typography.labelSmall,
            color = FilmMist,
          )
        }
      }

      // Busy export overlay
      busyExport?.let { label ->
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg.copy(alpha = 0.78f)),
          contentAlignment = Alignment.Center,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = SafelightAmber)
            Spacer(Modifier.height(12.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = SilverCream)
          }
        }
      }
    }

    // -----------------------------------------------------------------
    // BOTTOM HALF: EITHER LIVE SPLIT-SCREEN DARKROOM DECK OR VIEW ACTIONS
    // -----------------------------------------------------------------
    if (isEditing) {
      Column(
        modifier = Modifier
          .weight(1.05f)
          .fillMaxWidth()
          .padding(top = 8.dp)
          .background(DarkroomSurface)
          .border(1.dp, DarkroomBorder),
      ) {
        // 3 Compact Darkroom Tabs: STOCK · CROP & FILTER · CHEM & SCAN
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(ObsidianBg)
            .padding(horizontal = 10.dp, vertical = 7.dp),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          listOf("FILM STOCK", "CROP & FILTER", "CHEM & SCAN").forEachIndexed { idx, label ->
            val sel = editTab == idx
            Box(
              modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(if (sel) SafelightAmber else DarkroomElevated)
                .clickable { editTab = idx }
                .padding(vertical = 7.dp),
              contentAlignment = Alignment.Center,
            ) {
              Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (sel) ObsidianBg else FilmMist,
              )
            }
          }
        }

        // Scrollable Control Body (photo remains 100% visible above!)
        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
          when (editTab) {
            0 -> {
              // All 15 Film Stocks grouped cleanly by Emulsion Family
              StockCategory.entries.forEach { cat ->
                val list = FilmStock.entries.filter { it.category == cat }
                Text(cat.title, style = MaterialTheme.typography.labelSmall, color = CyanShadow)
                Spacer(Modifier.height(5.dp))
                Row(
                  horizontalArrangement = Arrangement.spacedBy(7.dp),
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                ) {
                  list.forEach { st ->
                    val sel = draft.stock == st
                    Row(
                      modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (sel) Color(st.accentHex).copy(alpha = 0.24f) else ObsidianBg)
                        .border(1.2.dp, if (sel) Color(st.accentHex) else DarkroomBorder, RoundedCornerShape(8.dp))
                        .clickable { draft = draft.copy(stock = st) }
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Box(
                        modifier = Modifier
                          .size(7.dp)
                          .clip(CircleShape)
                          .background(Color(st.accentHex)),
                      )
                      Spacer(Modifier.width(6.dp))
                      Text(st.shortCode, style = MaterialTheme.typography.labelSmall, color = if (sel) SilverCream else FilmMist)
                    }
                  }
                }
                Spacer(Modifier.height(10.dp))
              }
              Text(
                text = "${draft.stock.displayName} · ${draft.stock.datasheetRef}",
                style = MaterialTheme.typography.labelSmall,
                color = stockColor,
              )
              Spacer(Modifier.height(2.dp))
              Text(draft.stock.description, style = MaterialTheme.typography.bodySmall, color = FilmMist)
            }

            1 -> {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text("ASPECT RATIO & PANORAMIC CROP", style = MaterialTheme.typography.labelSmall, color = CyanShadow)
                if (draft.aspectRatio != FilmAspectRatio.NATIVE && draft.aspectRatio != FilmAspectRatio.SQUARE_6X6) {
                  Box(
                    modifier = Modifier
                      .clip(RoundedCornerShape(6.dp))
                      .background(if (draft.swapAspectOrientation) SafelightAmber else DarkroomElevated)
                      .border(1.dp, if (draft.swapAspectOrientation) SafelightAmber else DarkroomBorder, RoundedCornerShape(6.dp))
                      .clickable { draft = draft.copy(swapAspectOrientation = !draft.swapAspectOrientation) }
                      .padding(horizontal = 8.dp, vertical = 3.dp),
                  ) {
                    Text(
                      text = if (draft.swapAspectOrientation) "CROSS-CROP ↻" else "MAX SENSOR ↻",
                      style = MaterialTheme.typography.labelSmall,
                      color = if (draft.swapAspectOrientation) ObsidianBg else SilverCream,
                    )
                  }
                }
              }
              Spacer(Modifier.height(6.dp))
              Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                FilmAspectRatio.entries.forEach { ar ->
                  val sel = draft.aspectRatio == ar
                  Box(
                    modifier = Modifier
                      .weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (sel) SafelightAmber else ObsidianBg)
                      .border(1.dp, if (sel) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
                      .clickable {
                        val resetSwap = ar == FilmAspectRatio.NATIVE || ar == FilmAspectRatio.SQUARE_6X6
                        draft = draft.copy(aspectRatio = ar, swapAspectOrientation = if (resetSwap) false else draft.swapAspectOrientation)
                      }
                      .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    Text(ar.shortLabel, style = MaterialTheme.typography.labelSmall, color = if (sel) ObsidianBg else FilmMist)
                  }
                }
              }
              Spacer(Modifier.height(4.dp))
              Text(draft.aspectRatio.label, style = MaterialTheme.typography.bodySmall, color = FilmMist)

              Spacer(Modifier.height(14.dp))
              Text("FILM FORMAT (GRAIN SCALE)", style = MaterialTheme.typography.labelSmall, color = CyanShadow)
              Spacer(Modifier.height(6.dp))
              Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                FilmFormat.entries.forEach { fmt ->
                  val sel = draft.filmFormat == fmt
                  Box(
                    modifier = Modifier
                      .weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (sel) SafelightAmber else ObsidianBg)
                      .border(1.dp, if (sel) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
                      .clickable { draft = draft.copy(filmFormat = fmt) }
                      .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    Text(fmt.shortLabel, style = MaterialTheme.typography.labelSmall, color = if (sel) ObsidianBg else FilmMist)
                  }
                }
              }

              Spacer(Modifier.height(14.dp))
              Text("SILVER HALIDE CRYSTAL MORPHOLOGY", style = MaterialTheme.typography.labelSmall, color = CyanShadow)
              Spacer(Modifier.height(6.dp))
              Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                CrystalTypeOverride.entries.forEach { crys ->
                  val sel = draft.crystalOverride == crys
                  Box(
                    modifier = Modifier
                      .weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (sel) SafelightAmber else ObsidianBg)
                      .border(1.dp, if (sel) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
                      .clickable { draft = draft.copy(crystalOverride = crys) }
                      .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    Text(crys.shortLabel, style = MaterialTheme.typography.labelSmall, color = if (sel) ObsidianBg else FilmMist)
                  }
                }
              }
              Spacer(Modifier.height(4.dp))
              val resolvedCrystal = draft.crystalOverride.resolve(draft.stock)
              Text(
                "${resolvedCrystal.displayLabel} · ${if (draft.stock.bleachedDyeCloud) "Bleached CMY Dye Cloud" else "Opaque Metallic Silver"}",
                style = MaterialTheme.typography.bodySmall,
                color = FilmMist,
              )

              Spacer(Modifier.height(14.dp))
              Text("OPTICAL LENS FILTER", style = MaterialTheme.typography.labelSmall, color = CyanShadow)
              Spacer(Modifier.height(6.dp))
              Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                OpticalFilter.entries.forEach { filt ->
                  val sel = draft.opticalFilter == filt
                  Box(
                    modifier = Modifier
                      .weight(1f)
                      .clip(RoundedCornerShape(8.dp))
                      .background(if (sel) SafelightAmber else ObsidianBg)
                      .border(1.dp, if (sel) SafelightAmber else DarkroomBorder, RoundedCornerShape(8.dp))
                      .clickable { draft = draft.copy(opticalFilter = filt) }
                      .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                  ) {
                    Text(filt.shortLabel, style = MaterialTheme.typography.labelSmall, color = if (sel) ObsidianBg else FilmMist)
                  }
                }
              }
              Spacer(Modifier.height(4.dp))
              Text(draft.opticalFilter.label, style = MaterialTheme.typography.bodySmall, color = FilmMist)
            }

            else -> {
              DarkroomSlider("Exposure EV", formatEv(draft.exposureEv), draft.exposureEv, -3.0f..3.0f) {
                draft = draft.copy(exposureEv = it)
              }
              DarkroomSlider("Push / Pull Chemistry", String.format("%+.1f stops", draft.pushPullStops), draft.pushPullStops, -1.0f..3.0f) {
                draft = draft.copy(pushPullStops = it)
              }
              DarkroomSlider("Scan Density", String.format("%+.2f", draft.scanDensity), draft.scanDensity, -1.0f..1.0f) {
                draft = draft.copy(scanDensity = it)
              }
              DarkroomSlider("Scan Contrast", String.format("%.2fx", draft.scanContrast), draft.scanContrast, 0.65f..1.45f) {
                draft = draft.copy(scanContrast = it)
              }
              DarkroomSlider("Scanner Warmth", String.format("%+.2f", draft.scanWarmth), draft.scanWarmth, -1.0f..1.0f) {
                draft = draft.copy(scanWarmth = it)
              }
              DarkroomSlider("Scanner Tint", String.format("%+.2f", draft.scanTint), draft.scanTint, -1.0f..1.0f) {
                draft = draft.copy(scanTint = it)
              }
              DarkroomSlider("Remjet-Less Halation", "${(draft.halationStrength * 100).roundToInt()}%", draft.halationStrength, 0f..1.8f) {
                draft = draft.copy(halationStrength = it)
              }
              DarkroomSlider("Silver Halide Grain", "${(draft.grainIntensity * 100).roundToInt()}%", draft.grainIntensity, 0f..1.8f) {
                draft = draft.copy(grainIntensity = it)
              }
            }
          }
          Spacer(Modifier.height(10.dp))
        }
      }
    } else {
      // Live Development Progress Panel (Watch the Image Appear + Fast Develop + Pause)
      if (frame.isInQueue) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(DarkroomSurface)
            .border(1.dp, SafelightAmber.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
            .padding(14.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                if (frame.fastDevelop) "FAST DEVELOP MODE" else "DEVELOPING IN DARKROOM",
                style = MaterialTheme.typography.labelMedium,
                color = SafelightAmber,
              )
              Spacer(Modifier.height(2.dp))
              Text(frame.stageLabel, style = MaterialTheme.typography.bodySmall, color = SilverCream)
            }
            Text(
              text = if (frame.status == FrameStatus.PAUSED) "PAUSED" else "${(frame.progress * 100).roundToInt()}% · ~${frame.etaSeconds}s",
              style = MaterialTheme.typography.labelLarge,
              color = SafelightAmber,
            )
          }
          Spacer(Modifier.height(10.dp))
          LinearProgressIndicator(
            progress = { frame.progress.coerceIn(0.03f, 1f) },
            modifier = Modifier
              .fillMaxWidth()
              .height(5.dp)
              .clip(RoundedCornerShape(3.dp)),
            color = SafelightAmber,
            trackColor = DarkroomBorder,
          )
          Spacer(Modifier.height(10.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!frame.fastDevelop) {
              Button(
                onClick = { viewModel.enableFastDevelop(frame.id) },
                colors = ButtonDefaults.buttonColors(containerColor = SafelightAmber, contentColor = ObsidianBg),
                modifier = Modifier.weight(1f),
              ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Fast Develop")
              }
            }
            OutlinedButton(
              onClick = { viewModel.toggleQueuePaused() },
              modifier = Modifier.weight(1f),
            ) {
              Icon(
                if (queuePaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                contentDescription = null,
                tint = SilverCream,
                modifier = Modifier.size(16.dp),
              )
              Spacer(Modifier.width(6.dp))
              Text(if (queuePaused) "Resume Queue" else "Pause Queue", color = SilverCream)
            }
          }
        }
      } else if (frame.status == FrameStatus.FAILED) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(14.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(HalationCrimson.copy(alpha = 0.2f))
            .border(1.dp, HalationCrimson, RoundedCornerShape(12.dp))
            .padding(14.dp),
        ) {
          Text("Development Failed", style = MaterialTheme.typography.titleMedium, color = SilverCream)
          Text(frame.errorMessage ?: "Unable to decode negative", style = MaterialTheme.typography.bodySmall)
          Spacer(Modifier.height(10.dp))
          Button(
            onClick = { viewModel.redevelopFrame(frame.id, frame.settings) },
            colors = ButtonDefaults.buttonColors(containerColor = SafelightAmber, contentColor = ObsidianBg),
          ) {
            Text("Retry Development")
          }
        }
      }

      // Bottom Darkroom Action Bar (Microscope · Live Edit/Scan · Export)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        DarkroomActionTile(
          icon = Icons.Rounded.ZoomIn,
          label = "MICROSCOPE",
          accent = SafelightAmber,
          enabled = true,
          modifier = Modifier.weight(1f),
          onClick = { viewModel.navigateTo(HalideRoute.GrainMicroscope(frame.id)) },
        )
        DarkroomActionTile(
          icon = Icons.Rounded.Tune,
          label = "EDIT / SCAN",
          accent = SilverCream,
          enabled = !frame.isInQueue,
          modifier = Modifier.weight(1f),
          onClick = {
            draft = frame.settings
            isEditing = true
          },
        )
        DarkroomActionTile(
          icon = Icons.Rounded.Download,
          label = "EXPORT",
          accent = SilverCream,
          enabled = frame.isFinished,
          modifier = Modifier.weight(1f),
          onClick = { showExportSheet = true },
        )
      }
    }
  }

  // -----------------------------------------------------------------
  // EXPORT & SHARE SHEET (JPEG · Share · 32-bit Float TIFF · Original RAW)
  // -----------------------------------------------------------------
  if (showExportSheet) {
    ModalBottomSheet(
      onDismissRequest = { showExportSheet = false },
      sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
      containerColor = DarkroomSurface,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp, vertical = 8.dp)
          .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text("EXPORT & SHARE", style = MaterialTheme.typography.labelLarge, color = SafelightAmber)

        ExportOptionRow(
          icon = Icons.Rounded.Download,
          title = "Save Full-Resolution JPEG",
          subtitle = "Saves developed photograph to Pictures/HalideLab",
          onClick = {
            showExportSheet = false
            viewModel.exportJpeg(frame.id)
          },
        )
        ExportOptionRow(
          icon = Icons.Rounded.Share,
          title = "Share Photograph",
          subtitle = "Send developed full-res JPEG via Android Share Sheet",
          onClick = {
            showExportSheet = false
            val uri = viewModel.getShareUri(frame.id)
            if (uri != null) {
              val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
              }
              context.startActivity(Intent.createChooser(intent, "Share Developed Film"))
            }
          },
        )
        ExportOptionRow(
          icon = Icons.Rounded.FileCopy,
          title = "Export 32-bit Float TIFF",
          subtitle = "Uncompressed IEEE 754 32-bit RGB linear scan to Downloads/HalideLab",
          onClick = {
            showExportSheet = false
            viewModel.exportTiff32(frame.id)
          },
        )
        ExportOptionRow(
          icon = Icons.Rounded.Compare,
          title = "Export Original RAW Negative",
          subtitle = "Saves untouched ${if (frame.isRawNegative) "RAW DNG" else "source"} negative to Downloads/HalideLab",
          onClick = {
            showExportSheet = false
            viewModel.exportOriginalRaw(frame.id)
          },
        )
        Spacer(Modifier.height(12.dp))
      }
    }
  }
}

@Composable
private fun DarkroomActionTile(
  icon: ImageVector,
  label: String,
  accent: Color,
  enabled: Boolean,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(10.dp))
      .background(if (enabled) DarkroomElevated else DarkroomSurface.copy(alpha = 0.5f))
      .border(1.dp, if (enabled) DarkroomBorder else DarkroomBorder.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
      .clickable(enabled = enabled, onClick = onClick)
      .padding(vertical = 10.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(icon, contentDescription = label, tint = if (enabled) accent else DimSlate, modifier = Modifier.size(20.dp))
    Spacer(Modifier.height(4.dp))
    Text(label, style = MaterialTheme.typography.labelSmall, color = if (enabled) accent else DimSlate)
  }
}

@Composable
private fun DarkroomSlider(
  label: String,
  valueLabel: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onChange: (Float) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text(label, style = MaterialTheme.typography.bodySmall, color = SilverCream)
      Text(valueLabel, style = MaterialTheme.typography.labelSmall, color = SafelightAmber)
    }
    Slider(
      value = value,
      onValueChange = onChange,
      valueRange = range,
      colors = SliderDefaults.colors(
        thumbColor = SafelightAmber,
        activeTrackColor = SafelightAmber,
        inactiveTrackColor = DarkroomBorder,
      ),
    )
  }
}

@Composable
private fun ExportOptionRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  onClick: () -> Unit,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(10.dp))
      .background(ObsidianBg)
      .border(1.dp, DarkroomBorder, RoundedCornerShape(10.dp))
      .clickable(onClick = onClick)
      .padding(14.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(
      modifier = Modifier
        .size(38.dp)
        .clip(CircleShape)
        .background(DarkroomElevated),
      contentAlignment = Alignment.Center,
    ) {
      Icon(icon, contentDescription = null, tint = SafelightAmber, modifier = Modifier.size(20.dp))
    }
    Spacer(Modifier.width(12.dp))
    Column {
      Text(title, style = MaterialTheme.typography.titleMedium)
      Text(subtitle, style = MaterialTheme.typography.bodySmall)
    }
  }
}
