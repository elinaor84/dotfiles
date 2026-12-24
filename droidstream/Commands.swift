import Foundation

/// What the words under the picture do. Each also has a key, with Control, as the plain keys go to the device.
enum Command: Character, CaseIterable {
  case back = "b", home = "h", apps = "r", turn = "t", quieter = "d", louder = "u", power = "p"
  case settings = "e", devices = "s", off = "x", quit = "q"

  var word: String {
    switch self {
    case .back: "back"
    case .home: "home"
    case .apps: "apps"
    case .turn: "turn"
    case .quieter: "vol-"
    case .louder: "vol+"
    case .power: "power"
    case .settings: "settings"
    case .devices: "devices"
    case .off: "off"
    case .quit: "quit"
    }
  }

  /// The device's own button for this.
  var button: Message.Button? {
    switch self {
    case .back: .back
    case .home: .home
    case .apps: .recents
    case .quieter: .volumeDown
    case .louder: .volumeUp
    case .power: .power
    default: nil
    }
  }
}

/// The rows of words under the picture.
struct Bar: Equatable {
  struct Item: Equatable {
    let command: Command
    let word: String
    var column: Int
  }

  let rows: [[Item]]

  init(_ words: [(Command, String)], columns: Int) {
    var rows: [[Item]] = [], row: [Item] = [], width = 0
    func finish() {
      let left = max(0, (columns - width) / 2)
      rows.append(row.map { Item(command: $0.command, word: $0.word, column: $0.column + left) })
      (row, width) = ([], 0)
    }
    for (command, word) in words {
      if width > 0, width + 2 + word.count > columns { finish() }
      let column = width == 0 ? 0 : width + 2
      row.append(Item(command: command, word: word, column: column))
      width = column + word.count
    }
    if !row.isEmpty { finish() }
    self.rows = rows
  }

  func command(row: Int, column: Int) -> Command? {
    guard rows.indices.contains(row) else { return nil }
    return rows[row].first { ($0.column - 1...$0.column + $0.word.count).contains(column) }?.command
  }

  func text(from top: Int) -> String {
    rows.enumerated().map { index, row in
      Terminal.move(0, top + index) + "\u{1B}[2K\u{1B}[2m" + row.map { Terminal.move($0.column, top + index) + $0.word }.joined() + "\u{1B}[m"
    }.joined()
  }
}
