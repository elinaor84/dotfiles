import Foundation

struct Failure: Error {
  let text: String
  init(_ text: String) { self.text = text }
}

/// adb, for one device or for all of them.
struct ADB {
  var serial: String?

  /// What the command printed, or nil if it failed.
  func callAsFunction(_ arguments: String...) -> String? {
    let pipe = Pipe()
    guard let process = launch(arguments, output: pipe) else { return nil }
    let printed = pipe.fileHandleForReading.readDataToEndOfFile()
    process.waitUntilExit()
    guard process.terminationStatus == 0 else { return nil }
    return String(decoding: printed, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
  }

  func launch(_ arguments: [String], output: Any = FileHandle.nullDevice) -> Process? {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
    process.arguments = ["adb"] + (serial.map { ["-s", $0] } ?? []) + arguments
    process.standardInput = FileHandle.nullDevice
    process.standardOutput = output
    process.standardError = FileHandle.nullDevice
    do { try process.run() } catch { return nil }
    return process
  }
}

/// A connection to a port on this Mac, open for as long as someone holds on to it.
final class Socket {
  private let descriptor: Int32

  init?(port: UInt16) {
    descriptor = socket(AF_INET, SOCK_STREAM, 0)
    var on: Int32 = 1
    setsockopt(descriptor, IPPROTO_TCP, TCP_NODELAY, &on, socklen_t(MemoryLayout.size(ofValue: on)))
    var address = sockaddr_in()
    address.sin_family = sa_family_t(AF_INET)
    address.sin_port = in_port_t(bigEndian: port)
    address.sin_addr = in_addr(s_addr: in_addr_t(bigEndian: INADDR_LOOPBACK))
    let size = socklen_t(MemoryLayout.size(ofValue: address))
    let isConnected = withUnsafeBytes(of: &address) {
      connect(descriptor, $0.assumingMemoryBound(to: sockaddr.self).baseAddress!, size) == 0
    }
    // Swift runs deinit for this too, as every property has its value by now.
    if !isConnected { return nil }
  }

  deinit { close(descriptor) }

  /// Waits for this many bytes. Returns nil when the other side is gone.
  func read(_ count: Int) -> Data? {
    guard (1...64 << 20).contains(count) else { return nil }
    var data = Data(count: count)
    let got = data.withUnsafeMutableBytes { recv(descriptor, $0.baseAddress, count, MSG_WAITALL) }
    return got == count ? data : nil
  }

  @discardableResult
  func write(_ bytes: [UInt8]) -> Bool { send(descriptor, bytes, bytes.count, 0) == bytes.count }

  /// Ends the connection for whoever waits in read.
  func hangUp() { shutdown(descriptor, SHUT_RDWR) }
}

/// Passes values between two threads. A value that nobody took in time makes room for the next.
final class Newest<Value>: @unchecked Sendable {
  private let lock = NSLock()
  private var value: Value?

  /// Returns whether the value before this one was taken.
  func put(_ new: Value) -> Bool {
    lock.withLock {
      let wasTaken = value == nil
      value = new
      return wasTaken
    }
  }

  func take() -> Value? {
    lock.withLock {
      defer { value = nil }
      return value
    }
  }
}

/// A number as the bytes that go over a network.
func bytes<Number: FixedWidthInteger>(_ number: Number) -> [UInt8] {
  (1...Number.bitWidth / 8).map { UInt8(truncatingIfNeeded: number >> (Number.bitWidth - 8 * $0)) }
}
