import Foundation

struct Device {
  let serial: String
  let name: String
  let system: String

  /// The name, and for an emulator the port that tells it from others: Pixel_9:5554.
  var caption: String { isEmulator ? "\(name):\(serial.dropFirst(9))" : name }

  var isEmulator: Bool { serial.hasPrefix("emulator-") }
  /// An emulator that has to be started first.
  var isOff: Bool { serial.hasPrefix(Self.off) }
  private static let off = "avd:"

  /// The devices adb can use now, and the emulators that are off.
  static func all(known: [Device] = []) -> [Device] {
    let connected = connected(known: known)
    return connected + AVD.names().filter { name in !connected.contains { $0.name == name } }.map {
      Device(serial: off + $0, name: $0, system: "off")
    }
  }

  /// The devices adb can use now. Asking a device for its name is slow, so pass the ones you know already.
  static func connected(known: [Device] = []) -> [Device] {
    (ADB()("devices") ?? "").split(separator: "\n").compactMap { line in
      let columns = line.split(separator: "\t")
      guard columns.count == 2, columns[1] == "device" else { return nil }
      let serial = String(columns[0])
      // One that still starts can't tell everything yet.
      return known.first { $0.serial == serial && !$0.system.isEmpty } ?? Device(asking: serial)
    }
  }

  private init(serial: String, name: String, system: String) {
    self.serial = serial
    self.name = name
    self.system = system
  }

  private init(asking serial: String) {
    let adb = ADB(serial: serial)
    let emulator = serial.hasPrefix("emulator-") ? adb("emu", "avd", "name")?.split(whereSeparator: \.isNewline).first : nil
    self.serial = serial
    name = emulator.map(String.init) ?? adb("shell", "getprop", "ro.product.model") ?? serial
    system = adb("shell", "getprop", "ro.build.version.release").map { "Android \($0)" } ?? ""
  }
}

/// The list that asks which device to mirror.
struct DeviceList {
  private(set) var devices: [Device]
  private var marked: String?
  private let current: String?
  /// The terminal's row of the first device, from 0.
  private var firstRow = 0

  init(_ devices: [Device], current: String?) {
    self.devices = devices
    self.current = current
    let others = devices.drop { $0.serial != current }.dropFirst() + devices
    marked = others.first?.serial
  }

  var choice: Device? { devices.first { $0.serial == marked } ?? devices.first }

  func device(atRow row: Int) -> Device? { devices.indices.contains(row - firstRow) ? devices[row - firstRow] : nil }

  mutating func replace(with devices: [Device]) { self.devices = devices }

  mutating func mark(next step: Int) {
    guard let index = devices.firstIndex(where: { $0.serial == choice?.serial }) else { return }
    marked = devices[(index + step + devices.count) % devices.count].serial
  }

  mutating func lines(in size: Terminal.Size) -> String {
    let rows = devices.enumerated().map { index, device in
      let number = index < 9 ? "\(index + 1)" : " "
      return " \(number)  \(device.name)  \(device.system)\(device.serial == current ? "  (this one)" : "") "
    }
    let help = "↑ ↓ and Enter, or click. Esc goes back."
    let width = min(size.columns, (rows + [help]).map(\.count).max() ?? 0)
    let left = (size.columns - width) / 2
    let top = max(0, (size.rows - devices.count - 4) / 2)
    firstRow = top + 2

    var text = Terminal.move(left, top) + "\u{1B}[1mMirror which device?\u{1B}[m"
    if devices.isEmpty { text += Terminal.move(left, firstRow) + "None is connected yet." }
    for (index, row) in rows.enumerated() {
      let line = String(row.prefix(width)).padding(toLength: width, withPad: " ", startingAt: 0)
      let isMarked = devices[index].serial == choice?.serial
      text += Terminal.move(left, firstRow + index) + (isMarked ? "\u{1B}[7m\(line)\u{1B}[m" : line)
    }
    return text + Terminal.move(left, firstRow + max(1, devices.count) + 1) + "\u{1B}[2m\(help)\u{1B}[m"
  }
}
