import SwiftUI
import AppKit
import UniformTypeIdentifiers

private enum DarkroomColors {
  static let obsidian = Color(red: 0.035, green: 0.035, blue: 0.043)
  static let surface = Color(red: 0.075, green: 0.075, blue: 0.090)
  static let elevated = Color(red: 0.110, green: 0.110, blue: 0.133)
  static let border = Color(red: 0.175, green: 0.175, blue: 0.210)
  static let amber = Color(red: 0.922, green: 0.541, blue: 0.243)
  static let crimson = Color(red: 0.851, green: 0.275, blue: 0.243)
  static let cyan = Color(red: 0.353, green: 0.659, blue: 0.722)
  static let cream = Color(red: 0.949, green: 0.929, blue: 0.894)
  static let mist = Color(red: 0.659, green: 0.639, blue: 0.608)
}

struct ContentView: View {
  @ObservedObject var vm: DarkroomViewModel
  @State private var isDropTargeted = false
  @State private var panOffset: CGSize = .zero
  @State private var lastPanOffset: CGSize = .zero

  var body: some View {
    HSplitView {
      filmStripSidebar
        .frame(minWidth: 195, idealWidth: 225, maxWidth: 270)

      centerDarkroomStage
        .frame(minWidth: 500, maxWidth: .infinity, maxHeight: .infinity)

      inspectorPanel
        .frame(minWidth: 315, idealWidth: 345, maxWidth: 395)
    }
    .background(DarkroomColors.obsidian)
    .preferredColorScheme(.dark)
    .onChange(of: vm.canvasZoom) { _, newZoom in
      if newZoom == .fit {
        panOffset = .zero
        lastPanOffset = .zero
      }
    }
    .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
      handleDrop(providers: providers)
    }
    .overlay {
      if isDropTargeted {
        RoundedRectangle(cornerRadius: 16)
          .stroke(DarkroomColors.amber, style: StrokeStyle(lineWidth: 3, dash: [10, 6]))
          .background(DarkroomColors.amber.opacity(0.08))
          .overlay(
            Text("DROP FUJIFILM .RAF / RAW FILES TO DEVELOP")
              .font(.system(.headline, design: .monospaced))
              .foregroundColor(DarkroomColors.amber)
              .padding(18)
              .background(DarkroomColors.obsidian.opacity(0.9))
              .cornerRadius(10)
          )
          .padding(12)
      }
    }
  }

  // MARK: - Left Film Strip Sidebar

  private var filmStripSidebar: some View {
    VStack(spacing: 0) {
      HStack {
        VStack(alignment: .leading, spacing: 2) {
          Text("HALIDELAB")
            .font(.system(size: 13, weight: .bold, design: .monospaced))
            .foregroundColor(DarkroomColors.amber)
          Text("PHYSICS v2 · \(FilmStock.all.count) STOCKS")
            .font(.system(size: 9.5, weight: .medium, design: .monospaced))
            .foregroundColor(DarkroomColors.mist)
        }
        Spacer()
        Button(action: { vm.openFilesPanel() }) {
          Image(systemName: "plus.rectangle.on.folder")
            .font(.system(size: 14))
        }
        .buttonStyle(.borderless)
        .foregroundColor(DarkroomColors.cream)
        .help("Open Fujifilm .RAF / RAW files or folder (⌘O)")
      }
      .padding(14)
      .background(DarkroomColors.surface)

      Divider().background(DarkroomColors.border)

      if vm.negatives.isEmpty {
        VStack(spacing: 12) {
          Spacer()
          Image(systemName: "film.stack")
            .font(.system(size: 32))
            .foregroundColor(DarkroomColors.mist.opacity(0.6))
          Text("No Negatives Loaded")
            .font(.system(size: 13, weight: .semibold))
            .foregroundColor(DarkroomColors.cream)
          Text("Drag Fujifilm .RAF, .DNG, or a folder here")
            .font(.system(size: 11))
            .foregroundColor(DarkroomColors.mist)
            .multilineTextAlignment(.center)
          Button("Open RAW Files…") {
            vm.openFilesPanel()
          }
          .buttonStyle(.borderedProminent)
          .tint(DarkroomColors.amber)
          Spacer()
        }
        .padding(16)
      } else {
        ScrollView {
          LazyVStack(spacing: 8) {
            ForEach(Array(vm.negatives.enumerated()), id: \.element.id) { idx, item in
              let isSel = item.id == vm.selectedNegativeId
              HStack(spacing: 10) {
                ZStack {
                  RoundedRectangle(cornerRadius: 6)
                    .fill(Color.black)
                    .frame(width: 48, height: 60)
                  if let thumb = item.thumbnail {
                    Image(nsImage: thumb)
                      .resizable()
                      .scaledToFill()
                      .frame(width: 48, height: 60)
                      .clipped()
                      .cornerRadius(6)
                  } else {
                    Text(item.fileExtension)
                      .font(.system(size: 9, weight: .bold, design: .monospaced))
                      .foregroundColor(DarkroomColors.mist)
                  }
                }
                VStack(alignment: .leading, spacing: 3) {
                  HStack(spacing: 4) {
                    Text(String(format: "#%02d · %@", idx + 1, item.fileExtension))
                      .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                      .foregroundColor(isSel ? DarkroomColors.amber : DarkroomColors.cyan)
                    if let tag = vm.recipeSummary(for: item.id) {
                      Text("· \(tag)")
                        .font(.system(size: 9, design: .monospaced))
                        .foregroundColor(DarkroomColors.mist)
                        .lineLimit(1)
                    }
                  }
                  Text(item.fileName)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundColor(DarkroomColors.cream)
                    .lineLimit(1)
                    .truncationMode(.middle)
                  if item.fullWidth > 0 {
                    Text("\(item.fullWidth)×\(item.fullHeight)")
                      .font(.system(size: 10, design: .monospaced))
                      .foregroundColor(DarkroomColors.mist)
                  }
                }
                Spacer(minLength: 0)
              }
              .padding(8)
              .background(isSel ? DarkroomColors.elevated : DarkroomColors.surface)
              .overlay(
                RoundedRectangle(cornerRadius: 8)
                  .stroke(isSel ? DarkroomColors.amber : DarkroomColors.border, lineWidth: isSel ? 1.5 : 1)
              )
              .cornerRadius(8)
              .contentShape(Rectangle())
              .onTapGesture { vm.selectNegative(item.id) }
              .contextMenu {
                Button("Remove from Light Table", role: .destructive) {
                  vm.removeNegative(item.id)
                }
              }
            }
          }
          .padding(10)
        }
      }

      Divider().background(DarkroomColors.border)
      HStack {
        Text("\(vm.negatives.count) FRAME\(vm.negatives.count == 1 ? "" : "S")")
          .font(.system(size: 10, weight: .medium, design: .monospaced))
          .foregroundColor(DarkroomColors.mist)
        Spacer()
        if vm.negatives.count > 1 {
          Button("Sync Recipe") {
            vm.applyCurrentRecipeToAll()
          }
          .font(.system(size: 10, weight: .semibold, design: .monospaced))
          .buttonStyle(.bordered)
          .tint(DarkroomColors.cyan)
          .help("Copy current stock & slider recipe to all loaded frames")
        }
      }
      .padding(10)
      .background(DarkroomColors.surface)
    }
    .background(DarkroomColors.obsidian)
  }

  // MARK: - Center Darkroom Loupe Stage

  private var centerDarkroomStage: some View {
    VStack(spacing: 0) {
      // Top View Mode & Pro Toolbar
      HStack(spacing: 10) {
        Picker("", selection: $vm.viewMode) {
          ForEach(ViewMode.allCases) { mode in
            Text(mode.rawValue).tag(mode)
          }
        }
        .pickerStyle(.segmented)
        .frame(maxWidth: 330)
        .onChange(of: vm.viewMode) { _, newMode in
          if newMode == .microscope {
            vm.scheduleMicroscope(immediate: true)
          }
        }

        if vm.viewMode == .film || vm.viewMode == .raw {
          Picker("", selection: $vm.canvasZoom) {
            ForEach(CanvasZoom.allCases) { z in
              Text(z.rawValue).tag(z)
            }
          }
          .pickerStyle(.segmented)
          .frame(width: 145)
        }

        Button(action: {
          vm.showClippingOverlay.toggle()
          vm.scheduleDevelop(immediate: true)
        }) {
          Image(systemName: vm.showClippingOverlay ? "sun.max.trianglebadge.exclamationmark.fill" : "sun.max.trianglebadge.exclamationmark")
            .font(.system(size: 13))
            .foregroundColor(vm.showClippingOverlay ? DarkroomColors.crimson : DarkroomColors.mist)
        }
        .buttonStyle(.borderless)
        .help("Toggle Highlight Clipping (Red) & Halation Trigger (Amber) Overlay (Z)")

        Spacer()

        if vm.isDecoding || vm.isDeveloping {
          ProgressView()
            .controlSize(.small)
            .tint(DarkroomColors.amber)
        }

        if vm.lastElapsedMs > 0 {
          Text(vm.lastUsedMetal ? "METAL · \(vm.lastElapsedMs)ms" : "CPU · \(vm.lastElapsedMs)ms")
            .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
            .foregroundColor(vm.lastUsedMetal ? DarkroomColors.cyan : DarkroomColors.mist)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(DarkroomColors.elevated)
            .cornerRadius(5)
        }

        Text(vm.recipe.stock.shortCode)
          .font(.system(size: 11, weight: .bold, design: .monospaced))
          .foregroundColor(vm.recipe.stock.accentColor)
          .padding(.horizontal, 8)
          .padding(.vertical, 4)
          .background(DarkroomColors.elevated)
          .cornerRadius(6)
      }
      .padding(.horizontal, 14)
      .padding(.vertical, 9)
      .background(DarkroomColors.surface)
      .zIndex(10)

      Divider().background(DarkroomColors.border)

      // Main Canvas (clipped + bounded contentShape so 200% zoom NEVER overlaps toolbar hit-testing!)
      ZStack {
        DarkroomColors.obsidian

        if let filmImg = vm.previewImage, let rawImg = vm.rawPreviewImage {
          switch vm.viewMode {
          case .film:
            GeometryReader { _ in
              Image(nsImage: filmImg)
                .resizable()
                .scaledToFit()
                .scaleEffect(vm.canvasZoom.scale)
                .offset(panOffset)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(18)
            }
            .clipped()
            .contentShape(Rectangle())
            .onTapGesture(count: 2) {
              vm.canvasZoom = (vm.canvasZoom == .fit) ? .x100 : .fit
            }
            .gesture(
              DragGesture()
                .onChanged { val in
                  guard vm.canvasZoom != .fit else { return }
                  panOffset = CGSize(
                    width: lastPanOffset.width + val.translation.width,
                    height: lastPanOffset.height + val.translation.height
                  )
                }
                .onEnded { _ in
                  lastPanOffset = panOffset
                }
            )

          case .raw:
            ZStack(alignment: .top) {
              GeometryReader { _ in
                Image(nsImage: rawImg)
                  .resizable()
                  .scaledToFit()
                  .scaleEffect(vm.canvasZoom.scale)
                  .offset(panOffset)
                  .frame(maxWidth: .infinity, maxHeight: .infinity)
                  .padding(18)
              }
              .clipped()
              .contentShape(Rectangle())
              .onTapGesture(count: 2) {
                vm.canvasZoom = (vm.canvasZoom == .fit) ? .x100 : .fit
              }
              .gesture(
                DragGesture()
                  .onChanged { val in
                    guard vm.canvasZoom != .fit else { return }
                    panOffset = CGSize(
                      width: lastPanOffset.width + val.translation.width,
                      height: lastPanOffset.height + val.translation.height
                    )
                  }
                  .onEnded { _ in
                    lastPanOffset = panOffset
                  }
              )
              Text("ORIGINAL 32-BIT LINEAR RAW")
                .font(.system(size: 11, weight: .bold, design: .monospaced))
                .foregroundColor(DarkroomColors.obsidian)
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(DarkroomColors.cyan)
                .cornerRadius(6)
                .padding(.top, 26)
                .allowsHitTesting(false)
            }

          case .split:
            SplitWipeViewport(
              rawImage: rawImg,
              filmImage: filmImg,
              stockName: vm.recipe.stock.name.uppercased(),
              splitRatio: $vm.splitRatio
            )
            .padding(18)

          case .microscope:
            MicroscopeStageView(vm: vm, filmImage: filmImg)
              .padding(16)
          }
        } else if vm.isDecoding {
          VStack(spacing: 12) {
            ProgressView()
              .controlSize(.large)
              .tint(DarkroomColors.amber)
            Text(vm.statusText)
              .font(.system(size: 12, design: .monospaced))
              .foregroundColor(DarkroomColors.mist)
          }
        } else {
          VStack(spacing: 14) {
            Image(systemName: "camera.aperture")
              .font(.system(size: 52))
              .foregroundColor(DarkroomColors.amber.opacity(0.85))
            Text("HalideLab Silver Halide Darkroom")
              .font(.system(size: 20, weight: .semibold))
              .foregroundColor(DarkroomColors.cream)
            Text("Drop Fujifilm X-Trans .RAF or .DNG negatives anywhere in this window.\nMetal GPU Physics v2: 15 stocks, subtractive CMY DIR couplers, 3-pass halation, gelatin MTF & physical format grain.")
              .font(.system(size: 12.5))
              .foregroundColor(DarkroomColors.mist)
              .multilineTextAlignment(.center)
              .frame(maxWidth: 460)
            Button("Open Fujifilm .RAF / Folder…") {
              vm.openFilesPanel()
            }
            .buttonStyle(.borderedProminent)
            .tint(DarkroomColors.amber)
            .controlSize(.large)
          }
          .padding(32)
        }
      }
      .frame(maxWidth: .infinity, maxHeight: .infinity)
      .clipped()

      Divider().background(DarkroomColors.border)
        .zIndex(10)

      // Bottom Status Bar
      HStack {
        Text(vm.statusText)
          .font(.system(size: 11, design: .monospaced))
          .foregroundColor(DarkroomColors.mist)
          .lineLimit(1)
        Spacer()
        if let expMsg = vm.exportStatus {
          Text(expMsg)
            .font(.system(size: 11, weight: .medium, design: .monospaced))
            .foregroundColor(DarkroomColors.amber)
            .lineLimit(1)
        }
      }
      .padding(.horizontal, 14)
      .padding(.vertical, 8)
      .background(DarkroomColors.surface)
    }
  }

  // MARK: - Right Inspector Panel (Histogram + 15 Film Stocks + Chemistry + Export)

  private var inspectorPanel: some View {
    VStack(spacing: 0) {
      ScrollView {
        VStack(alignment: .leading, spacing: 14) {
          // Live RGB Histogram
          if let hist = vm.histogram {
            VStack(alignment: .leading, spacing: 4) {
              HStack {
                Text("RGB HISTOGRAM")
                  .font(.system(size: 9.5, weight: .bold, design: .monospaced))
                  .foregroundColor(DarkroomColors.mist)
                Spacer()
                Text(vm.recipe.filmFormat.shortLabel.uppercased())
                  .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                  .foregroundColor(DarkroomColors.cyan)
              }
              RgbHistogramView(histogram: hist)
                .frame(height: 62)
                .background(DarkroomColors.obsidian)
                .overlay(RoundedRectangle(cornerRadius: 6).stroke(DarkroomColors.border, lineWidth: 1))
                .cornerRadius(6)
            }
          }

          // 15 Datasheet-Calibrated Film Stocks
          VStack(alignment: .leading, spacing: 8) {
            Text("FILM STOCK EMULSION (\(FilmStock.all.count))")
              .font(.system(size: 11, weight: .bold, design: .monospaced))
              .foregroundColor(DarkroomColors.amber)

            ForEach(StockCategory.allCases) { cat in
              let group = FilmStock.all.filter { $0.category == cat }
              VStack(alignment: .leading, spacing: 5) {
                Text(cat.rawValue)
                  .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                  .foregroundColor(DarkroomColors.cyan)
                  .padding(.top, 2)

                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 5) {
                  ForEach(group) { stock in
                    let active = vm.recipe.stock.id == stock.id
                    Button(action: {
                      vm.recipe.stock = stock
                      vm.scheduleDevelop(immediate: true)
                    }) {
                      HStack(spacing: 6) {
                        Circle()
                          .fill(stock.accentColor)
                          .frame(width: 7, height: 7)
                        VStack(alignment: .leading, spacing: 1) {
                          Text(stock.shortCode)
                            .font(.system(size: 10.5, weight: .bold, design: .monospaced))
                            .foregroundColor(active ? DarkroomColors.cream : DarkroomColors.mist)
                            .lineLimit(1)
                          Text("ISO \(stock.iso)")
                            .font(.system(size: 8.5, design: .monospaced))
                            .foregroundColor(DarkroomColors.mist.opacity(0.8))
                        }
                        Spacer(minLength: 0)
                      }
                      .padding(.horizontal, 8)
                      .padding(.vertical, 6)
                      .background(active ? DarkroomColors.elevated : DarkroomColors.obsidian)
                      .overlay(
                        RoundedRectangle(cornerRadius: 7)
                          .stroke(active ? stock.accentColor : DarkroomColors.border, lineWidth: active ? 1.5 : 1)
                      )
                      .cornerRadius(7)
                    }
                    .buttonStyle(.plain)
                  }
                }
              }
            }

            // Selected Stock Datasheet Info
            VStack(alignment: .leading, spacing: 4) {
              Text(vm.recipe.stock.name)
                .font(.system(size: 13, weight: .semibold))
                .foregroundColor(DarkroomColors.cream)
              Text("\(vm.recipe.stock.datasheetRef) · \(vm.recipe.crystalOverride.resolve(for: vm.recipe.stock).shortLabel)")
                .font(.system(size: 10, weight: .medium, design: .monospaced))
                .foregroundColor(vm.recipe.stock.accentColor)
              Text(vm.recipe.stock.description)
                .font(.system(size: 11))
                .foregroundColor(DarkroomColors.mist)
                .fixedSize(horizontal: false, vertical: true)
            }
            .padding(10)
            .background(DarkroomColors.obsidian)
            .overlay(RoundedRectangle(cornerRadius: 8).stroke(DarkroomColors.border, lineWidth: 1))
            .cornerRadius(8)
          }

          Divider().background(DarkroomColors.border)

          // Film Format, Crystal Morphology & Optical Lens Filters
          VStack(alignment: .leading, spacing: 8) {
            Text("FORMAT · CRYSTAL · FILTER")
              .font(.system(size: 11, weight: .bold, design: .monospaced))
              .foregroundColor(DarkroomColors.amber)

            Picker("Format", selection: $vm.recipe.filmFormat) {
              ForEach(FilmFormat.allCases) { fmt in
                Text(fmt.shortLabel).tag(fmt)
              }
            }
            .pickerStyle(.segmented)
            .onChange(of: vm.recipe.filmFormat) { _, _ in vm.scheduleDevelop(immediate: true) }

            Picker("Crystal", selection: $vm.recipe.crystalOverride) {
              ForEach(CrystalTypeOverride.allCases) { c in
                Text(c.shortLabel).tag(c)
              }
            }
            .pickerStyle(.segmented)
            .onChange(of: vm.recipe.crystalOverride) { _, _ in vm.scheduleDevelop(immediate: true) }

            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 5), count: 6), spacing: 5) {
              ForEach(OpticalFilter.allCases) { filt in
                let isSel = vm.recipe.opticalFilter == filt
                let isRecommended85B = filt == .warm85B && vm.recipe.stock.tungstenBalanced
                Button(action: {
                  vm.recipe.opticalFilter = filt
                  vm.scheduleDevelop(immediate: true)
                }) {
                  Text(filt.shortLabel)
                    .font(.system(size: 10, weight: .bold, design: .monospaced))
                    .foregroundColor(isSel ? DarkroomColors.obsidian : (isRecommended85B ? DarkroomColors.amber : DarkroomColors.mist))
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 5)
                    .background(isSel ? DarkroomColors.amber : DarkroomColors.obsidian)
                    .overlay(
                      RoundedRectangle(cornerRadius: 6)
                        .stroke(isSel ? DarkroomColors.amber : (isRecommended85B ? DarkroomColors.amber.opacity(0.6) : DarkroomColors.border), lineWidth: 1)
                    )
                    .cornerRadius(6)
                }
                .buttonStyle(.plain)
                .help(filt.fullLabel)
              }
            }
          }

          Divider().background(DarkroomColors.border)

          // Chemistry, Exposure & Scanner Controls
          VStack(alignment: .leading, spacing: 10) {
            HStack {
              Text("CHEMISTRY & SCANNER")
                .font(.system(size: 11, weight: .bold, design: .monospaced))
                .foregroundColor(DarkroomColors.amber)
              Spacer()
              Button("Reset") { vm.resetSliders() }
                .font(.system(size: 10.5, design: .monospaced))
                .buttonStyle(.plain)
                .foregroundColor(DarkroomColors.cyan)
            }

            DarkroomControlSlider(label: "Exposure EV", valueText: String(format: "%+.1f EV", vm.recipe.exposureEv), value: $vm.recipe.exposureEv, range: -3.0...3.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Push / Pull Chem", valueText: String(format: "%+.1f stops", vm.recipe.pushPullStops), value: $vm.recipe.pushPullStops, range: -1.0...3.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scan Density", valueText: String(format: "%+.2f", vm.recipe.scanDensity), value: $vm.recipe.scanDensity, range: -1.0...1.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scan Contrast", valueText: String(format: "%.2f×", vm.recipe.scanContrast), value: $vm.recipe.scanContrast, range: 0.65...1.45) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scanner Warmth", valueText: String(format: "%+.2f", vm.recipe.scanWarmth), value: $vm.recipe.scanWarmth, range: -1.0...1.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scanner Tint", valueText: String(format: "%+.2f", vm.recipe.scanTint), value: $vm.recipe.scanTint, range: -1.0...1.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Halation Scatter", valueText: "\(Int(vm.recipe.halationStrength * 100))%", value: $vm.recipe.halationStrength, range: 0.0...1.8) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Silver Halide Grain", valueText: "\(Int(vm.recipe.grainIntensity * 100))%", value: $vm.recipe.grainIntensity, range: 0.0...1.8) { vm.scheduleDevelop() }

            Toggle("Auto-Meter RAW Exposure (Lift Dark RAWs)", isOn: $vm.autoExposeRaw)
              .font(.system(size: 10.5, design: .monospaced))
              .foregroundColor(DarkroomColors.mist)
              .toggleStyle(.checkbox)
              .onChange(of: vm.autoExposeRaw) { _, _ in vm.toggleAutoExposeRaw() }
          }
        }
        .padding(14)
      }

      Divider().background(DarkroomColors.border)

      // Bottom Pro Export Dock
      VStack(alignment: .leading, spacing: 7) {
        HStack {
          Toggle("Full Native Res", isOn: $vm.exportFullRes)
            .font(.system(size: 10.5, design: .monospaced))
            .foregroundColor(DarkroomColors.mist)
            .toggleStyle(.checkbox)
          Spacer()
          Toggle("Keep EXIF (No GPS)", isOn: $vm.preserveSafeExif)
            .font(.system(size: 10.5, design: .monospaced))
            .foregroundColor(DarkroomColors.mist)
            .toggleStyle(.checkbox)
        }

        if vm.isExporting {
          ProgressView(value: vm.exportProgress)
            .tint(DarkroomColors.amber)
        }

        HStack(spacing: 6) {
          Button(action: { vm.exportCurrent(format: .jpeg) }) {
            Label("JPEG", systemImage: "square.and.arrow.down")
              .font(.system(size: 11, weight: .semibold))
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.borderedProminent)
          .tint(DarkroomColors.amber)
          .disabled(vm.selectedNegative == nil || vm.isExporting)

          Button(action: { vm.exportCurrent(format: .tiff16) }) {
            Text("16b TIFF")
              .font(.system(size: 11))
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.bordered)
          .disabled(vm.selectedNegative == nil || vm.isExporting)

          Button(action: { vm.exportCurrent(format: .tiff32) }) {
            Text("32f TIFF")
              .font(.system(size: 11))
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.bordered)
          .disabled(vm.selectedNegative == nil || vm.isExporting)
        }

        if vm.negatives.count > 1 {
          HStack(spacing: 6) {
            Button("Batch \(vm.negatives.count) JPEG") {
              vm.batchExportAll(format: .jpeg)
            }
            .font(.system(size: 10.5, weight: .semibold, design: .monospaced))
            .frame(maxWidth: .infinity)
            .buttonStyle(.bordered)
            .disabled(vm.isExporting)

            Button("Batch 16b TIFF") {
              vm.batchExportAll(format: .tiff16)
            }
            .font(.system(size: 10.5, weight: .semibold, design: .monospaced))
            .frame(maxWidth: .infinity)
            .buttonStyle(.bordered)
            .disabled(vm.isExporting)
          }
        }
      }
      .padding(12)
      .background(DarkroomColors.surface)
    }
    .background(DarkroomColors.surface)
  }

  private func handleDrop(providers: [NSItemProvider]) -> Bool {
    var urls: [URL] = []
    let group = DispatchGroup()
    for provider in providers {
      if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
        group.enter()
        provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
          if let data = item as? Data, let url = URL(dataRepresentation: data, relativeTo: nil) {
            urls.append(url)
          } else if let url = item as? URL {
            urls.append(url)
          }
          group.leave()
        }
      }
    }
    group.notify(queue: .main) {
      if !urls.isEmpty { vm.loadURLs(urls) }
    }
    return true
  }
}

