import CoreGraphics
import Foundation

struct Picture {
  let image: CGImage
  /// The size that touches on this picture refer to.
  let width: UInt32, height: UInt32
}

/// One device: its screen comes in, and touches go out, until it goes away or this is stopped. Touches, and the video
/// of a phone, go through scrcpy's server, which this starts on the device. An emulator hands over its screen itself.
final class Connection: @unchecked Sendable {
  let device: Device
  let pictures = Newest<Picture>()
  /// These run on the main queue.
  var onPicture: () -> Void = {}
  var onEnd: (_ problem: String?) -> Void = { _ in }

  private let adb: ADB
  private let ended = DispatchSemaphore(value: 0)
  private let lock = NSLock()
  private var sockets: [Socket] = []
  private var control: Socket?
  private var isStopped = false

  init(_ device: Device) {
    self.device = device
    adb = ADB(serial: device.serial)
  }

  func start() {
    Thread.detachNewThread { [self] in
      var problem: String?
      do { try run() } catch { problem = (error as? Failure)?.text }
      lock.withLock { (sockets, control) = ([], nil) }
      ended.signal()
      DispatchQueue.main.async { self.onEnd(problem) }
    }
  }

  func stop() {
    onPicture = {}
    onEnd = { _ in }
    lock.withLock {
      isStopped = true
      for socket in sockets { socket.hangUp() }
    }
  }

  /// Gives the connection a moment to clean up on the device.
  func waitForEnd() { _ = ended.wait(timeout: .now() + 1) }

  func send(_ message: [UInt8]) { lock.withLock { control }?.write(message) }

  private func run() throws {
    let environment = ProcessInfo.processInfo.environment
    guard let jar = environment["SCRCPY_SERVER_PATH"], let version = environment["SCRCPY_VERSION"] else {
      throw Failure("start this with the droidstream script")
    }
    let id = String(UInt32.random(in: 0x1000_0000...0x7FFF_FFFF), radix: 16)
    let copy = "/data/local/tmp/droidstream-\(id).jar"
    var isServing = false
    defer { if !isServing { _ = adb("shell", "rm", "-f", copy) } }
    guard adb("push", jar, copy) != nil else { throw Failure("scrcpy's server can't be copied to it") }
    guard let port = adb("forward", "tcp:0", "localabstract:scrcpy_\(id)").flatMap({ UInt16($0) }) else {
      throw Failure("adb can't forward a port to it")
    }
    let emulator = EmulatorScreen.endpoint(of: device.serial)
    let (server, first, second): (Process, Socket, Socket)
    do {
      // Open connections go on without the forward.
      defer { _ = adb("forward", "--remove", "tcp:\(port)") }
      let video = emulator == nil ? ["max_size=1920", "max_fps=60", "video_bit_rate=12000000"] : ["video=false"]
      // Once it runs, the server removes the copy itself.
      let started = adb.launch([
        "shell", "CLASSPATH=\(copy)", "app_process", "/", "com.genymobile.scrcpy.Server", version, "scid=\(id)",
        "log_level=warn", "audio=false", "tunnel_forward=true", "send_device_meta=false", "clipboard_autosync=false",
      ] + video)
      guard let started else { throw Failure("scrcpy's server can't be started") }
      server = started
      do {
        first = try answer(on: port, from: server)
        second = try open(emulator?.port ?? port)
      } catch {
        server.terminate()
        throw error
      }
    }
    isServing = true
    defer { server.terminate() }

    guard let emulator else {
      lock.withLock { control = second }
      return try readVideo(from: first)
    }
    lock.withLock { control = first }
    var hasPicture = false
    EmulatorScreen(second, port: emulator.port, token: emulator.token)?.read { image in
      hasPicture = true
      show(image, width: UInt32(image.width), height: UInt32(image.height))
    }
    if !hasPicture { throw Failure("the emulator doesn't show its screen") }
  }

  private func open(_ port: UInt16) throws -> Socket {
    guard let socket = Socket(port: port) else { throw Failure("it refused the connection") }
    return try lock.withLock {
      if isStopped { throw Failure("stopped") }
      sockets.append(socket)
      return socket
    }
  }

