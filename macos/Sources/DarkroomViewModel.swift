import Foundation
import AppKit
import SwiftUI
import UniformTypeIdentifiers

enum ViewMode: String, CaseIterable, Identifiable {
  case film = "Film"
  case split = "Split Wipe"
  case raw = "Linear RAW"
  case microscope = "Microscope"
  var id: String { rawValue }
}

enum ExportFormat: String, CaseIterable, Identifiable {
  case jpeg = "JPEG"
  case tiff16 = "16-bit TIFF"
  case tiff32 = "32-bit Float TIFF"
  var id: String { rawValue }

  var fileExtension: String {
    switch self {
    case .jpeg: return "jpg"
    case .tiff16, .tiff32: return "tiff"
    }
  }

  var contentType: UTType {
    switch self {
    case .jpeg: return .jpeg
    case .tiff16, .tiff32: return .tiff
    }
  }
}

enum CanvasZoom: String, CaseIterable, Identifiable {
  case fit = "Fit"
  case x100 = "100%"
  case x200 = "200%"
  var id: String { rawValue }

  var scale: CGFloat {
    switch self {
    case .fit: return 1.0
    case .x100: return 1.85
    case .x200: return 3.20
    }
  }
}

@MainActor
final class DarkroomViewModel: ObservableObject {
  @Published var negatives: [LoadedNegative] = []
  @Published var selectedNegativeId: UUID? = nil
  @Published var recipe: DevelopRecipe = DevelopRecipe()
  @Published var viewMode: ViewMode = .film
  @Published var splitRatio: CGFloat = 0.50

  // Pro Canvas & RAW Controls
  @Published var canvasZoom: CanvasZoom = .fit
  @Published var showClippingOverlay: Bool = false
  @Published var autoExposeRaw: Bool = false
  @Published var preserveSafeExif: Bool = true
  @Published var useMetalGpu: Bool = MetalHalideEngine.shared.isAvailable

  @Published var previewImage: NSImage? = nil
  @Published var rawPreviewImage: NSImage? = nil
  @Published var histogram: RgbHistogram? = nil
  @Published var isDecoding: Bool = false
  @Published var isDeveloping: Bool = false
  @Published var statusText: String = "Drop Fujifilm .RAF or DNG files to begin"
  @Published var lastElapsedMs: Int = 0
  @Published var lastUsedMetal: Bool = false

  // Grain Microscope State
  @Published var microNormX: Float = 0.50
  @Published var microNormY: Float = 0.45
  @Published var microZoom: Float = 12.0
  @Published var microChannel: MicroscopeChannel = .composite
  @Published var microImage: NSImage? = nil
  @Published var microTelemetry: MicroscopeTelemetry? = nil

  // Export State
  @Published var exportFullRes: Bool = true
  @Published var isExporting: Bool = false
  @Published var exportProgress: Double = 0
  @Published var exportStatus: String? = nil

  private var previewBuffers: [UUID: LinearBuffer] = [:]
  private var recipesById: [UUID: DevelopRecipe] = [:]
  private var developTask: Task<Void, Never>? = nil
  private var microTask: Task<Void, Never>? = nil

  var selectedNegative: LoadedNegative? {
    negatives.first(where: { $0.id == selectedNegativeId })
  }

  func openFilesPanel() {
    let panel = NSOpenPanel()
    panel.title = "Open Fujifilm RAF / RAW Negatives"
    panel.allowsMultipleSelection = true
    panel.canChooseDirectories = true
    panel.canChooseFiles = true
    if panel.runModal() == .OK {
      loadURLs(panel.urls)
    }
  }

