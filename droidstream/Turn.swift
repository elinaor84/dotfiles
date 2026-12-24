import Foundation

/// A phone whose screen this mirror turned on its side. Only a hand can turn the phone itself, so this sets the
/// screen instead, and puts back what was set before.
final class TurnedPhone {
  private let adb: ADB
  private let autoRotate: String, rotation: String

  init(_ serial: String) {
    let adb = ADB(serial: serial)
    self.adb = adb
    func setting(_ name: String) -> String {
      let value = adb("shell", "settings", "get", "system", name) ?? ""
      return Int(value) == nil ? "0" : value
    }
    autoRotate = setting("accelerometer_rotation")
    rotation = setting("user_rotation")
    set(autoRotate: "0", rotation: "1")
  }

  func putBack() { set(autoRotate: autoRotate, rotation: rotation) }

  private func set(autoRotate: String, rotation: String) {
    _ = adb("shell", "settings put system accelerometer_rotation \(autoRotate); settings put system user_rotation \(rotation)")
  }
}
