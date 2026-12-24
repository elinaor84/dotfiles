import CoreGraphics
import Foundation

/// Where a picture goes: a block of whole cells in the middle of the terminal, with a row above it for the caption
/// and some below for the bar, and the picture's place inside it.
struct Placement: Equatable {
  /// The block, in cells from 0.
  let left: Int, top: Int, columns: Int, rows: Int
  /// How many pixels are drawn for one cell.
  let cellWidth: Int, cellHeight: Int
  /// The picture inside the block, in those pixels.
  let picture: CGRect

  var width: Int { columns * cellWidth }
  var height: Int { rows * cellHeight }

  init(_ size: CGSize, in terminal: Terminal.Size, below: Int) {
    let cell = terminal.cell
    let room = max(1, terminal.rows - 1 - below)
    let zoom = min(Double(terminal.columns) * cell.width / size.width, Double(room) * cell.height / size.height)
    // A Retina screen shows twice the detail, if the picture has it.
    let density = zoom < 0.8 ? 2.0 : 1.0
    cellWidth = max(1, Int((cell.width * density).rounded()))
    cellHeight = max(1, Int((cell.height * density).rounded()))
    let across = size.width * zoom / cell.width, down = size.height * zoom / cell.height
    columns = min(terminal.columns, Int(across.rounded(.up)))
    rows = min(room, Int(down.rounded(.up)))
    left = (terminal.columns - columns) / 2
    top = min(1, terminal.rows - 1) + (room - rows) / 2
    let drawn = CGSize(width: Int(across * Double(cellWidth)), height: Int(down * Double(cellHeight)))
    picture = CGRect(
      x: (columns * cellWidth - Int(drawn.width)) / 2, y: (rows * cellHeight - Int(drawn.height)) / 2,
      width: Int(drawn.width), height: Int(drawn.height))
  }

  /// A place in the terminal, in cells, as a place in the picture: 0 to 1 from its left and its top.
  func inPicture(_ cell: CGPoint) -> CGPoint {
    CGPoint(
      x: ((cell.x - Double(left)) * Double(cellWidth) - picture.minX) / picture.width,
      y: ((cell.y - Double(top)) * Double(cellHeight) - picture.minY) / picture.height)
  }
}

/// How smooth it was, for --fps.
struct Times {
  var pictures: [Date] = []
  var answers: [TimeInterval] = []

  /// Pauses above a quarter of a second are a still screen, not a slow one.
  var summary: String {
    let gaps = zip(pictures, pictures.dropFirst()).map { $1.timeIntervalSince($0) }.filter { $0 < 0.25 }.sorted()
    guard !gaps.isEmpty, !answers.isEmpty else { return "Nothing moved." }
    let answers = answers.sorted()
    func part(_ share: Double, of times: [TimeInterval]) -> Double { 1000 * times[Int(share * Double(times.count - 1))] }
    return String(
      format: "%d pictures. While it moved: %.0f a second, 9 of 10 within %.0f ms, the slowest %.0f ms. Read in %.0f ms, 9 of 10 in %.0f ms.",
      pictures.count, Double(gaps.count) / gaps.reduce(0, +), part(0.9, of: gaps), part(1, of: gaps), part(0.5, of: answers), part(0.9, of: answers))
  }
}

/// Draws pictures with kitty's graphics protocol. The picture is cut into bands, and only the bands that changed
/// are sent, through shared memory.
final class Painter {
  static let removeAll = "\u{1B}_Ga=d,d=A,q=2\u{1B}\\"

  private let terminal: Terminal
  /// The line above the picture.
  var caption = ""
  /// The words below the picture, and which command each stands for.
  var words: [(Command, String)] = []
  private var bar = Bar([], columns: 0)
  private(set) var placement: Placement?
  private var canvas: CGContext?
  private var shown: CGContext?
  private var isIncomplete = false
  /// The number of the image that each band shows. Every new image gets the next number.
  private var images: [Int: Int] = [:]
  private var lastImage = 0
  /// The pictures on their way, oldest first: the shared memory of each, and when it was sent.
  private var unread: [(names: [String], sent: Date)] = []
  private(set) var count = 0
  private(set) var times = Times()
  /// While the terminal reads one picture the next is on its way. Otherwise the wait for each answer would cost pictures.
  private static let mostUnread = 2

  init(_ terminal: Terminal) { self.terminal = terminal }

  /// Whether the terminal has enough to read for now.
  var isBusy: Bool { unread.count >= Self.mostUnread }
  var isWaiting: Bool { !unread.isEmpty }

  /// The terminal has read the oldest picture.
  func wasRead() {
    guard !unread.isEmpty else { return }
    let read = unread.removeFirst()
    times.answers.append(Date().timeIntervalSince(read.sent))
    remove(read.names)
  }

  func finish() {
    for picture in unread { remove(picture.names) }
    unread = []
  }

  /// The terminal removes what it read. This is for what it didn't.
  private func remove(_ names: [String]) {
    for name in names { shm_unlink(name) }
  }

