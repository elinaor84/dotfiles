import Foundation

/// The Rex pane this runs in. After you close a tab, Rex keeps its programs running for a while so that the closing
/// can be undone, and doesn't tell them.
final class RexPane {
  private let rex: URL, block: String
  private var misses = 0

  /// Returns nil outside Rex.
  init?() {
    let environment = ProcessInfo.processInfo.environment
    guard let folder = environment["REX_BIN_DIR"], let block = environment["REX_BLOCK"] else { return nil }
    rex = URL(fileURLWithPath: folder).appendingPathComponent("rex")
    self.block = block
  }

  /// Keeps telling, on the main queue, whether the pane is in a tab.
  func watch(_ tell: @escaping (_ isInTab: Bool) -> Void) {
    DispatchQueue.global().asyncAfter(deadline: .now() + 2) { [self] in
      if let isThere = isInTab() {
        misses = isThere ? 0 : misses + 1
        // Once can be a pane on its way to another tab.
        if misses != 1 { DispatchQueue.main.async { tell(isThere) } }
      }
      watch(tell)
    }
  }

  /// Returns nil if Rex doesn't say.
  private func isInTab() -> Bool? {
    let process = Process(), errors = Pipe()
    process.executableURL = rex
    process.arguments = ["--autostart=false", "--timeout", "3s", "block", "inspect", block]
    process.standardInput = FileHandle.nullDevice
    process.standardOutput = FileHandle.nullDevice
    process.standardError = errors
    guard (try? process.run()) != nil else { return nil }
    let said = String(decoding: errors.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
    process.waitUntilExit()
    if process.terminationStatus == 0 { return true }
    return said.contains("block target") && said.contains("not found") ? false : nil
  }
}