// MARK: - Subviews

private struct RgbHistogramView: View {
  let histogram: RgbHistogram

  var body: some View {
    Canvas { ctx, size in
      let maxVal = max(1.0, Double(histogram.maxBin))
      func drawChannel(_ bins: [Int], color: Color) {
        var path = Path()
        path.move(to: CGPoint(x: 0, y: size.height))
        for i in 0..<256 {
          let x = (CGFloat(i) / 255.0) * size.width
          let norm = min(1.0, Double(bins[i]) / maxVal)
          let y = size.height - CGFloat(norm) * (size.height - 4)
          path.addLine(to: CGPoint(x: x, y: y))
        }
        path.addLine(to: CGPoint(x: size.width, y: size.height))
        path.closeSubpath()
        ctx.fill(path, with: .color(color.opacity(0.32)))
        ctx.stroke(path, with: .color(color.opacity(0.85)), lineWidth: 0.8)
      }
      drawChannel(histogram.r, color: Color(red: 0.95, green: 0.30, blue: 0.28))
      drawChannel(histogram.g, color: Color(red: 0.28, green: 0.86, blue: 0.45))
      drawChannel(histogram.b, color: Color(red: 0.30, green: 0.60, blue: 0.98))
    }
  }
}

private struct DarkroomControlSlider: View {
  let label: String
  let valueText: String
  @Binding var value: Float
  let range: ClosedRange<Float>
  let onChanged: () -> Void

