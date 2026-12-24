import Foundation

let usage = """
  usage: droidstream [--fps] [name or serial]
         droidstream --list

  Shows the screen of an Android phone or emulator in a terminal that knows kitty's graphics.
  Click to tap, drag to swipe, and scroll with the wheel.

    h  Home      b  Back      r  Recent apps
    s  another device         q  quit

  --fps   says on quitting how many pictures a second there were
  --list  prints the connected devices: serial, tab, name, tab, and "open" if a mirror shows it
  """

/// Everything here runs on the main queue. Only a Connection has a thread of its own.
final class App {
  private let terminal = Terminal()
  private lazy var painter = Painter(terminal)
  private var reader = InputReader()
  private var isMouseInPixels = false

  /// The name or serial of the device to show. Without one, the first will do.
  private var wanted: String?
  private var devices: [Device] = []
  private var connection: Connection?
  private var picture: Picture?
  private var message: String? = "Looking for a device…"
  private var list: DeviceList?
  private var finger: CGPoint?
  private let started = Date()
  private var sources: [DispatchSourceProtocol] = []

  init(wanted: String?) { self.wanted = wanted }

  func start() {
    terminal.takeOver()
    let input = DispatchSource.makeReadSource(fileDescriptor: STDIN_FILENO, queue: .main)
    input.setEventHandler { [self] in readInput() }
    sources = [input]
    signal(SIGPIPE, SIG_IGN)
    for number in [SIGWINCH, SIGINT, SIGTERM, SIGHUP] {
      signal(number, SIG_IGN)
      let source = DispatchSource.makeSignalSource(signal: number, queue: .main)
      source.setEventHandler { [self] in if number == SIGWINCH { redraw() } else { quit() } }
      sources.append(source)
    }
    for source in sources { source.resume() }
    redraw()
    findDevice()
  }

  func quit(showingRate: Bool = false) -> Never {
    Mirrors.forget()
    // A closed pane never reads what is still on its way there, and everything below would wait for it.
    DispatchQueue.global().asyncAfter(deadline: .now() + 2) {
      tcflush(STDOUT_FILENO, TCOFLUSH)
      _exit(0)
    }
    painter.finish()
    terminal.giveBack()
    connection?.stop()
    connection?.waitForEnd()
    if showingRate {
      print(String(format: "%d pictures, %.1f a second", painter.count, Double(painter.count) / Date().timeIntervalSince(started)))
    }
    fflush(stdout)
    tcdrain(STDOUT_FILENO)
    exit(0)
  }

  // MARK: Devices

  private func refreshDevices(then use: @escaping () -> Void) {
    let known = devices
    DispatchQueue.global().async {
      let found = Device.connected(known: known)
      DispatchQueue.main.async {
        self.devices = found
        use()
      }
    }
  }

  private func findDevice() {
    refreshDevices { [self] in
      guard connection == nil else { return }
      if let device = devices.first(where: { wanted == nil || $0.serial == wanted || $0.name == wanted }) {
        return connect(to: device)
      }
      say(wanted == nil ? "No device is connected. q quits." : "\(wanted!) isn't connected. s picks another, q quits.")
      DispatchQueue.main.asyncAfter(deadline: .now() + 2) { self.findDevice() }
    }
  }

  private func connect(to device: Device) {
    lift()
    connection?.stop()
    wanted = device.serial
    picture = nil
    painter.caption = device.caption
    terminal.setTitle(device.caption)
    Mirrors.note(device.serial)
    say("Connecting to \(device.caption)…")
    let new = Connection(device)
    new.onPicture = { [self] in showNewest() }
    new.onEnd = { [self] problem in
      connection = nil
      finger = nil
      if let problem { say("\(device.name): \(problem). s picks another, q quits.") }
      DispatchQueue.main.asyncAfter(deadline: .now() + (problem == nil ? 0.5 : 2)) { self.findDevice() }
    }
    connection = new
    new.start()
  }

  // MARK: Drawing

  private func say(_ text: String) {
    message = text
    if list == nil { redraw() }
  }

  private func redraw() {
    guard let size = terminal.size else { return }
    if list != nil {
      painter.write(list!.lines(in: size))
    } else if let message {
      let text = message.prefix(size.columns)
      painter.write(Terminal.move((size.columns - text.count) / 2, size.rows / 2) + text)
    } else if let picture, !painter.isBusy {
      draw(picture)
    }
  }

  private func showNewest() {
    guard list == nil, !painter.isBusy, let new = connection?.pictures.take() else { return }
    message = nil
    picture = new
    draw(new)
  }