  /// The terminal didn't read the picture in time, so nobody knows what it shows now.
  func giveUp() {
    finish()
    isIncomplete = true
  }

  /// Shows text in place of a picture.
  func write(_ text: String) {
    placement = nil
    terminal.write(Terminal.together(Self.removeAll + "\u{1B}[m\u{1B}[2J" + text))
  }

  /// The words need room that a small terminal doesn't have.
  private func bar(in size: Terminal.Size) -> Bar {
    let bar = Bar(words, columns: size.columns)
    return size.rows < 6 * bar.rows.count + 10 ? Bar([], columns: 0) : bar
  }

  func placement(of image: CGImage, in size: Terminal.Size) -> Placement {
    Placement(CGSize(width: image.width, height: image.height), in: size, below: bar(in: size).rows.count)
  }

  private var barTop: Int { placement.map { $0.top + $0.rows } ?? 0 }

  func command(at cell: CGPoint) -> Command? {
    placement == nil ? nil : bar.command(row: Int(cell.y) - barTop, column: Int(cell.x))
  }

  /// Shows the words again after they changed. If they take more or fewer rows now, the picture has to move.
  func redrawBar() -> Bool {
    guard placement != nil, let size = terminal.size else { return true }
    let new = bar(in: size)
    guard new.rows.count == bar.rows.count else { return false }
    bar = new
    terminal.write(Terminal.together(bar.text(from: barTop)))
    return true
  }

  func draw(_ image: CGImage) {
    guard let size = terminal.size else { return }
    let new = placement(of: image, in: size)
    let isFresh = new != placement || isIncomplete
    if isFresh {
      placement = new
      images = [:]
      canvas = makeCanvas(new, for: image)
      shown = makeCanvas(new, for: image)
    }
    guard let canvas, let shown, let pixels = canvas.data, let old = shown.data else { return }
    canvas.draw(image, in: new.picture)
    count += 1
    isIncomplete = false

    var output = isFresh ? Self.removeAll + "\u{1B}[2J" : ""
    if isFresh, new.top > 0 {
      let text = caption.prefix(size.columns)
      output += Terminal.move((size.columns - text.count) / 2, new.top - 1) + "\u{1B}[1m\(text)\u{1B}[m"
    }
    if isFresh {
      bar = bar(in: size)
      output += bar.text(from: barTop)
    }
    var sent: [String] = []
    var commands: [String] = []
    var replaced: [Int] = []
    let bandRows = max(1, (new.rows + 11) / 12)
    for (band, row) in stride(from: 0, to: new.rows, by: bandRows).enumerated() {
      let height = min(bandRows, new.rows - row) * new.cellHeight
      let start = row * new.cellHeight * canvas.bytesPerRow, size = height * canvas.bytesPerRow
      if !isFresh, memcmp(pixels + start, old + start, size) == 0 { continue }
      lastImage += 1
      let name = "/droidstream-\(getpid())-\(lastImage)"
      guard share_copy(name, pixels + start, size) != 0 else {
        isIncomplete = true
        continue
      }
      sent.append(name)
      if let old = images.updateValue(lastImage, forKey: band) { replaced.append(old) }
      let keys = [
        "a=T", "f=32", "t=s", "s=\(new.width)", "v=\(height)", "S=\(size)", "i=\(lastImage)", "p=1",
        "c=\(new.columns)", "r=\(height / new.cellHeight)", "C=1",
      ]
      commands.append(
        Terminal.move(new.left, new.top + row)
          + "\u{1B}_G\(keys.joined(separator: ",")),q=2;\(Data(name.utf8).base64EncodedString())\u{1B}\\")
    }
    // Only the last one is answered. By then the terminal has read them all.
    if let last = commands.popLast() { commands.append(last.replacingOccurrences(of: ",q=2;", with: ";")) }
    output += commands.joined() + replaced.map { "\u{1B}_Ga=d,d=I,i=\($0),q=2\u{1B}\\" }.joined()
    self.canvas = shown
    self.shown = canvas
    guard !sent.isEmpty else { return }
    unread.append((sent, Date()))
    times.pictures.append(Date())
    terminal.write(Terminal.together(output))
  }

  /// A canvas that is see-through around the picture, whose corners are round like the glass of a phone.
  private func makeCanvas(_ placement: Placement, for image: CGImage) -> CGContext? {
    // In the picture's own colors, as converting every frame takes time.
    let own = image.colorSpace.flatMap { $0.model == .rgb && $0.supportsOutput ? $0 : nil }
    let context = CGContext(
      data: nil, width: placement.width, height: placement.height, bitsPerComponent: 8, bytesPerRow: placement.width * 4,
      space: own ?? CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    let isPhone = max(image.width, image.height) > 2 * min(image.width, image.height)
    let radius = min(placement.picture.width, placement.picture.height) * (isPhone ? 0.08 : 0.02)
    context?.addPath(CGPath(roundedRect: placement.picture, cornerWidth: radius, cornerHeight: radius, transform: nil))
    context?.clip()
    context?.interpolationQuality = .medium
    return context
  }
}
