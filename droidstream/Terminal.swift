import Foundation

/// The terminal this runs in.
final class Terminal {
  struct Size: Equatable {
    let columns: Int, rows: Int
    /// One character cell, in the unit the terminal reports. For Rex and Ghostty that is points, not Retina pixels.
    let cell: CGSize
  }

  private var original = termios()

  var size: Size? {
    var window = winsize()
    guard ioctl(STDOUT_FILENO, TIOCGWINSZ, &window) == 0, window.ws_col > 0, window.ws_row > 0 else { return nil }
    let isKnown = window.ws_xpixel > 0 && window.ws_ypixel > 0
    return Size(
      columns: Int(window.ws_col), rows: Int(window.ws_row),
      cell: isKnown
        ? CGSize(width: Double(window.ws_xpixel) / Double(window.ws_col), height: Double(window.ws_ypixel) / Double(window.ws_row))
        : CGSize(width: 8, height: 16))
  }

  /// Takes over the whole terminal: a screen of its own, no cursor, keys one by one, and the mouse.
  /// The mouse comes in pixels if the terminal knows how, and the question at the end tells whether it does.
  func takeOver() {
    tcgetattr(STDIN_FILENO, &original)
    var raw = original
    cfmakeraw(&raw)
    tcsetattr(STDIN_FILENO, TCSANOW, &raw)
    let modes = [1049, 1002, 1006, 1016].map { "\u{1B}[?\($0)h" }.joined()
    write(modes + "\u{1B}[?25l\u{1B}]0;droidstream\u{7}\u{1B}[?1016$p")
  }

  /// Names the pane. The sidebar shows this name next to the agents in the same tab.
  func setTitle(_ title: String) { write("\u{1B}]0;\(title.filter { !$0.unicodeScalars.contains { $0.value < 32 } })\u{7}") }

  func giveBack() {
    let modes = [1016, 1006, 1002, 1049].map { "\u{1B}[?\($0)l" }.joined()
    write(Painter.removeAll + "\u{1B}[?25h" + modes)
    tcsetattr(STDIN_FILENO, TCSANOW, &original)
  }

  func write(_ text: String) {
    var text = text
    text.withUTF8 { bytes in
      var done = 0
      while done < bytes.count {
        let written = Darwin.write(STDOUT_FILENO, bytes.baseAddress! + done, bytes.count - done)
        if written > 0 { done += written } else if errno != EINTR, errno != EAGAIN { return }
      }
    }
  }

  /// Moves the cursor to a cell, from 0.
  static func move(_ column: Int, _ row: Int) -> String { "\u{1B}[\(row + 1);\(column + 1)H" }
  /// Shows what is in between all at once.
  static func together(_ text: String) -> String { "\u{1B}[?2026h\(text)\u{1B}[?2026l" }
}

enum Input: Equatable {
  enum Mouse { case press, drag, lift, wheelUp, wheelDown }

  case key(Character), up, down, enter, escape
  case mouse(Mouse, x: Int, y: Int)
  /// The terminal answered that it read a picture, or that it couldn't.
  case pictureRead
  case mouseIsInPixels(Bool)
}

/// Makes keys, mouse events and answers out of what the terminal sends, byte by byte.
struct InputReader {
  private enum State { case plain, escape, function, control(String), text, textEscape }
  private var state = State.plain

  /// An Esc came that may be the key, or the start of something longer.
  var isUndecided: Bool { if case .escape = state { true } else { false } }

  /// Nothing followed the Esc in time, so it was the key.
  mutating func decide() -> Input? {
    guard isUndecided else { return nil }
    state = .plain
    return .escape
  }

  mutating func read(_ byte: UInt8) -> Input? {
    let character = Character(UnicodeScalar(byte))
    let before = state
    state = .plain
    switch before {
    case .plain:
      if character == "\u{1B}" { state = .escape } else { return character == "\r" ? .enter : .key(character) }
    case .escape:
      switch character {
      case "[": state = .control("")
      case "O": state = .function
      case "_": state = .text
      default: break
      }
    case .function:
      return control("", character)
    case .control(let parameters):
      if ("@"..."~").contains(character) { return control(parameters, character) }
      state = .control(parameters + String(character))
    case .text:
      state = character == "\u{1B}" ? .textEscape : .text
    case .textEscape:
      return .pictureRead
    }
    return nil
  }

  private func control(_ parameters: String, _ final: Character) -> Input? {
    switch final {
    case "A": return .up
    case "B": return .down
    // 1 is on and 2 is off. Anything else is a terminal that doesn't know pixels.
    case "y" where parameters.hasPrefix("?1016;"): return .mouseIsInPixels(parameters.hasPrefix("?1016;1"))
    case "M", "m":
      let numbers = parameters.drop { $0 == "<" }.split(separator: ";").compactMap { Int($0) }
      let kinds: [Int: Input.Mouse] = [0: .press, 32: .drag, 64: .wheelUp, 65: .wheelDown]
      guard numbers.count == 3, let kind = kinds[numbers[0]] else { return nil }
      return .mouse(final == "m" ? .lift : kind, x: numbers[1], y: numbers[2])
    default: return nil
    }
  }
}
