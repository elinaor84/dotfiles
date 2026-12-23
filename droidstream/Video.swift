import CoreGraphics
import Foundation
import VideoToolbox

/// Turns the H.264 packets scrcpy sends into images.
final class Decoder {
  private var format: CMVideoFormatDescription?
  private var session: VTDecompressionSession?

  deinit { session.map(VTDecompressionSessionInvalidate) }

  /// The units of a packet. Each follows a start code, 0 0 1, and may end in zeros that don't count.
  private func units(in packet: Data) -> [Data] {
    let packet = [UInt8](packet)
    var codes: [Int] = []
    var index = 2
    while index < packet.count {
      if packet[index] == 1, packet[index - 1] == 0, packet[index - 2] == 0 { codes.append(index - 2) }
      index += packet[index] == 0 ? 1 : 3
    }
    return zip(codes, codes.dropFirst() + [packet.count]).compactMap { code, end in
      let unit = packet[(code + 3)..<end]
      return unit.lastIndex { $0 != 0 }.map { Data(unit[...$0]) }
    }
  }

  func configure(_ packet: Data) {
    let units = units(in: packet)
    guard let sps = units.first(where: { $0[0] & 0x1F == 7 }), let pps = units.first(where: { $0[0] & 0x1F == 8 }) else { return }
    session.map(VTDecompressionSessionInvalidate)
    session = nil
    format = nil
    sps.withUnsafeBytes { sps in
      pps.withUnsafeBytes { pps in
        let pointers = [sps, pps].map { $0.bindMemory(to: UInt8.self).baseAddress! }
        _ = CMVideoFormatDescriptionCreateFromH264ParameterSets(
          allocator: nil, parameterSetCount: 2, parameterSetPointers: pointers, parameterSetSizes: [sps.count, pps.count],
          nalUnitHeaderLength: 4, formatDescriptionOut: &format)
      }
    }
    guard let format else { return }
    let attributes = [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA] as CFDictionary
    VTDecompressionSessionCreate(
      allocator: nil, formatDescription: format, decoderSpecification: nil, imageBufferAttributes: attributes,
      outputCallback: nil, decompressionSessionOut: &session)
  }

  func decode(_ packet: Data) -> CGImage? {
    guard let session, let format else { return nil }
    var payload = Data(capacity: packet.count + 16)
    for unit in units(in: packet) {
      payload.append(contentsOf: bytes(UInt32(unit.count)))
      payload.append(unit)
    }
    var block: CMBlockBuffer?
    var sample: CMSampleBuffer?
    var size = payload.count
    guard size > 0, CMBlockBufferCreateWithMemoryBlock(
      allocator: nil, memoryBlock: nil, blockLength: size, blockAllocator: nil, customBlockSource: nil,
      offsetToData: 0, dataLength: size, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block) == 0, let block,
      payload.withUnsafeBytes({
        CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: size)
      }) == 0,
      CMSampleBufferCreateReady(
        allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0,
        sampleTimingArray: nil, sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sample) == 0, let sample
    else { return nil }
    var image: CGImage?
    // Without the asynchronous flag the handler runs before this returns.
    VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample, flags: [], infoFlagsOut: nil) { _, _, buffer, _, _ in
      if let buffer { VTCreateCGImageFromCVPixelBuffer(buffer, options: nil, imageOut: &image) }
    }
    return image
  }
}