  /// adb takes connections before the server listens. The server is there once it says something.
  private func answer(on port: UInt16, from server: Process) throws -> Socket {
    let deadline = Date(timeIntervalSinceNow: 10)
    while server.isRunning, Date() < deadline {
      let socket = try open(port)
      if socket.read(1) != nil { return socket }
      lock.withLock { sockets.removeAll { $0 === socket } }
      usleep(100_000)
    }
    throw Failure("scrcpy's server doesn't answer")
  }

  private func readVideo(from socket: Socket) throws {
    guard socket.read(4) == Data("h264".utf8) else { throw Failure("it sends no video") }
    let decoder = Decoder()
    var size: (width: UInt32, height: UInt32) = (0, 0)
    // Every packet has 12 bytes in front. The first bit says that they hold a new size, the second that this packet
    // describes the ones to come.
    while let header = socket.read(12) {
      let numbers = [4, 8].map { start in header[start..<start + 4].reduce(UInt32(0)) { $0 << 8 | UInt32($1) } }
      if header[0] & 0x80 != 0 {
        size = (numbers[0], numbers[1])
        continue
      }
      guard let packet = socket.read(Int(numbers[1])) else { return }
      autoreleasepool {
        if header[0] & 0x40 != 0 {
          decoder.configure(packet)
        } else if let image = decoder.decode(packet) {
          show(image, width: size.width, height: size.height)
        }
      }
    }
  }

  private func show(_ image: CGImage, width: UInt32, height: UInt32) {
    guard pictures.put(Picture(image: image, width: width, height: height)) else { return }
    DispatchQueue.main.async { self.onPicture() }
  }
}

/// What scrcpy's server understands, as bytes.
enum Message {
  enum Action: UInt8 { case down, up, move }
  /// Android's own numbers for its keys.
  enum Button: UInt32 {
    case home = 3, back = 4, recents = 187, volumeUp = 24, volumeDown = 25, power = 26
    case up = 19, down = 20, left = 21, right = 22, tab = 61, enter = 66, backspace = 67, delete = 112
  }

  /// Types text. Only plain letters can be typed as keys, and any other text goes through the device's clipboard.
  static func type(_ text: String, pasted: Bool) -> [UInt8] {
    let isPlain = text.utf8.allSatisfy { (0x20..<0x7F).contains($0) }
    if pasted || !isPlain {
      let utf8 = Array(text.utf8.prefix(200_000))
      return [9] + bytes(UInt64(0)) + [1] + bytes(UInt32(utf8.count)) + utf8
    }
    // It takes 300 at a time.
    let utf8 = Array(text.utf8)
    return stride(from: 0, to: utf8.count, by: 300).flatMap { start -> [UInt8] in
      let part = utf8[start..<min(start + 300, utf8.count)]
      return [1] + bytes(UInt32(part.count)) + part
    }
  }

  static func touch(_ action: Action, at point: CGPoint, on picture: Picture) -> [UInt8] {
    let finger = Int64(-2)
    let pressure: UInt16 = action == .up ? 0 : .max
    return [2, action.rawValue] + bytes(finger) + position(point, on: picture) + bytes(pressure) + bytes(UInt64(0))
  }

  static func press(_ button: Button) -> [UInt8] {
    [Action.down, .up].flatMap { [0, $0.rawValue] + bytes(button.rawValue) + bytes(UInt64(0)) }
  }

  /// One notch of the wheel, of the 16 that scrcpy allows at once.
  static func scroll(up: Bool, at point: CGPoint, on picture: Picture) -> [UInt8] {
    [3] + position(point, on: picture) + bytes(Int16(0)) + bytes(Int16(up ? 2047 : -2047)) + bytes(UInt32(0))
  }

  private static func position(_ point: CGPoint, on picture: Picture) -> [UInt8] {
    func pixel(_ share: Double, of size: UInt32) -> UInt32 { UInt32(max(0, min(share, 1)) * Double(max(1, size) - 1)) }
    return bytes(pixel(point.x, of: picture.width)) + bytes(pixel(point.y, of: picture.height))
      + bytes(UInt16(picture.width)) + bytes(UInt16(picture.height))
  }
}
