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

  /// Takes over the whole terminal: a screen of its own, no cursor, keys one by one, the mouse, and what is
  /// pasted marked as such.
  /// The mouse comes in pixels if the terminal knows how, and the question at the end tells whether it does.
  func takeOver() {
    tcgetattr(STDIN_FILENO, &original)
    var raw = original
    cfmakeraw(&raw)
    tcsetattr(STDIN_FILENO, TCSANOW, &raw)
    let modes = [1049, 1002, 1006, 1016, 2004].map { "\u{1B}[?\($0)h" }.joined()
    write(modes + "\u{1B}[?25l\u{1B}]0;droidstream\u{7}\u{1B}[?1016$p")
  }

  /// Names the pane. The sidebar shows this name next to the agents in the same tab.
  func setTitle(_ title: String) { write("\u{1B}]0;\(title.filter { !$0.unicodeScalars.contains { $0.value < 32 } })\u{7}") }

  func giveBack() {
    let modes = [2004, 1016, 1006, 1002, 1049].map { "\u{1B}[?\($0)l" }.joined()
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

  case text(String), pasted(String), control(Character)
  case up, down, left, right, enter, tab, backspace, delete, escape
  case mouse(Mouse, x: Int, y: Int)
  /// The terminal answered that it read a picture, or that it couldn't.
  case pictureRead
  case mouseIsInPixels(Bool)
}

/// Makes keys, mouse events and answers out of what the terminal sends, byte by byte.
struct InputReader {
  private enum State { case plain, escape, function, control(String), text, textEscape }
  private var state = State.plain
  /// The bytes of a character that takes several.
  private var character: [UInt8] = []
  /// What was pasted so far, until the end of it.
  private var pasted: [UInt8]?
  private static let pasteEnd = Array("\u{1B}[201~".utf8)

  /// An Esc came that may be the key, or the start of something longer.
  var isUndecided: Bool { if case .escape = state { true } else { false } }

  /// Nothing followed the Esc in time, so it was the key.
  mutating func decide() -> Input? {
    guard isUndecided else { return nil }
    state = .plain
    return .escape
  }

  mutating func read(_ byte: UInt8) -> Input? {
    if pasted != nil {
      pasted!.append(byte)
      guard byte == 0x7E, pasted!.suffix(Self.pasteEnd.count).elementsEqual(Self.pasteEnd) else { return nil }
      defer { pasted = nil }
      return .pasted(String(decoding: pasted!.dropLast(Self.pasteEnd.count), as: UTF8.self))
    }
    let character = Character(UnicodeScalar(byte))
    let before = state
    state = .plain
    switch before {
    case .plain:
      return plain(byte)
    case .escape:
      switch character {
      case "[": state = .control("")
      case "O": state = .function
      case "_": state = .text
      case "\u{1B}":
        // The key, and right after it the start of something else, such as the answer to a picture.
        state = .escape
        return .escape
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

  private mutating func plain(_ byte: UInt8) -> Input? {
    switch byte {
    case 0x1B: state = .escape
    case 0x0D, 0x0A: return .enter
    case 0x09: return .tab
    case 0x7F: return .backspace
    case 0..<0x20: return .control(Character(UnicodeScalar(byte | 0x60)))
    case 0x20..<0x7F: return .text(String(UnicodeScalar(byte)))
    default:
      character = byte < 0xC0 ? character + [byte] : [byte]
      let length = character[0] >= 0xF0 ? 4 : character[0] >= 0xE0 ? 3 : 2
      guard character.count == length else { return nil }
      defer { character = [] }
      return .text(String(decoding: character, as: UTF8.self))
    }
    return nil
  }

  private mutating func control(_ parameters: String, _ final: Character) -> Input? {
    switch final {
    case "A": return .up
    case "B": return .down
    case "C": return .right
    case "D": return .left
    case "~" where parameters == "3": return .delete
    case "~" where parameters == "200": pasted = []
    // 1 is on and 2 is off. Anything else is a terminal that doesn't know pixels.
    case "y" where parameters.hasPrefix("?1016;"): return .mouseIsInPixels(parameters.hasPrefix("?1016;1"))
    case "M", "m":
      let numbers = parameters.drop { $0 == "<" }.split(separator: ";").compactMap { Int($0) }
      let kinds: [Int: Input.Mouse] = [0: .press, 32: .drag, 64: .wheelUp, 65: .wheelDown]
      guard numbers.count == 3, let kind = kinds[numbers[0]] else { return nil }
      return .mouse(final == "m" ? .lift : kind, x: numbers[1], y: numbers[2])
    default: break
    }
    return nil
  }
}
