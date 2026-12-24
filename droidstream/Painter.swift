import CoreGraphics
import Foundation

/// Where a picture goes: a block of whole cells in the middle of the terminal, with a row above it for the caption,
/// and the picture's place inside it.
struct Placement: Equatable {
  /// The block, in cells from 0.
  let left: Int, top: Int, columns: Int, rows: Int
  /// How many pixels are drawn for one cell.
  let cellWidth: Int, cellHeight: Int
  /// The picture inside the block, in those pixels.
  let picture: CGRect

  var width: Int { columns * cellWidth }
  var height: Int { rows * cellHeight }

  init(_ size: CGSize, in terminal: Terminal.Size) {
    let cell = terminal.cell
    let room = max(1, terminal.rows - 1)
    let zoom = min(Double(terminal.columns) * cell.width / size.width, Double(room) * cell.height / size.height)
    // A Retina screen shows twice the detail, if the picture has it.
    let density = zoom < 0.8 ? 2.0 : 1.0
    cellWidth = max(1, Int((cell.width * density).rounded()))
    cellHeight = max(1, Int((cell.height * density).rounded()))
    let across = size.width * zoom / cell.width, down = size.height * zoom / cell.height
    columns = min(terminal.columns, Int(across.rounded(.up)))
    rows = min(room, Int(down.rounded(.up)))
    left = (terminal.columns - columns) / 2
    top = terminal.rows - room + (room - rows) / 2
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

/// Draws pictures with kitty's graphics protocol. The picture is cut into bands, and only the bands that changed
/// are sent, through shared memory.
final class Painter {
  static let removeAll = "\u{1B}_Ga=d,d=A,q=2\u{1B}\\"

  private let terminal: Terminal
  /// The line above the picture.
  var caption = ""
  private(set) var placement: Placement?
  private var canvas: CGContext?
  private var shown: CGContext?
  private var isIncomplete = false
  /// The number of the image that each band shows. Every new image gets the next number.
  private var images: [Int: Int] = [:]
  private var lastImage = 0
  private var unread: [String] = []
  private(set) var count = 0

  init(_ terminal: Terminal) { self.terminal = terminal }

  /// Whether the terminal still has to read the picture before.
  var isBusy: Bool { !unread.isEmpty }

  /// The terminal removes what it read. This is for what it didn't.
  func finish() {
    for name in unread { shm_unlink(name) }
    unread = []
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

  func draw(_ image: CGImage) {
    guard let size = terminal.size else { return }
    let new = Placement(CGSize(width: image.width, height: image.height), in: size)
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
    unread = sent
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