  private func draw(_ picture: Picture) {
    autoreleasepool { painter.draw(picture.image) }
    // The terminal says when it has read this one. If it doesn't, send another.
    let drawn = painter.count
    DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [self] in
      guard painter.isBusy, painter.count == drawn else { return }
      painter.giveUp()
      redraw()
    }
    if !painter.isBusy { DispatchQueue.main.async { self.showNewest() } }
  }

  private func pictureWasRead() {
    painter.finish()
    // The terminal may have changed its size in the meantime.
    if message == nil, list == nil, let picture, let size = terminal.size,
      Placement(CGSize(width: picture.image.width, height: picture.image.height), in: size) != painter.placement {
      draw(picture)
    }
    showNewest()
  }

  // MARK: Keys and mouse

  private func readInput() {
    var buffer = [UInt8](repeating: 0, count: 4096)
    let count = read(STDIN_FILENO, &buffer, buffer.count)
    guard count > 0 else { quit() }
    for byte in buffer[..<count] { reader.read(byte).map(handle) }
    guard reader.isUndecided else { return }
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [self] in reader.decide().map(handle) }
  }

  private func handle(_ input: Input) {
    switch input {
    case .pictureRead: pictureWasRead()
    case .mouseIsInPixels(let isTrue): isMouseInPixels = isTrue
    case .key("q"), .key("\u{3}"): quit(showingRate: showsRate)
    case .mouse(let kind, let x, let y):
      if let cell = cell(x, y) { list == nil ? touch(kind, at: cell) : clickList(kind, at: cell) }
    case .key("h"): press(.home)
    case .key("b"): press(.back)
    case .key("r"): press(.recents)
    case .key("s") where list == nil: openList()
    case .down, .key("j"), .key("s"): mark(next: 1)
    case .up, .key("k"): mark(next: -1)
    case .enter: choose(list?.choice)
    case .escape: closeList()
    case .key(let key):
      if let number = key.wholeNumberValue, let list, list.devices.indices.contains(number - 1) { choose(list.devices[number - 1]) }
    }
  }

  /// Where the mouse is, in cells with a fraction.
  private func cell(_ x: Int, _ y: Int) -> CGPoint? {
    guard isMouseInPixels, let size = terminal.size else { return CGPoint(x: Double(x) - 0.5, y: Double(y) - 0.5) }
    return CGPoint(x: Double(x) / size.cell.width, y: Double(y) / size.cell.height)
  }

  private func touch(_ kind: Input.Mouse, at cell: CGPoint) {
    guard message == nil, let picture, let placement = painter.placement else { return }
    let point = placement.inPicture(cell)
    // Half a cell is little enough to mean the edge, where many swipes begin.
    let margin = CGSize(width: 1 / Double(placement.columns), height: 0.5 / Double(placement.rows))
    let isInside = CGRect(x: 0, y: 0, width: 1, height: 1).insetBy(dx: -margin.width, dy: -margin.height).contains(point)
    switch kind {
    case .press where isInside && finger == nil:
      finger = point
      connection?.send(Message.touch(.down, at: point, on: picture))
    case .drag where finger != nil:
      finger = point
      connection?.send(Message.touch(.move, at: point, on: picture))
    case .lift:
      if finger != nil { finger = point }
      lift()
    case .wheelUp where isInside, .wheelDown where isInside:
      connection?.send(Message.scroll(up: kind == .wheelUp, at: point, on: picture))
    default: break
    }
  }

  private func lift() {
    guard let point = finger, let picture else { return }
    finger = nil
    connection?.send(Message.touch(.up, at: point, on: picture))
  }

  private func press(_ button: Message.Button) {
    if list == nil { connection?.send(Message.press(button)) }
  }

  // MARK: The list of devices

  private func openList() {
    lift()
    list = DeviceList(devices, current: connection?.device.serial)
    redraw()
    updateList()
  }

  private func updateList() {
    refreshDevices { [self] in
      guard list != nil else { return }
      list?.replace(with: devices)
      redraw()
      DispatchQueue.main.asyncAfter(deadline: .now() + 1) { self.updateList() }
    }
  }

  private func mark(next step: Int) {
    guard list != nil else { return }
    list?.mark(next: step)
    redraw()
  }

  private func clickList(_ kind: Input.Mouse, at cell: CGPoint) {
    if kind == .press { choose(list?.device(atRow: Int(cell.y))) }
  }

  private func choose(_ device: Device?) {
    guard let device else { return }
    list = nil
    if device.serial == connection?.device.serial { redraw() } else { connect(to: device) }
  }

  private func closeList() {
    guard list != nil else { return }
    list = nil
    redraw()
  }
}

var arguments = CommandLine.arguments.dropFirst()
let showsRate = arguments.contains("--fps")
arguments.removeAll { $0 == "--fps" }
if arguments == ["--list"] {
  let open = Mirrors.serials()
  for device in Device.connected() { print("\(device.serial)\t\(device.name)\t\(open.contains(device.serial) ? "open" : "")") }
  exit(0)
}
guard arguments.count < 2, arguments.first?.hasPrefix("-") != true, isatty(STDIN_FILENO) == 1, isatty(STDOUT_FILENO) == 1 else {
  print(usage)
  exit(arguments == ["--help"] || arguments == ["-h"] ? 0 : 1)
}
let app = App(wanted: arguments.first)
app.start()
dispatchMain()
