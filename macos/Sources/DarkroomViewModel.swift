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

@MainActor
final class DarkroomViewModel: ObservableObject {
  @Published var negatives: [LoadedNegative] = []
  @Published var selectedNegativeId: UUID? = nil
  @Published var recipe: DevelopRecipe = DevelopRecipe()
  @Published var viewMode: ViewMode = .film
  @Published var splitRatio: CGFloat = 0.50

  @Published var previewImage: NSImage? = nil
  @Published var rawPreviewImage: NSImage? = nil
  @Published var isDecoding: Bool = false
  @Published var isDeveloping: Bool = false
  @Published var statusText: String = "Drop Fujifilm .RAF or DNG files to begin"
  @Published var lastElapsedMs: Int = 0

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
    for url in collected {
      if let existing = negatives.first(where: { $0.url == url }) {
        if firstNewId == nil { firstNewId = existing.id }
        continue
      }
      let item = LoadedNegative(
        id: UUID(),
        url: url,
        fileName: url.lastPathComponent,
        fileExtension: url.pathExtension.uppercased(),
        thumbnail: nil,
        fullWidth: 0,
        fullHeight: 0,
        cameraModel: nil
      )
      negatives.append(item)
      if firstNewId == nil { firstNewId = item.id }
    }

    if let targetId = firstNewId {
      selectNegative(targetId)
    }
  }

  func selectNegative(_ id: UUID) {
    selectedNegativeId = id
    guard let neg = negatives.first(where: { $0.id == id }) else { return }

    if let cached = previewBuffers[id] {
      rawPreviewImage = NSImage(cgImage: RawDecoder.makeDisplayCGImage(from: cached), size: NSSize(width: cached.width, height: cached.height))
      scheduleDevelop(immediate: true)
      return
    }

    isDecoding = true
    previewImage = nil
    rawPreviewImage = nil
    statusText = "Decoding \(neg.fileName) into 32-bit linear light…"

    Task.detached(priority: .userInitiated) {
      do {
        let buf = try RawDecoder.decode(url: neg.url, targetLongEdge: 1560)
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

  func removeNegative(_ id: UUID) {
    negatives.removeAll(where: { $0.id == id })
    previewBuffers.removeValue(forKey: id)
    if selectedNegativeId == id {
      if let next = negatives.first {
        selectNegative(next.id)
      } else {
        selectedNegativeId = nil
        previewImage = nil
        rawPreviewImage = nil
        microImage = nil
        statusText = "Drop Fujifilm .RAF or DNG files to begin"
      }
    }
  }

  func resetSliders() {
    let keepStock = recipe.stock
    recipe = DevelopRecipe(stock: keepStock)
    scheduleDevelop(immediate: true)
  }

  func scheduleDevelop(immediate: Bool = false) {
    developTask?.cancel()
    guard let id = selectedNegativeId, let buf = previewBuffers[id] else { return }
    let currentRecipe = recipe
    let negName = selectedNegative?.fileName ?? ""

    developTask = Task {
      if !immediate {
        try? await Task.sleep(nanoseconds: 55_000_000) // 55ms smooth slider debounce
      }
      if Task.isCancelled { return }
      isDeveloping = true
      let result = await Task.detached(priority: .userInitiated) {
        SilverHalideEngine.develop(buffer: buf, recipe: currentRecipe)
      }.value
      if Task.isCancelled { return }
      previewImage = NSImage(cgImage: result.cgImage, size: NSSize(width: buf.width, height: buf.height))
      lastElapsedMs = result.elapsedMs
      isDeveloping = false
      statusText = "\(negName) · \(buf.fullWidth)×\(buf.fullHeight) RAW · \(currentRecipe.stock.name) · \(result.elapsedMs)ms"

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

  // MARK: - Single & Batch Pro Exports

  func exportCurrent(asTiff32: Bool) {
    guard let neg = selectedNegative else { return }
    let savePanel = NSSavePanel()
    let baseName = neg.url.deletingPathExtension().lastPathComponent
    let stockTag = recipe.stock.shortCode.replacingOccurrences(of: " ", with: "")
    savePanel.nameFieldStringValue = "\(baseName)_\(stockTag).\(asTiff32 ? "tiff" : "jpg")"
    savePanel.allowedContentTypes = [asTiff32 ? .tiff : .jpeg]
    guard savePanel.runModal() == .OK, let outUrl = savePanel.url else { return }

    let currentRecipe = recipe
    let fullRes = exportFullRes
    isExporting = true
    exportProgress = 0.2
    exportStatus = "Developing \(fullRes ? "full-resolution" : "half-res") \(neg.fileName)…"

    Task.detached(priority: .userInitiated) {
      do {
        let targetEdge = fullRes ? 0 : 2800
        let linear = try RawDecoder.decode(url: neg.url, targetLongEdge: targetEdge)
        await MainActor.run { self.exportProgress = 0.55 }
        let developed = SilverHalideEngine.develop(buffer: linear, recipe: currentRecipe)
        await MainActor.run { self.exportProgress = 0.85 }
        if asTiff32 {
          try SilverHalideEngine.writeFloat32Tiff(buffer: developed.linearScanned, to: outUrl)
        } else {
          try SilverHalideEngine.writeJpeg(cgImage: developed.cgImage, to: outUrl, quality: 0.96)
        }
        await MainActor.run {
          self.isExporting = false
          self.exportProgress = 1.0
          self.exportStatus = "Saved \(outUrl.lastPathComponent) (\(linear.width)×\(linear.height), \(developed.elapsedMs)ms)"
        }
      } catch {
        await MainActor.run {
          self.isExporting = false
          self.exportStatus = "Export failed: \(error.localizedDescription)"
        }
      }
    }
  }

  func batchExportAll(asTiff32: Bool) {
    guard !negatives.isEmpty else { return }
    let panel = NSOpenPanel()
    panel.title = "Choose Output Folder for Batch Export"
    panel.canChooseFiles = false
    panel.canChooseDirectories = true
    panel.canCreateDirectories = true
    guard panel.runModal() == .OK, let folderUrl = panel.url else { return }

    let items = negatives
    let currentRecipe = recipe
    let fullRes = exportFullRes
    let stockTag = currentRecipe.stock.shortCode.replacingOccurrences(of: " ", with: "")

    isExporting = true
    exportProgress = 0
    exportStatus = "Batch developing 0 / \(items.count)…"

    Task.detached(priority: .userInitiated) {
      var done = 0
      for neg in items {
        do {
          let linear = try RawDecoder.decode(url: neg.url, targetLongEdge: fullRes ? 0 : 2800)
          let dev = SilverHalideEngine.develop(buffer: linear, recipe: currentRecipe)
          let base = neg.url.deletingPathExtension().lastPathComponent
          let outUrl = folderUrl.appendingPathComponent("\(base)_\(stockTag).\(asTiff32 ? "tiff" : "jpg")")
          if asTiff32 {
            try SilverHalideEngine.writeFloat32Tiff(buffer: dev.linearScanned, to: outUrl)
          } else {
            try SilverHalideEngine.writeJpeg(cgImage: dev.cgImage, to: outUrl, quality: 0.95)
          }
        } catch {
          // Continue batch even if one file fails
        }
        done += 1
        let snapDone = done
        await MainActor.run {
          self.exportProgress = Double(snapDone) / Double(items.count)
          self.exportStatus = "Batch developing \(snapDone) / \(items.count)…"
        }
      }
      await MainActor.run {
        self.isExporting = false
        self.exportStatus = "Batch exported \(items.count) photo(s) to \(folderUrl.lastPathComponent)"
      }
    }
  }
}
