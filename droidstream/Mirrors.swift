import Foundation

/// Which devices are on show now, in any tab: a file for every mirror, named after its process, that holds the serial.
enum Mirrors {
  private static let folder = ProcessInfo.processInfo.environment["DROIDSTREAM_CACHE"].map { URL(fileURLWithPath: $0 + "/mirrors") }
  private static var own: URL? { folder?.appendingPathComponent("\(getpid())") }

  static func note(_ serial: String) {
    guard let folder, let own else { return }
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try? Data(serial.utf8).write(to: own)
  }

  static func forget() {
    if let own { unlink(own.path) }
  }

  static func serials() -> Set<String> {
    guard let folder else { return [] }
    var serials: Set<String> = []
    for name in (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? [] {
      let file = folder.appendingPathComponent(name)
      if let process = Int32(name), isMirror(process), let serial = try? String(contentsOf: file, encoding: .utf8) {
        serials.insert(serial)
      } else {
        // Its mirror ended without a chance to clean up.
        unlink(file.path)
      }
    }
    return serials
  }

  /// Another program may have the number of a mirror that ended.
  private static func isMirror(_ process: Int32) -> Bool {
    func name(of process: Int32) -> String {
      var name = [CChar](repeating: 0, count: 256)
      return proc_name(process, &name, UInt32(name.count)) > 0 ? String(cString: name) : ""
    }
    return !name(of: process).isEmpty && name(of: process) == name(of: getpid())
  }
}
