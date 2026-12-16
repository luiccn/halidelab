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

  var body: some View {
    HSplitView {
      filmStripSidebar
        .frame(minWidth: 195, idealWidth: 220, maxWidth: 270)

      centerDarkroomStage
        .frame(minWidth: 480, maxWidth: .infinity, maxHeight: .infinity)

      inspectorPanel
        .frame(minWidth: 300, idealWidth: 330, maxWidth: 380)
    }
    .background(DarkroomColors.obsidian)
    .preferredColorScheme(.dark)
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
          Text("MACOS RAW DARKROOM")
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
                  Text(String(format: "#%02d · %@", idx + 1, item.fileExtension))
                    .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                    .foregroundColor(isSel ? DarkroomColors.amber : DarkroomColors.cyan)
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
          Button("Batch JPEG") {
            vm.batchExportAll(asTiff32: false)
          }
          .font(.system(size: 10.5, weight: .semibold, design: .monospaced))
          .buttonStyle(.bordered)
          .tint(DarkroomColors.amber)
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
      // Top View Mode Bar
      HStack(spacing: 10) {
        Picker("", selection: $vm.viewMode) {
          ForEach(ViewMode.allCases) { mode in
            Text(mode.rawValue).tag(mode)
          }
        }
        .pickerStyle(.segmented)
        .frame(maxWidth: 340)
        .onChange(of: vm.viewMode) { _, newMode in
          if newMode == .microscope {
            vm.scheduleMicroscope(immediate: true)
          }
        }

        Spacer()

        if vm.isDecoding || vm.isDeveloping {
          ProgressView()
            .controlSize(.small)
            .tint(DarkroomColors.amber)
        }

        Text(vm.recipe.stock.shortCode)
          .font(.system(size: 11, weight: .bold, design: .monospaced))
          .foregroundColor(vm.recipe.stock.accentColor)
          .padding(.horizontal, 8)
          .padding(.vertical, 4)
          .background(DarkroomColors.elevated)
          .cornerRadius(6)
      }
      .padding(.horizontal, 16)
      .padding(.vertical, 10)
      .background(DarkroomColors.surface)

      Divider().background(DarkroomColors.border)

      // Main Canvas
      ZStack {
        DarkroomColors.obsidian

        if let filmImg = vm.previewImage, let rawImg = vm.rawPreviewImage {
          switch vm.viewMode {
          case .film:
            Image(nsImage: filmImg)
              .resizable()
              .scaledToFit()
              .padding(18)

          case .raw:
            ZStack(alignment: .top) {
              Image(nsImage: rawImg)
                .resizable()
                .scaledToFit()
                .padding(18)
              Text("ORIGINAL 32-BIT LINEAR RAW")
                .font(.system(size: 11, weight: .bold, design: .monospaced))
                .foregroundColor(DarkroomColors.obsidian)
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
                .background(DarkroomColors.cyan)
                .cornerRadius(6)
                .padding(.top, 26)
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
            Text("Drop Fujifilm X-Trans .RAF or .DNG negatives anywhere in this window.\nSimulates spectral exposure, remjet-less halation, 3-population AgX crystals & RA-4/E-6 curves.")
              .font(.system(size: 12.5))
              .foregroundColor(DarkroomColors.mist)
              .multilineTextAlignment(.center)
              .frame(maxWidth: 440)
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

      Divider().background(DarkroomColors.border)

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
        }
      }
      .padding(.horizontal, 14)
      .padding(.vertical, 8)
      .background(DarkroomColors.surface)
    }
  }

  // MARK: - Right Inspector Panel (10 Film Stocks + Sliders + Pro Export)

  private var inspectorPanel: some View {
    VStack(spacing: 0) {
      ScrollView {
        VStack(alignment: .leading, spacing: 16) {
          // 10 Datasheet-Calibrated Film Stocks
          VStack(alignment: .leading, spacing: 10) {
            Text("FILM STOCK EMULSION")
              .font(.system(size: 11, weight: .bold, design: .monospaced))
              .foregroundColor(DarkroomColors.amber)

            ForEach(StockCategory.allCases) { cat in
              let group = FilmStock.all.filter { $0.category == cat }
              VStack(alignment: .leading, spacing: 6) {
                Text(cat.rawValue)
                  .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                  .foregroundColor(DarkroomColors.cyan)
                  .padding(.top, 2)

                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 6) {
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
                            .font(.system(size: 11, weight: .bold, design: .monospaced))
                            .foregroundColor(active ? DarkroomColors.cream : DarkroomColors.mist)
                            .lineLimit(1)
                          Text("ISO \(stock.iso)")
                            .font(.system(size: 9, design: .monospaced))
                            .foregroundColor(DarkroomColors.mist.opacity(0.8))
                        }
                        Spacer(minLength: 0)
                      }
                      .padding(.horizontal, 8)
                      .padding(.vertical, 7)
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
              Text(vm.recipe.stock.datasheetRef)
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

          // Optical & Scanner Controls
          VStack(alignment: .leading, spacing: 10) {
            HStack {
              Text("EXPOSURE & SCANNER")
                .font(.system(size: 11, weight: .bold, design: .monospaced))
                .foregroundColor(DarkroomColors.amber)
              Spacer()
              Button("Reset") { vm.resetSliders() }
                .font(.system(size: 10.5, design: .monospaced))
                .buttonStyle(.plain)
                .foregroundColor(DarkroomColors.cyan)
            }

            DarkroomControlSlider(label: "Exposure EV", valueText: String(format: "%+.1f EV", vm.recipe.exposureEv), value: $vm.recipe.exposureEv, range: -3.0...3.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scan Density", valueText: String(format: "%+.2f", vm.recipe.scanDensity), value: $vm.recipe.scanDensity, range: -1.0...1.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scan Contrast", valueText: String(format: "%.2f×", vm.recipe.scanContrast), value: $vm.recipe.scanContrast, range: 0.65...1.45) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scanner Warmth", valueText: String(format: "%+.2f", vm.recipe.scanWarmth), value: $vm.recipe.scanWarmth, range: -1.0...1.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Scanner Tint", valueText: String(format: "%+.2f", vm.recipe.scanTint), value: $vm.recipe.scanTint, range: -1.0...1.0) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Halation Scatter", valueText: "\(Int(vm.recipe.halationStrength * 100))%", value: $vm.recipe.halationStrength, range: 0.0...1.8) { vm.scheduleDevelop() }
            DarkroomControlSlider(label: "Silver Halide Grain", valueText: "\(Int(vm.recipe.grainIntensity * 100))%", value: $vm.recipe.grainIntensity, range: 0.0...1.8) { vm.scheduleDevelop() }
          }
        }
        .padding(14)
      }

      Divider().background(DarkroomColors.border)

      // Bottom Export Dock
      VStack(spacing: 8) {
        Toggle("Full Native Sensor Resolution (100%)", isOn: $vm.exportFullRes)
          .font(.system(size: 11, design: .monospaced))
          .foregroundColor(DarkroomColors.mist)
          .toggleStyle(.checkbox)

        if vm.isExporting {
          ProgressView(value: vm.exportProgress)
            .tint(DarkroomColors.amber)
        }

        HStack(spacing: 8) {
          Button(action: { vm.exportCurrent(asTiff32: false) }) {
            Label("Export JPEG", systemImage: "square.and.arrow.down")
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.borderedProminent)
          .tint(DarkroomColors.amber)
          .disabled(vm.selectedNegative == nil || vm.isExporting)

          Button(action: { vm.exportCurrent(asTiff32: true) }) {
            Text("32-bit TIFF")
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.bordered)
          .disabled(vm.selectedNegative == nil || vm.isExporting)
        }

        if vm.negatives.count > 1 {
          Button(action: { vm.batchExportAll(asTiff32: false) }) {
            Text("Batch Export All \(vm.negatives.count) RAWs (JPEG)")
              .font(.system(size: 11, weight: .semibold, design: .monospaced))
              .frame(maxWidth: .infinity)
          }
          .buttonStyle(.bordered)
          .disabled(vm.isExporting)
        }
      }
      .padding(14)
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

        // Draggable amber divider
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

        // Badges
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
      // Draggable Film Plane Minimap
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

      // High-Magnification Crystal Loupe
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
          // Optical crosshair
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

        // Telemetry Strip
        if let tel = vm.microTelemetry {
          HStack(spacing: 16) {
            Text(tel.zoneLabel).foregroundColor(DarkroomColors.cyan)
            Text("AgX \(tel.densityPercent)%").foregroundColor(DarkroomColors.cream)
            Text(String(format: "%.2f μm", tel.meanGrainMicrons)).foregroundColor(DarkroomColors.amber)
          }
          .font(.system(size: 11, weight: .semibold, design: .monospaced))
        }

        // Zoom + Channel Controls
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
