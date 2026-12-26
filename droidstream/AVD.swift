import Foundation

/// An emulator that may be off. It starts without a window, as the mirror is one, and goes off with the last mirror.
enum AVD {
  /// The names of all emulators on this Mac.
  static func names() -> [String] {
    let process = Process(), pipe = Pipe()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
    process.arguments = ["emulator", "-list-avds"]
    process.standardInput = FileHandle.nullDevice
    process.standardOutput = pipe
    process.standardError = FileHandle.nullDevice
    guard (try? process.run()) != nil else { return [] }
    let printed = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
    process.waitUntilExit()
    // The emulator may print warnings too, and those have spaces.
    return printed.split(separator: "\n").map(String.init).filter { !$0.contains(" ") }
  }

  /// Starts an emulator, and returns its process. Without a port of its own for the screen it may not offer it.
  static func start(_ name: String) -> pid_t? {
    let log = (ProcessInfo.processInfo.environment["DROIDSTREAM_CACHE"] ?? NSTemporaryDirectory()) + "/emulator-\(name).log"
    return launchApart(["-u", "XDG_RUNTIME_DIR", "emulator", "-avd", name] + marks + ["\(freePort())", "-grpc-use-token"], log: log)
  }

  /// How start hides it. Android Studio hides emulators too, but lets them pick the port.
  private static let marks = ["-qt-hide-window", "-grpc"]

  /// Turns an emulator off if start started it and no mirror shows it any more, as nobody would see that it is on.
  /// Returns whether it did.
  @discardableResult
  static func leave(_ serial: String) -> Bool {
    let command = EmulatorScreen.details(of: serial)["cmdline"] ?? ""
    guard marks.allSatisfy({ command.contains("\"\($0)\"") }), !Mirrors.serials().contains(serial) else { return false }
    // This mirror may be gone before adb is done.
    return launchApart(["adb", "-s", serial, "emu", "kill"], log: "/dev/null") != nil
  }

  /// Runs a command that this mirror doesn't take along when it ends.
  private static func launchApart(_ arguments: [String], log: String) -> pid_t? {
    var actions: posix_spawn_file_actions_t?
    posix_spawn_file_actions_init(&actions)
    posix_spawn_file_actions_addopen(&actions, STDIN_FILENO, "/dev/null", O_RDONLY, 0)
    posix_spawn_file_actions_addopen(&actions, STDOUT_FILENO, log, O_WRONLY | O_CREAT | O_TRUNC, 0o600)
    posix_spawn_file_actions_adddup2(&actions, STDOUT_FILENO, STDERR_FILENO)
    var attributes: posix_spawnattr_t?
    posix_spawnattr_init(&attributes)
    // A session of its own, so that closing the pane doesn't end it. And the signals this mirror ignores work there.
    posix_spawnattr_setflags(&attributes, Int16(POSIX_SPAWN_SETSID | POSIX_SPAWN_SETSIGDEF | POSIX_SPAWN_CLOEXEC_DEFAULT))
    var signals = sigset_t()
    sigfillset(&signals)
    posix_spawnattr_setsigdefault(&attributes, &signals)
    defer {
      posix_spawn_file_actions_destroy(&actions)
      posix_spawnattr_destroy(&attributes)
    }
    var words = (["env"] + arguments).map { strdup($0) } + [nil]
    defer { words.forEach { free($0) } }
    var process: pid_t = 0
    return posix_spawn(&process, "/usr/bin/env", &actions, &attributes, &words, environ) == 0 ? process : nil
  }

  private static func freePort() -> UInt16 {
    let descriptor = socket(AF_INET, SOCK_STREAM, 0)
    defer { close(descriptor) }
    var address = sockaddr_in()
    address.sin_family = sa_family_t(AF_INET)
    address.sin_addr = in_addr(s_addr: in_addr_t(bigEndian: INADDR_LOOPBACK))
    var size = socklen_t(MemoryLayout.size(ofValue: address))
    withUnsafeMutableBytes(of: &address) {
      let address = $0.assumingMemoryBound(to: sockaddr.self).baseAddress!
      _ = bind(descriptor, address, size)
      _ = getsockname(descriptor, address, &size)
    }
    return in_port_t(bigEndian: address.sin_port)
  }
}
