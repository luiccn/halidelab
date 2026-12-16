import SwiftUI
import AppKit

@main
struct HalideLabApp: App {
  @StateObject private var vm = DarkroomViewModel()

  var body: some Scene {
    WindowGroup("HalideLab Darkroom") {
      ContentView(vm: vm)
        .frame(minWidth: 1080, minHeight: 700)
        .onAppear {
          NSApp.setActivationPolicy(.regular)
          NSApp.activate(ignoringOtherApps: true)
          let cliUrls = CommandLine.arguments.dropFirst().compactMap { arg -> URL? in
            let url = URL(fileURLWithPath: arg)
            return FileManager.default.fileExists(atPath: url.path) ? url : nil
          }
          if !cliUrls.isEmpty && vm.negatives.isEmpty {
            vm.loadURLs(cliUrls)
          }
        }
        .onOpenURL { url in
          vm.loadURLs([url])
        }
    }
    .windowStyle(.titleBar)
    .commands {
      CommandGroup(replacing: .newItem) {
        Button("Open RAW Files or Folder…") {
          vm.openFilesPanel()
        }
        .keyboardShortcut("o", modifiers: .command)

        Divider()

        Button("Export JPEG…") {
          vm.exportCurrent(format: .jpeg)
        }
        .keyboardShortcut("e", modifiers: .command)
        .disabled(vm.selectedNegative == nil)

        Button("Export 16-bit sRGB TIFF…") {
          vm.exportCurrent(format: .tiff16)
        }
        .keyboardShortcut("e", modifiers: [.command, .shift])
        .disabled(vm.selectedNegative == nil)

        Button("Export 32-bit Linear Float TIFF…") {
          vm.exportCurrent(format: .tiff32)
        }
        .keyboardShortcut("e", modifiers: [.command, .option])
        .disabled(vm.selectedNegative == nil)
      }

      CommandMenu("Darkroom") {
        Button("Toggle Linear RAW / Film") {
          vm.toggleRawComparison()
        }
        .keyboardShortcut("\\", modifiers: [])

        Button("Split Wipe View") {
          vm.viewMode = .split
        }
        .keyboardShortcut("w", modifiers: [])

        Button("Grain Microscope View") {
          vm.viewMode = .microscope
          vm.scheduleMicroscope(immediate: true)
        }
        .keyboardShortcut("m", modifiers: [])

        Button("Toggle Highlight & Halation Overlay") {
          vm.showClippingOverlay.toggle()
          vm.scheduleDevelop(immediate: true)
        }
        .keyboardShortcut("z", modifiers: [])

        Button("Reset Sliders") {
          vm.resetSliders()
        }
        .keyboardShortcut("r", modifiers: .command)

        Divider()

        ForEach(0..<min(9, FilmStock.all.count), id: \.self) { idx in
          Button(FilmStock.all[idx].name) {
            vm.selectStockByIndex(idx)
          }
          .keyboardShortcut(KeyEquivalent(Character("\(idx + 1)")), modifiers: .command)
        }
      }
    }
  }
}
