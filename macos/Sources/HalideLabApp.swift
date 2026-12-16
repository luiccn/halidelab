import SwiftUI
import AppKit

@main
struct HalideLabApp: App {
  @StateObject private var vm = DarkroomViewModel()

  var body: some Scene {
    WindowGroup("HalideLab Darkroom") {
      ContentView(vm: vm)
        .frame(minWidth: 1020, minHeight: 680)
        .onAppear {
          NSApp.setActivationPolicy(.regular)
          NSApp.activate(ignoringOtherApps: true)
          // Support launching with RAW file paths passed on command line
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

        Button("Export Full-Res JPEG…") {
          vm.exportCurrent(asTiff32: false)
        }
        .keyboardShortcut("e", modifiers: .command)
        .disabled(vm.selectedNegative == nil)

        Button("Export 32-bit Float TIFF…") {
          vm.exportCurrent(asTiff32: true)
        }
        .keyboardShortcut("e", modifiers: [.command, .shift])
        .disabled(vm.selectedNegative == nil)
      }
    }
  }
}
