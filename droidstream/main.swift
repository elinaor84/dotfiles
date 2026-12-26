import Foundation

let usage = """
  usage: droidstream [--fps] [name or serial]
         droidstream --list

  Shows the screen of an Android phone or emulator in a terminal that knows kitty's graphics.
  Click to tap, drag to swipe, scroll with the wheel, and type. Esc is Back.
  The words under the picture have keys too, with Control:

    ^B back      ^H home      ^R recent apps
    ^T turn      ^D quieter   ^U louder        ^P power
    ^S devices   ^Q quit
    ^E settings  ^X off       for an emulator

  --fps   says on quitting how smooth it was
  --list  prints the devices: serial, tab, name, tab, and "open" if a mirror shows it, or "off"
          for an emulator that is off, whose serial starts it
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
  /// The emulator that this mirror started, until it is there. After the date it won't come any more.
  private var starting: (name: String, process: pid_t, until: Date)?
  private var turnedPhone: TurnedPhone?
  private let pane = RexPane()
  /// Since when the tab is closed. Undoing that brings the mirror back.
  private var awaySince: Date?
  /// Off was asked for once. The second time does it.
  private var isTurningOff = false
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
    pane?.watch { [self] isInTab in isInTab ? comeBack() : goAway() }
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
    putPhoneBack()
    stopStarting()
    connection?.stop()
    if let wanted { AVD.leave(wanted) }
    connection?.waitForEnd()
    if showingRate {
      print(painter.times.summary)
    }
    fflush(stdout)
    tcdrain(STDOUT_FILENO)
    exit(0)
  }

  // MARK: Devices

  private func refreshDevices(then use: @escaping () -> Void) {
    let known = devices
    DispatchQueue.global().async {
      let found = Device.all(known: known)
      DispatchQueue.main.async {
        self.devices = found
        use()
      }
    }
  }

  private func findDevice() {
    refreshDevices { [self] in
      guard connection == nil, awaySince == nil else { return }
      if let starting { return awaitStart(of: starting.name, until: starting.until) }
      let device = devices.first { wanted == nil ? !$0.isOff : $0.serial == wanted || $0.name == wanted }
      if let device { return connect(to: device) }
      say(wanted == nil ? "No device is connected. ^S lists them, ^Q quits." : "\(wanted!) isn't connected. ^S picks another, ^Q quits.")
      DispatchQueue.main.asyncAfter(deadline: .now() + 2) { self.findDevice() }
    }
  }

  /// adb knows an emulator long before Android is up in it.
  private func awaitStart(of name: String, until: Date) {
    func isUp(_ device: Device) -> Bool { ADB(serial: device.serial)("shell", "getprop", "sys.boot_completed") == "1" }
    let device = devices.first { $0.name == name && !$0.isOff }
    DispatchQueue.global().async {
      let isUp = device.map(isUp) ?? false
      DispatchQueue.main.asyncAfter(deadline: .now() + (isUp ? 0 : 0.5)) { [self] in
        // Someone may have picked another device in the meantime.
        guard starting?.name == name, connection == nil else { return }
        if isUp, let device {
          starting = nil
          connect(to: device)
        } else if Date() > until {
          stopStarting()
          wanted = nil
          say("\(name) didn't start. ~/.cache/droidstream/emulator-\(name).log may say why.")
        } else {
          findDevice()
        }
      }
    }
  }

  private func goAway() {
    guard awaySince == nil else { return }
    awaySince = Date()
    list = nil
    lift()
    putPhoneBack()
    // An emulator may get another serial the next time, but keeps its name.
    let name = starting?.name ?? connection?.device.name
    stopStarting()
    connection?.stop()
    connection = nil
    Mirrors.forget()
    if let wanted, AVD.leave(wanted) || wanted.hasPrefix("avd:") { self.wanted = name ?? wanted }
    say("Closed")
  }

  private func comeBack() {
    guard let since = awaySince else { return }
    awaySince = nil
    say("One moment…")
    // An emulator that is still turning off can't be used or started.
    DispatchQueue.main.asyncAfter(deadline: .now() + max(0, 10 + since.timeIntervalSinceNow)) { self.findDevice() }
  }

  /// Gives up on an emulator that nobody waits for any more.
  private func stopStarting() {
    if let starting { kill(starting.process, SIGTERM) }
    starting = nil
  }

  private func connect(to device: Device) {
    lift()
    let before = wanted
    putPhoneBack()
    stopStarting()
    connection?.stop()
    connection = nil
    isTurningOff = false
    wanted = device.serial
    picture = nil
    painter.caption = device.caption
    terminal.setTitle(device.caption)
    Mirrors.note(device.serial)
    if let before, before != device.serial { AVD.leave(before) }
    if device.isOff {
      say("Starting \(device.name)…")
      if let process = AVD.start(device.name) {
        starting = (device.name, process, Date(timeIntervalSinceNow: 180))
        findDevice()
      } else {
        say("The Android emulator can't be started.")
      }
      return
    }
    painter.words = words(for: device)
    say("Connecting to \(device.caption)…")
    let new = Connection(device)
    new.onPicture = { [self] in showNewest() }
    new.onEnd = { [self] problem in
      connection = nil
      finger = nil
      if let problem { say("\(device.name): \(problem). ^S picks another, ^Q quits.") }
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
      guard painter.isWaiting, painter.count == drawn else { return }
      painter.giveUp()
      redraw()
    }
    if !painter.isBusy { DispatchQueue.main.async { self.showNewest() } }
  }

  private func pictureWasRead() {
    painter.wasRead()
    // The terminal may have changed its size in the meantime.
    if message == nil, list == nil, let picture, let size = terminal.size,
      painter.placement(of: picture.image, in: size) != painter.placement {
      draw(picture)
    }
    showNewest()
  }

  // MARK: Keys and mouse

  private func readInput() {
    var buffer = [UInt8](repeating: 0, count: 4096)
    let count = read(STDIN_FILENO, &buffer, buffer.count)
    guard count > 0 else { quit() }
    // What comes at once is sent at once, as a message for every letter would be slow.
    var text = ""
    func type() {
      if !text.isEmpty { handle(.text(text)) }
      text = ""
    }
    for byte in buffer[..<count] {
      guard let input = reader.read(byte) else { continue }
      if case .text(let more) = input, list == nil { text += more } else {
        type()
        handle(input)
      }
    }
    type()
    guard reader.isUndecided else { return }
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [self] in reader.decide().map(handle) }
  }

  private func handle(_ input: Input) {
    switch input {
    case .pictureRead: pictureWasRead()
    case .mouseIsInPixels(let isTrue): isMouseInPixels = isTrue
    case .mouse(let kind, let x, let y):
      if let cell = cell(x, y) { list == nil ? touch(kind, at: cell) : clickList(kind, at: cell) }
    case .control("c"): quit(showingRate: showsRate)
    case .control(let key):
      if let command = Command(rawValue: key) { run(command) }
    case .down where list != nil: mark(next: 1)
    case .up where list != nil: mark(next: -1)
    case .enter where list != nil: choose(list?.choice)
    case .escape where list != nil: closeList()
    case .text(let key) where list != nil:
      if let number = Int(key), let list, list.devices.indices.contains(number - 1) { choose(list.devices[number - 1]) }
    case .text(let text): connection?.send(Message.type(text, pasted: false))
    case .pasted(let text): if list == nil { connection?.send(Message.type(text, pasted: true)) }
    case .up: press(.up)
    case .down: press(.down)
    case .left: press(.left)
    case .right: press(.right)
    case .enter: press(.enter)
    case .tab: press(.tab)
    case .backspace: press(.backspace)
    case .delete: press(.delete)
    case .escape: press(.back)
    }
  }

  // MARK: Commands

  private func words(for device: Device) -> [(Command, String)] {
    Command.allCases.compactMap { command in
      switch command {
      case .settings where !device.isEmulator, .off where !device.isEmulator, .quit: nil
      case .off where isTurningOff: (command, "really off?")
      default: (command, command.word)
      }
    }
  }

  private func run(_ command: Command) {
    switch command {
    case .quit: quit(showingRate: showsRate)
    case .devices: return list == nil ? openList() : closeList()
    default: break
    }
    guard list == nil, let connection else { return }
    let device = connection.device
    if let button = command.button { return press(button) }
    switch command {
    case .turn where device.isEmulator:
      DispatchQueue.global().async { _ = ADB(serial: device.serial)("emu", "rotate") }
    case .turn:
      if turnedPhone == nil { turnedPhone = TurnedPhone(device.serial) } else { putPhoneBack() }
    case .settings where device.isEmulator:
      DispatchQueue.global().async { _ = EmulatorScreen.showSettings(of: device.serial) }
    case .off where device.isEmulator: turnOff(device)
    default: break
    }
  }

  private func putPhoneBack() {
    turnedPhone?.putBack()
    turnedPhone = nil
  }

  private func turnOff(_ device: Device) {
    if isTurningOff {
      say("Turning \(device.name) off…")
      _ = ADB(serial: device.serial)("emu", "kill")
      quit()
    }
    askTurningOff(true, device)
    DispatchQueue.main.asyncAfter(deadline: .now() + 3) { self.askTurningOff(false, device) }
  }

  private func askTurningOff(_ isAsking: Bool, _ device: Device) {
    guard isTurningOff != isAsking, connection?.device.serial == device.serial else { return }
    isTurningOff = isAsking
    painter.words = words(for: device)
    if list == nil, message == nil, !painter.redrawBar() { redraw() }
  }

  /// Where the mouse is, in cells with a fraction.
  private func cell(_ x: Int, _ y: Int) -> CGPoint? {
    guard isMouseInPixels, let size = terminal.size else { return CGPoint(x: Double(x) - 0.5, y: Double(y) - 0.5) }
    return CGPoint(x: Double(x) / size.cell.width, y: Double(y) / size.cell.height)
  }

  private func touch(_ kind: Input.Mouse, at cell: CGPoint) {
    guard message == nil, let picture, let placement = painter.placement else { return }
    if kind == .press, let command = painter.command(at: cell) { return run(command) }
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
  for device in Device.all() {
    print("\(device.serial)\t\(device.name)\t\(open.contains(device.serial) ? "open" : device.isOff ? "off" : "")")
  }
  exit(0)
}
guard arguments.count < 2, arguments.first?.hasPrefix("-") != true, isatty(STDIN_FILENO) == 1, isatty(STDOUT_FILENO) == 1 else {
  print(usage)
  exit(arguments == ["--help"] || arguments == ["-h"] ? 0 : 1)
}
let app = App(wanted: arguments.first)
app.start()
dispatchMain()