  func loadURLs(_ urls: [URL]) {
    var collected: [URL] = []
    let fm = FileManager.default
    for url in urls {
      var isDir: ObjCBool = false
      if fm.fileExists(atPath: url.path, isDirectory: &isDir), isDir.boolValue {
        if let children = try? fm.contentsOfDirectory(at: url, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]) {
          for child in children.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) {
            if RawDecoder.supportedExtensions.contains(child.pathExtension.lowercased()) {
              collected.append(child)
            }
          }
        }
      } else if RawDecoder.supportedExtensions.contains(url.pathExtension.lowercased()) {
        collected.append(url)
      }
    }

    guard !collected.isEmpty else {
      statusText = "No supported RAW / image files found (.RAF, .DNG, .ARW, .CR3, .NEF, .JPG)"
      return
    }

    var firstNewId: UUID? = nil
    var addedForThumbs: [(UUID, URL)] = []
    for url in collected {
      if let existing = negatives.first(where: { $0.url == url }) {
        if firstNewId == nil { firstNewId = existing.id }
        continue
      }
      let newId = UUID()
      let item = LoadedNegative(
        id: newId,
        url: url,
        fileName: url.lastPathComponent,
        fileExtension: url.pathExtension.uppercased(),
        thumbnail: nil,
        fullWidth: 0,
        fullHeight: 0,
        cameraModel: nil
      )
      negatives.append(item)
      addedForThumbs.append((newId, url))
      // Load sidecar .halide.json if present next to the RAW negative
      if let sidecar = loadSidecarRecipe(for: url) {
        recipesById[newId] = sidecar
      } else {
        recipesById[newId] = recipe
      }
      if firstNewId == nil { firstNewId = newId }
    }

    if !addedForThumbs.isEmpty {
      loadThumbnailsInBackground(addedForThumbs)
    }

    if let targetId = firstNewId {
      selectNegative(targetId)
    }
  }

  private func loadThumbnailsInBackground(_ items: [(UUID, URL)]) {
    Task.detached(priority: .utility) {
      for (id, url) in items {
        guard let quick = RawDecoder.extractQuickThumbnail(url: url, maxPixelSize: 220) else { continue }
        await MainActor.run {
          if let idx = self.negatives.firstIndex(where: { $0.id == id }) {
            if self.negatives[idx].thumbnail == nil {
              self.negatives[idx].thumbnail = quick.image
            }
            if self.negatives[idx].fullWidth == 0 && quick.fullW > 0 {
              self.negatives[idx].fullWidth = quick.fullW
              self.negatives[idx].fullHeight = quick.fullH
            }
          }
        }
      }
    }
  }

  func selectNegative(_ id: UUID) {
    // Save current photo's recipe before switching
    if let prevId = selectedNegativeId {
      recipesById[prevId] = recipe
    }
    selectedNegativeId = id
    guard let neg = negatives.first(where: { $0.id == id }) else { return }

    // Restore this photo's individual recipe
    if let saved = recipesById[id] {
      recipe = saved
    } else {
      recipesById[id] = recipe
    }

    if let cached = previewBuffers[id] {
      rawPreviewImage = NSImage(cgImage: RawDecoder.makeDisplayCGImage(from: cached), size: NSSize(width: cached.width, height: cached.height))
      scheduleDevelop(immediate: true)
      return
    }

    decodeNegative(neg)
  }

  private func decodeNegative(_ neg: LoadedNegative) {
    let id = neg.id
    let doAutoExpose = autoExposeRaw
    isDecoding = true
    previewImage = nil
    rawPreviewImage = nil
    statusText = "Decoding \(neg.fileName) into 32-bit linear light…"

    Task.detached(priority: .userInitiated) {
      do {
        let buf = try RawDecoder.decode(url: neg.url, targetLongEdge: 1560, autoExpose: doAutoExpose)
        let rawCG = RawDecoder.makeDisplayCGImage(from: buf)
        await MainActor.run {
          let rawNS = NSImage(cgImage: rawCG, size: NSSize(width: buf.width, height: buf.height))
          self.previewBuffers[id] = buf
          if let idx = self.negatives.firstIndex(where: { $0.id == id }) {
            self.negatives[idx].thumbnail = rawNS
            self.negatives[idx].fullWidth = buf.fullWidth
            self.negatives[idx].fullHeight = buf.fullHeight
            self.negatives[idx].cameraModel = buf.cameraModel
          }
          if self.selectedNegativeId == id {
            self.rawPreviewImage = rawNS
            self.isDecoding = false
            self.scheduleDevelop(immediate: true)
          }
        }
      } catch {
        await MainActor.run {
          self.isDecoding = false
          self.statusText = "Decode failed: \(error.localizedDescription)"
        }
      }
    }
  }

  func toggleAutoExposeRaw() {
    // Clear decoded preview cache so the selected RAW re-decodes with authentic/auto baseline
    previewBuffers.removeAll()
    if let neg = selectedNegative {
      decodeNegative(neg)
    }
  }

  func removeNegative(_ id: UUID) {
    negatives.removeAll(where: { $0.id == id })
    previewBuffers.removeValue(forKey: id)
    recipesById.removeValue(forKey: id)
    if selectedNegativeId == id {
      if let next = negatives.first {
        selectNegative(next.id)
      } else {
        selectedNegativeId = nil
        previewImage = nil
        rawPreviewImage = nil
        histogram = nil
        microImage = nil
        statusText = "Drop Fujifilm .RAF or DNG files to begin"
      }
    }
  }

  func resetSliders() {
    let keepStock = recipe.stock
    recipe = DevelopRecipe(stock: keepStock)
    persistCurrentRecipe()
    scheduleDevelop(immediate: true)
  }

  func applyCurrentRecipeToAll() {
    for neg in negatives {
      recipesById[neg.id] = recipe
      saveSidecarRecipe(recipe, for: neg.url)
    }
    exportStatus = "Applied \(recipe.stock.shortCode) recipe to all \(negatives.count) frames"
  }

  func selectStockByIndex(_ zeroBasedIndex: Int) {
    let all = FilmStock.all
    guard zeroBasedIndex >= 0 && zeroBasedIndex < all.count else { return }
    recipe.stock = all[zeroBasedIndex]
    scheduleDevelop(immediate: true)
  }

  func toggleRawComparison() {
    viewMode = (viewMode == .raw) ? .film : .raw
  }

  func recipeSummary(for id: UUID) -> String? {
    guard let r = recipesById[id] else { return nil }
    return r.stock.shortCode
  }

  private func persistCurrentRecipe() {
    if let id = selectedNegativeId {
      recipesById[id] = recipe
      if let neg = selectedNegative {
        saveSidecarRecipe(recipe, for: neg.url)
      }
    }
  }

  private func sidecarURL(for rawURL: URL) -> URL {
    rawURL.deletingPathExtension().appendingPathExtension("halide.json")
  }

  private func loadSidecarRecipe(for rawURL: URL) -> DevelopRecipe? {
    let url = sidecarURL(for: rawURL)
    guard let data = try? Data(contentsOf: url),
          let decoded = try? JSONDecoder().decode(SidecarRecipeJSON.self, from: data) else {
      return nil
    }
    return decoded.toRecipe()
  }

  private func saveSidecarRecipe(_ rec: DevelopRecipe, for rawURL: URL) {
    let url = sidecarURL(for: rawURL)
    let payload = SidecarRecipeJSON(from: rec)
    let enc = JSONEncoder()
    enc.outputFormatting = [.prettyPrinted, .sortedKeys]
    if let data = try? enc.encode(payload) {
      try? data.write(to: url)
    }
  }

  func scheduleDevelop(immediate: Bool = false) {
    persistCurrentRecipe()
    developTask?.cancel()
    guard let id = selectedNegativeId, let buf = previewBuffers[id] else { return }
    let currentRecipe = recipe
    let overlay = showClippingOverlay
    let preferMetal = useMetalGpu
    let negName = selectedNegative?.fileName ?? ""

    developTask = Task {
      if !immediate {
        // Metal GPU is fast enough for near-instant 16ms debounce
        let delayNs: UInt64 = preferMetal ? 16_000_000 : 50_000_000
        try? await Task.sleep(nanoseconds: delayNs)
      }
      if Task.isCancelled { return }
      isDeveloping = true
      let result = await Task.detached(priority: .userInitiated) {
        if preferMetal && MetalHalideEngine.shared.isAvailable {
          return MetalHalideEngine.shared.develop(buffer: buf, recipe: currentRecipe, showClippingOverlay: overlay)
        } else {
          return SilverHalideEngine.develop(buffer: buf, recipe: currentRecipe, showClippingOverlay: overlay)
        }
      }.value
      if Task.isCancelled { return }
      previewImage = NSImage(cgImage: result.cgImage, size: NSSize(width: buf.width, height: buf.height))
      histogram = result.histogram
      lastElapsedMs = result.elapsedMs
      lastUsedMetal = result.usedMetalGpu
      isDeveloping = false
      let accel = result.usedMetalGpu ? "METAL GPU" : "CPU"
      statusText = "\(negName) · \(buf.fullWidth)×\(buf.fullHeight) RAW · \(currentRecipe.stock.name) · \(accel) \(result.elapsedMs)ms"

      if viewMode == .microscope {
        scheduleMicroscope(immediate: true)
      }
    }
  }

  func scheduleMicroscope(immediate: Bool = false) {
    microTask?.cancel()
    guard let id = selectedNegativeId, let buf = previewBuffers[id] else { return }
    let currentRecipe = recipe
    let nx = microNormX, ny = microNormY, zoom = microZoom, ch = microChannel

    microTask = Task {
      if !immediate {
        try? await Task.sleep(nanoseconds: 25_000_000)
      }
      if Task.isCancelled { return }
      let patch = await Task.detached(priority: .userInitiated) {
        SilverHalideEngine.renderMicroscope(buffer: buf, recipe: currentRecipe, normX: nx, normY: ny, magnification: zoom, channel: ch)
      }.value
      if Task.isCancelled { return }
      microImage = NSImage(cgImage: patch.cgImage, size: NSSize(width: 360, height: 360))
      microTelemetry = patch.telemetry
    }
  }

  // MARK: - Single & Batch Pro Exports (JPEG / 16-bit TIFF / 32-bit Float TIFF)

  func exportCurrent(format: ExportFormat) {
    guard let neg = selectedNegative else { return }
    let savePanel = NSSavePanel()
    let baseName = neg.url.deletingPathExtension().lastPathComponent
    let stockTag = recipe.stock.shortCode.replacingOccurrences(of: " ", with: "")
    let suffix = format == .tiff16 ? "_16bit" : (format == .tiff32 ? "_32f" : "")
    savePanel.nameFieldStringValue = "\(baseName)_\(stockTag)\(suffix).\(format.fileExtension)"
    savePanel.allowedContentTypes = [format.contentType]
    guard savePanel.runModal() == .OK, let outUrl = savePanel.url else { return }

    let currentRecipe = recipe
    let fullRes = exportFullRes
    let doAutoExpose = autoExposeRaw
    let keepExif = preserveSafeExif
    let preferMetal = useMetalGpu
    isExporting = true
    exportProgress = 0.2
    exportStatus = "Developing \(fullRes ? "full-resolution" : "half-res") \(neg.fileName)…"

    Task.detached(priority: .userInitiated) {
      do {
        let targetEdge = fullRes ? 0 : 2800
        let linear = try RawDecoder.decode(url: neg.url, targetLongEdge: targetEdge, autoExpose: doAutoExpose)
        await MainActor.run { self.exportProgress = 0.55 }
        let developed: DevelopedOutput
        if preferMetal && MetalHalideEngine.shared.isAvailable {
          developed = MetalHalideEngine.shared.develop(buffer: linear, recipe: currentRecipe, showClippingOverlay: false)
        } else {
          developed = SilverHalideEngine.develop(buffer: linear, recipe: currentRecipe, showClippingOverlay: false)
        }
        await MainActor.run { self.exportProgress = 0.85 }
        switch format {
        case .jpeg:
          try SilverHalideEngine.writeJpeg(cgImage: developed.cgImage, to: outUrl, quality: 0.96, metadata: keepExif ? linear.safeExifMetadata : nil)
        case .tiff16:
          try SilverHalideEngine.writeTiff16(buffer: developed.linearScanned, to: outUrl, includeMetadata: keepExif)
        case .tiff32:
          try SilverHalideEngine.writeFloat32Tiff(buffer: developed.linearScanned, to: outUrl)
        }
        await MainActor.run {
          self.isExporting = false
          self.exportProgress = 1.0
          let accel = developed.usedMetalGpu ? "Metal" : "CPU"
          self.exportStatus = "Saved \(outUrl.lastPathComponent) (\(linear.width)×\(linear.height), \(accel) \(developed.elapsedMs)ms)"
        }
      } catch {
        await MainActor.run {
          self.isExporting = false
          self.exportStatus = "Export failed: \(error.localizedDescription)"
        }
      }
    }
  }

  func batchExportAll(format: ExportFormat) {
    guard !negatives.isEmpty else { return }
    persistCurrentRecipe()
    let panel = NSOpenPanel()
    panel.title = "Choose Output Folder for Batch Export (\(format.rawValue))"
    panel.canChooseFiles = false
    panel.canChooseDirectories = true
    panel.canCreateDirectories = true
    guard panel.runModal() == .OK, let folderUrl = panel.url else { return }

    let items = negatives
    let recipeSnapshot = recipesById
    let fallbackRecipe = recipe
    let fullRes = exportFullRes
    let doAutoExpose = autoExposeRaw
    let keepExif = preserveSafeExif
    let preferMetal = useMetalGpu

    isExporting = true
    exportProgress = 0
    exportStatus = "Batch developing 0 / \(items.count)…"

    Task.detached(priority: .userInitiated) {
      var done = 0
      for neg in items {
        let itemRecipe = recipeSnapshot[neg.id] ?? fallbackRecipe
        let stockTag = itemRecipe.stock.shortCode.replacingOccurrences(of: " ", with: "")
        let suffix = format == .tiff16 ? "_16bit" : (format == .tiff32 ? "_32f" : "")
        do {
          let linear = try RawDecoder.decode(url: neg.url, targetLongEdge: fullRes ? 0 : 2800, autoExpose: doAutoExpose)
          let dev: DevelopedOutput
          if preferMetal && MetalHalideEngine.shared.isAvailable {
            dev = MetalHalideEngine.shared.develop(buffer: linear, recipe: itemRecipe, showClippingOverlay: false)
          } else {
            dev = SilverHalideEngine.develop(buffer: linear, recipe: itemRecipe, showClippingOverlay: false)
          }
          let base = neg.url.deletingPathExtension().lastPathComponent
          let outUrl = folderUrl.appendingPathComponent("\(base)_\(stockTag)\(suffix).\(format.fileExtension)")
          switch format {
          case .jpeg:
            try SilverHalideEngine.writeJpeg(cgImage: dev.cgImage, to: outUrl, quality: 0.96, metadata: keepExif ? linear.safeExifMetadata : nil)
          case .tiff16:
            try SilverHalideEngine.writeTiff16(buffer: dev.linearScanned, to: outUrl, includeMetadata: keepExif)
          case .tiff32:
            try SilverHalideEngine.writeFloat32Tiff(buffer: dev.linearScanned, to: outUrl)
          }
        } catch {
          // Continue batch even if one file fails
        }
        done += 1
        let snapDone = done
        await MainActor.run {
          self.exportProgress = Double(snapDone) / Double(items.count)
          self.exportStatus = "Batch developed \(snapDone) / \(items.count)…"
        }
      }
      await MainActor.run {
        self.isExporting = false
        self.exportStatus = "Batch exported \(items.count) \(format.rawValue) files to \(folderUrl.lastPathComponent)/"
      }
    }
  }
}