  var body: some View {
    VStack(spacing: 2) {
      HStack {
        Text(label)
          .font(.system(size: 11.5))
          .foregroundColor(DarkroomColors.cream)
        Spacer()
        Text(valueText)
          .font(.system(size: 11, weight: .semibold, design: .monospaced))
          .foregroundColor(DarkroomColors.amber)
      }
      Slider(value: $value, in: range) { _ in }
        .tint(DarkroomColors.amber)
        .onChange(of: value) { _, _ in onChanged() }
    }
  }
}

private struct SplitWipeViewport: View {
  let rawImage: NSImage
  let filmImage: NSImage
  let stockName: String
  @Binding var splitRatio: CGFloat

  var body: some View {
    GeometryReader { geo in
      let aspect = filmImage.size.width / max(1, filmImage.size.height)
      let fitW = min(geo.size.width, geo.size.height * aspect)
      let fitH = fitW / max(0.01, aspect)

      ZStack {
        Image(nsImage: filmImage)
          .resizable()
          .frame(width: fitW, height: fitH)

        Image(nsImage: rawImage)
          .resizable()
          .frame(width: fitW, height: fitH)
          .mask(
            HStack(spacing: 0) {
              Rectangle().frame(width: max(0, fitW * splitRatio))
              Spacer(minLength: 0)
            }
          )

        Rectangle()
          .fill(DarkroomColors.amber)
          .frame(width: 2, height: fitH)
          .offset(x: (splitRatio - 0.5) * fitW)

        Circle()
          .fill(DarkroomColors.amber)
          .frame(width: 28, height: 28)
          .overlay(
            Text("↔")
              .font(.system(size: 12, weight: .bold))
              .foregroundColor(DarkroomColors.obsidian)
          )
          .offset(x: (splitRatio - 0.5) * fitW)

        VStack {
          HStack {
            Text("LINEAR RAW")
              .font(.system(size: 10, weight: .bold, design: .monospaced))
              .foregroundColor(.white)
              .padding(.horizontal, 8)
              .padding(.vertical, 4)
              .background(Color.black.opacity(0.75))
              .cornerRadius(5)
            Spacer()
            Text(stockName)
              .font(.system(size: 10, weight: .bold, design: .monospaced))
              .foregroundColor(DarkroomColors.amber)
              .padding(.horizontal, 8)
              .padding(.vertical, 4)
              .background(Color.black.opacity(0.75))
              .cornerRadius(5)
          }
          .padding(10)
          Spacer()
        }
        .frame(width: fitW, height: fitH)
      }
      .frame(width: fitW, height: fitH)
      .clipShape(RoundedRectangle(cornerRadius: 10))
      .overlay(RoundedRectangle(cornerRadius: 10).stroke(DarkroomColors.border, lineWidth: 1))
      .gesture(
        DragGesture(minimumDistance: 0)
          .onChanged { value in
            let ratio = value.location.x / max(1, fitW)
            splitRatio = max(0.02, min(0.98, ratio))
          }
      )
      .position(x: geo.size.width / 2, y: geo.size.height / 2)
    }
  }
}

