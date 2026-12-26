import CoreGraphics
import Foundation

/// Streams an emulator's screen over its own gRPC interface, as Android Studio does.
/// Emulators encode video in software and fall seconds behind; this hands over raw pixels in shared memory.
final class EmulatorScreen {
  private let socket: Socket
  private let memory: UnsafeMutableRawPointer
  private static let capacity = 64 << 20

  /// What the emulator with this serial publishes for local clients.
  static func details(of serial: String) -> [Substring: Substring] {
    let folder = FileManager.default.homeDirectoryForCurrentUser
      .appendingPathComponent("Library/Caches/TemporaryItems/avd/running")
    let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
    for file in files where file.pathExtension == "ini" {
      guard let text = try? String(contentsOf: file, encoding: .utf8) else { continue }
      var values: [Substring: Substring] = [:]
      for line in text.split(whereSeparator: \.isNewline) {
        guard let equals = line.firstIndex(of: "=") else { continue }
        values[line[..<equals]] = line[line.index(after: equals)...]
      }
      if let adbPort = values["port.serial"], serial == "emulator-\(adbPort)" { return values }
    }
    return [:]
  }

  /// Where it shows its screen, and the token to see it.
  static func endpoint(of serial: String) -> (port: UInt16, token: String)? {
    let details = details(of: serial)
    guard let port = details["grpc.port"].flatMap({ UInt16($0) }), let token = details["grpc.token"] else { return nil }
    return (port, String(token))
  }

  private let file: String

  init?(_ socket: Socket, port: UInt16, token: String) {
    self.socket = socket
    file = FileManager.default.temporaryDirectory.appendingPathComponent("droidstream-\(UUID().uuidString)").path
    let descriptor = open(file, O_RDWR | O_CREAT | O_EXCL, 0o600)
    guard descriptor >= 0 else { return nil }
    defer { close(descriptor) }
    guard ftruncate(descriptor, off_t(Self.capacity)) == 0,
      let memory = mmap(nil, Self.capacity, PROT_READ, MAP_SHARED, descriptor, 0), memory != MAP_FAILED
    else {
      unlink(file)
      return nil
    }
    self.memory = memory

    // ImageFormat { format: RGBA8888, transport: { channel: MMAP, handle: file } }
    let handle = Array("file://\(file)".utf8)
    let transport = [0x08, 1, 0x12] + varint(handle.count) + handle
    let format = [0x08, 1, 0x32] + varint(transport.count) + transport
    guard Self.ask("EmulatorController/streamScreenshot", format, on: socket, port: port, token: token) else { return nil }
  }

  /// Opens the window with the emulator's own settings: location, battery and so on.
  static func showSettings(of serial: String) -> Bool {
    guard let endpoint = endpoint(of: serial), let socket = Socket(port: endpoint.port),
      ask("UiController/showExtendedControls", [], on: socket, port: endpoint.port, token: endpoint.token)
    else { return false }
    // Hanging up before the answer, which starts with its headers, would take the question back.
    while let header = socket.read(9) {
      if header[3] == 1 { return true }
      let length = Int(header[0]) << 16 | Int(header[1]) << 8 | Int(header[2])
      if length > 0, socket.read(length) == nil { break }
    }
    return false
  }

  /// Calls a method of the emulator with one message, as gRPC over HTTP/2.
  private static func ask(_ method: String, _ message: [UInt8], on socket: Socket, port: UInt16, token: String) -> Bool {
    let windowLimit = UInt32(Int32.max)
    var request = Array("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".utf8)
    request += frame(type: 4, stream: 0, bytes(UInt16(4)) + bytes(windowLimit))
    request += frame(type: 8, stream: 0, bytes(windowLimit - 65535))
    let headers = [
      (":method", "POST"), (":scheme", "http"), (":authority", "localhost:\(port)"),
      (":path", "/android.emulation.control.\(method)"),
      ("content-type", "application/grpc"), ("te", "trailers"), ("authorization", "Bearer \(token)"),
    ]
    request += frame(type: 1, flags: 4, stream: 1, headers.flatMap { [0] + text($0.0) + text($0.1) })
    request += frame(type: 0, flags: 1, stream: 1, [0] + bytes(UInt32(message.count)) + message)
    return socket.write(request)
  }

  deinit {
    munmap(memory, Self.capacity)
    unlink(file)
  }

  /// Calls back with every new picture until the connection ends.
  func read(onImage: (CGImage) -> Void) {
    var body = Data()
    while let header = socket.read(9) {
      let length = Int(header[0]) << 16 | Int(header[1]) << 8 | Int(header[2])
      guard let payload = length == 0 ? Data() : socket.read(length) else { return }
      switch (header[3], header[4]) {
      case (0, _):
        body.append(payload)
        while body.count >= 5 {
          let size = body[1..<5].reduce(0) { $0 << 8 | Int($1) }
          guard body.count >= 5 + size else { break }
          let message = Data(body[5..<5 + size])
          body = Data(body[(5 + size)...])
          autoreleasepool {
            guard let image = image(from: message) else { return }
            // The emulator has the file open by now. Without a name it can't be left behind.
            unlink(file)
            onImage(image)
          }
        }
      case (1, let flags) where flags & 1 != 0: return
      case (3, _), (7, _): return
      case (4, 0): socket.write(frame(type: 4, flags: 1, stream: 0, []))
      case (6, 0): socket.write(frame(type: 6, flags: 1, stream: 0, Array(payload)))
      default: break
      }
    }
  }

  private func image(from message: Data) -> CGImage? {
    guard let format = field(1, in: message).data, let width = field(3, in: format).number, let height = field(4, in: format).number,
      width > 0, height > 0, width * height * 4 <= Self.capacity,
      let provider = CGDataProvider(data: Data(bytes: memory, count: width * height * 4) as CFData)
    else { return nil }
    return CGImage(
      width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32, bytesPerRow: width * 4,
      space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
      provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
  }

  /// One field of a protobuf message.
  private func field(_ wanted: Int, in message: Data) -> (number: Int?, data: Data?) {
    let message = [UInt8](message)
    var index = 0
    func varint() -> Int {
      var value = 0, shift = 0
      while index < message.count {
        let byte = message[index]
        index += 1
        if shift < 63 { value |= Int(byte & 0x7F) << shift }
        shift += 7
        if byte & 0x80 == 0 { break }
      }
      return value
    }
    while index < message.count {
      let key = varint()
      switch key & 7 {
      case 0:
        let value = varint()
        if key >> 3 == wanted { return (value, nil) }
      case 1: index += 8
      case 2:
        let size = varint()
        guard size >= 0, size <= message.count - index else { return (nil, nil) }
        if key >> 3 == wanted { return (nil, Data(message[index..<index + size])) }
        index += size
      case 5: index += 4
      default: return (nil, nil)
      }
    }
    return (nil, nil)
  }
}

private func frame(type: UInt8, flags: UInt8 = 0, stream: UInt32, _ payload: [UInt8]) -> [UInt8] {
  Array(bytes(UInt32(payload.count)).dropFirst()) + [type, flags] + bytes(stream) + payload
}

private func varint(_ number: Int) -> [UInt8] {
  number < 0x80 ? [UInt8(number)] : [UInt8(number & 0x7F) | 0x80] + varint(number >> 7)
}

/// An uncompressed HPACK string.
private func text(_ string: String) -> [UInt8] {
  let utf8 = Array(string.utf8)
  return (utf8.count < 0x7F ? [UInt8(utf8.count)] : [0x7F] + varint(utf8.count - 0x7F)) + utf8
}