private struct MicroscopeStageView: View {
  @ObservedObject var vm: DarkroomViewModel
  let filmImage: NSImage

  var body: some View {
    HStack(spacing: 16) {
      GeometryReader { geo in
        let aspect = filmImage.size.width / max(1, filmImage.size.height)
        let fitW = min(geo.size.width, geo.size.height * aspect)
        let fitH = fitW / max(0.01, aspect)

        ZStack {
          Image(nsImage: filmImage)
            .resizable()
            .frame(width: fitW, height: fitH)
          let boxSize = max(16, fitW / CGFloat(vm.microZoom * 0.45))
          Rectangle()
            .stroke(DarkroomColors.amber, lineWidth: 2)
            .frame(width: boxSize, height: boxSize)
            .position(x: CGFloat(vm.microNormX) * fitW, y: CGFloat(vm.microNormY) * fitH)
        }
        .frame(width: fitW, height: fitH)
        .clipShape(RoundedRectangle(cornerRadius: 8))
        .overlay(RoundedRectangle(cornerRadius: 8).stroke(DarkroomColors.border, lineWidth: 1))
        .gesture(
          DragGesture(minimumDistance: 0)
            .onChanged { val in
              vm.microNormX = Float(max(0.02, min(0.98, val.location.x / max(1, fitW))))
              vm.microNormY = Float(max(0.02, min(0.98, val.location.y / max(1, fitH))))
              vm.scheduleMicroscope()
            }
        )
        .position(x: geo.size.width / 2, y: geo.size.height / 2)
      }
      .frame(maxWidth: 240)

      VStack(spacing: 12) {
        ZStack {
          RoundedRectangle(cornerRadius: 12)
            .fill(Color.black)
          if let mImg = vm.microImage {
            Image(nsImage: mImg)
              .resizable()
              .scaledToFit()
              .clipShape(RoundedRectangle(cornerRadius: 12))
          } else {
            ProgressView().tint(DarkroomColors.amber)
          }
          Path { path in
            path.move(to: CGPoint(x: 180 - 18, y: 180)); path.addLine(to: CGPoint(x: 180 - 5, y: 180))
            path.move(to: CGPoint(x: 180 + 5, y: 180)); path.addLine(to: CGPoint(x: 180 + 18, y: 180))
            path.move(to: CGPoint(x: 180, y: 180 - 18)); path.addLine(to: CGPoint(x: 180, y: 180 - 5))
            path.move(to: CGPoint(x: 180, y: 180 + 5)); path.addLine(to: CGPoint(x: 180, y: 180 + 18))
          }
          .stroke(Color.white.opacity(0.35), lineWidth: 1.2)
          .frame(width: 360, height: 360)
        }
        .frame(width: 360, height: 360)
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(DarkroomColors.amber.opacity(0.6), lineWidth: 1.5))

        if let tel = vm.microTelemetry {
          VStack(spacing: 4) {
            HStack(spacing: 14) {
              Text(tel.zoneLabel).foregroundColor(DarkroomColors.cyan)
              Text("AgX \(tel.densityPercent)%").foregroundColor(DarkroomColors.cream)
              Text(String(format: "%.2f μm", tel.meanGrainMicrons)).foregroundColor(DarkroomColors.amber)
            }
            Text(tel.crystalLabel)
              .font(.system(size: 10, weight: .bold, design: .monospaced))
              .foregroundColor(DarkroomColors.mist)
          }
          .font(.system(size: 11, weight: .semibold, design: .monospaced))
        }

        HStack(spacing: 6) {
          ForEach([Float(4), 8, 12, 18, 24], id: \.self) { z in
            Button("\(Int(z))×") {
              vm.microZoom = z
              vm.scheduleMicroscope(immediate: true)
            }
            .buttonStyle(.bordered)
            .tint(vm.microZoom == z ? DarkroomColors.amber : DarkroomColors.mist)
          }
        }
        Picker("Layer", selection: $vm.microChannel) {
          ForEach(MicroscopeChannel.allCases) { ch in
            Text(ch.rawValue).tag(ch)
          }
        }
        .pickerStyle(.segmented)
        .frame(maxWidth: 420)
        .onChange(of: vm.microChannel) { _, _ in vm.scheduleMicroscope(immediate: true) }
      }
      .frame(maxWidth: .infinity)
    }
  }
}
