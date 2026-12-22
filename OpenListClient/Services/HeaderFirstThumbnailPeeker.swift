import Foundation
import UIKit
import ImageIO
import UniformTypeIdentifiers

struct VideoContainerHint: Sendable, Equatable {
    let containerKind: String
    let isFastStart: Bool
    let tailPrefetchBytes: Int64
}

enum HeaderFirstThumbnailPeeker {
    private static let isoBMFFExtensions: Set<String> = ["mp4", "m4v", "mov", "3gp", "m4a"]
    private static let audioISOBMFFExtensions: Set<String> = ["m4a", "m4b", "m4p", "m4v", "mp4", "mov", "3gp"]
    private static let minQuickThumbnailDimension = 64

    // MARK: - 1. Video Container Inspection

    static func inspectVideoContainer(
        headBytes: Data,
        fileExtension: String,
        totalPlaintextSize: Int64
    ) -> VideoContainerHint {
        let normalizedExtension = normalizeExtension(fileExtension)

        return headBytes.withUnsafeBytes { buffer in
            let headLength = Int64(buffer.count)

            // Detect Matroska / WebM EBML header magic: 0x1A 0x45 0xDF 0xA3
            if headLength >= 4,
               buffer[0] == 0x1A,
               buffer[1] == 0x45,
               buffer[2] == 0xDF,
               buffer[3] == 0xA3 {
                let tailHint = min(Int64(256 * 1024), max(Int64(0), totalPlaintextSize / 16))
                return VideoContainerHint(
                    containerKind: "ebml",
                    isFastStart: true,
                    tailPrefetchBytes: tailHint
                )
            }

            let isISOBMFFCandidate = isoBMFFExtensions.contains(normalizedExtension) || startsWithFtypBox(buffer)
            if isISOBMFFCandidate, headLength >= 8 {
                if let hint = parseISOBMFFBoxes(
                    buffer: buffer,
                    headLength: headLength,
                    totalPlaintextSize: totalPlaintextSize
                ) {
                    return hint
                }
            }

            return VideoContainerHint(
                containerKind: normalizedExtension,
                isFastStart: true,
                tailPrefetchBytes: 0
            )
        }
    }

    private static func parseISOBMFFBoxes(
        buffer: UnsafeRawBufferPointer,
        headLength: Int64,
        totalPlaintextSize: Int64
    ) -> VideoContainerHint? {
        var offset: Int64 = 0
        var sawKnownBox = false
        var boxIterations = 0
        let maxBoxIterations = 1024

        while offset + 8 <= headLength, boxIterations < maxBoxIterations {
            boxIterations += 1
            let boxOffsetInt = Int(offset)
            let size32 = Int64(readUInt32BE(buffer, at: boxOffsetInt))
            let typeTag = readUInt32BE(buffer, at: boxOffsetInt + 4)

            let isMoov = typeTag == 0x6D6F6F76 // "moov"
            let isMdat = typeTag == 0x6D646174 // "mdat"
            if isMoov || isMdat || isKnownTopLevelISOBMFFType(typeTag) {
                sawKnownBox = true
            }

            var boxSize: Int64 = 0
            var sizeIsKnown = false
            var isRestOfFile = false

            if size32 == 1 {
                // 64-bit extended box size immediately follows the 8-byte header.
                if offset + 16 <= headLength {
                    let size64 = readUInt64BE(buffer, at: boxOffsetInt + 8)
                    if size64 >= 16, size64 <= UInt64(Int64.max) {
                        boxSize = Int64(size64)
                        sizeIsKnown = true
                    } else if !isMoov && !isMdat {
                        break
                    }
                } else if !isMoov && !isMdat {
                    break
                }
            } else if size32 == 0 {
                // Box extends to the end of the file.
                isRestOfFile = true
            } else if size32 >= 8 {
                boxSize = size32
                sizeIsKnown = true
            } else {
                // Malformed box size (2...7).
                break
            }

            if isMoov {
                return VideoContainerHint(
                    containerKind: "isobmff",
                    isFastStart: true,
                    tailPrefetchBytes: 0
                )
            }

            if isMdat {
                if totalPlaintextSize > headLength {
                    let tailPrefetch: Int64
                    if sizeIsKnown {
                        let (mdatEnd, overflow) = offset.addingReportingOverflow(boxSize)
                        if !overflow, mdatEnd > offset, mdatEnd < totalPlaintextSize {
                            let trailingBytes = totalPlaintextSize - mdatEnd
                            tailPrefetch = min(max(Int64(256 * 1024), trailingBytes), Int64(2 * 1024 * 1024))
                        } else {
                            tailPrefetch = min(Int64(512 * 1024), max(Int64(0), totalPlaintextSize - headLength))
                        }
                    } else {
                        tailPrefetch = min(Int64(512 * 1024), max(Int64(0), totalPlaintextSize - headLength))
                    }
                    return VideoContainerHint(
                        containerKind: "isobmff",
                        isFastStart: false,
                        tailPrefetchBytes: tailPrefetch
                    )
                } else {
                    return VideoContainerHint(
                        containerKind: "isobmff",
                        isFastStart: true,
                        tailPrefetchBytes: 0
                    )
                }
            }

            if isRestOfFile || !sizeIsKnown {
                break
            }

            let (nextOffset, overflow) = offset.addingReportingOverflow(boxSize)
            if overflow || nextOffset <= offset || nextOffset > headLength {
                break
            }
            offset = nextOffset
        }

        if sawKnownBox {
            return VideoContainerHint(
                containerKind: "isobmff",
                isFastStart: true,
                tailPrefetchBytes: 0
            )
        }
        return nil
    }

    private static func startsWithFtypBox(_ buffer: UnsafeRawBufferPointer) -> Bool {
        guard buffer.count >= 8 else { return false }
        let size32 = readUInt32BE(buffer, at: 0)
        let typeTag = readUInt32BE(buffer, at: 4)
        return typeTag == 0x66747970 && (size32 == 1 || size32 >= 8) // "ftyp"
    }

    private static func isKnownTopLevelISOBMFFType(_ tag: UInt32) -> Bool {
        switch tag {
        case 0x66747970, // "ftyp"
             0x66726565, // "free"
             0x736B6970, // "skip"
             0x77696465, // "wide"
             0x706E6F74, // "pnot"
             0x7064696E, // "pdin"
             0x6D657461, // "meta"
             0x75756964, // "uuid"
             0x73747970: // "styp"
            return true
        default:
            return false
        }
    }

    // MARK: - 2. Quick Image Thumbnail Extraction

    static func extractQuickImageThumbnail(
        headBytes: Data,
        fileExtension: String,
        maxPixelSize: CGFloat
    ) -> UIImage? {
        guard !headBytes.isEmpty, maxPixelSize.isFinite, maxPixelSize > 0 else {
            return nil
        }

        let targetMaxPixels = max(1, Int(ceil(maxPixelSize)))
        let normalizedExt = normalizeExtension(fileExtension)
        let typeHint = utiIdentifier(for: normalizedExt)

        // Strategy A: Fast JPEG EXIF APP1 embedded thumbnail extraction.
        let jpegScan = headBytes.withUnsafeBytes { inspectJPEGHeader(buffer: $0) }
        if let thumbData = jpegScan.embeddedThumbnailData,
           let image = decodeJPEGEmbeddedThumbnail(
               thumbData: thumbData,
               maxPixelSize: targetMaxPixels,
               exifOrientation: jpegScan.exifOrientation
           ) {
            return image
        }

        // Strategy B1: Native ImageIO embedded thumbnail (HEIC `thmb`, EXIF, TIFF, RAW) without decoding main image.
        if let embedded = extractImageIOEmbeddedThumbnail(
            headBytes: headBytes,
            maxPixelSize: targetMaxPixels,
            typeHint: typeHint
        ) {
            return embedded
        }

        // Strategy B2: Complete image already present in headBytes (small images allowed < 64px).
        let sourceOptions: CFDictionary? = typeHint.map {
            [kCGImageSourceTypeIdentifierHint: $0] as CFDictionary
        }
        let isLikelyComplete: Bool
        if jpegScan.isJPEG {
            isLikelyComplete = jpegScan.hasEOIAfterSOS
        } else if normalizedExt == "png" || isPNGHeader(headBytes) {
            isLikelyComplete = hasPNGIEND(headBytes)
        } else {
            isLikelyComplete = true
        }

        if isLikelyComplete,
           let directSource = CGImageSourceCreateWithData(headBytes as CFData, sourceOptions),
           CGImageSourceGetStatus(directSource) == .statusComplete,
           CGImageSourceGetStatusAtIndex(directSource, 0) == .statusComplete {
            let thumbOptions: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: targetMaxPixels,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true
            ]
            if let cgImage = CGImageSourceCreateThumbnailAtIndex(directSource, 0, thumbOptions as CFDictionary),
               cgImage.width > 0,
               cgImage.height > 0 {
                return UIImage(cgImage: cgImage)
            }
            if let cgImage = CGImageSourceCreateImageAtIndex(
                directSource,
                0,
                [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
            ),
               cgImage.width > 0,
               cgImage.height > 0 {
                let orientation = orientationFromImageSource(directSource) ?? jpegScan.exifOrientation
                return downsampleCGImage(
                    cgImage,
                    maxPixelSize: targetMaxPixels,
                    exifOrientation: orientation
                )
            }
        }

        // Strategy B3: Progressive JPEG (SOF2 = 0xFFC2) with at least one completed scan.
        if jpegScan.isJPEG,
           jpegScan.isProgressiveSOF2,
           jpegScan.hasCompletedScan {
            let incrementalSource = CGImageSourceCreateIncremental(sourceOptions)
            CGImageSourceUpdateData(incrementalSource, headBytes as CFData, false)
            let sourceStatus = CGImageSourceGetStatus(incrementalSource)
            guard sourceStatus == .statusComplete || sourceStatus == .statusIncomplete else {
                return nil
            }
            let thumbOptions: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceThumbnailMaxPixelSize: targetMaxPixels,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceShouldCacheImmediately: true
            ]
            if let cgImage = CGImageSourceCreateThumbnailAtIndex(incrementalSource, 0, thumbOptions as CFDictionary),
               cgImage.width >= minQuickThumbnailDimension,
               cgImage.height >= minQuickThumbnailDimension {
                return UIImage(cgImage: cgImage)
            }

            if let cgImage = CGImageSourceCreateImageAtIndex(
                incrementalSource,
                0,
                [kCGImageSourceShouldCacheImmediately: true] as CFDictionary
            ),
               cgImage.width >= minQuickThumbnailDimension,
               cgImage.height >= minQuickThumbnailDimension {
                let orientation = orientationFromImageSource(incrementalSource) ?? jpegScan.exifOrientation
                if let downsampled = downsampleCGImage(
                    cgImage,
                    maxPixelSize: targetMaxPixels,
                    exifOrientation: orientation
                ),
                   let finalCG = downsampled.cgImage,
                   finalCG.width >= minQuickThumbnailDimension,
                   finalCG.height >= minQuickThumbnailDimension {
                    return downsampled
                }
            }
        }

        return nil
    }

    private static let pngSignature = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A])
    private static let pngIENDChunk = Data([0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82])

    private static func isPNGHeader(_ data: Data) -> Bool {
        data.count >= pngSignature.count && data.prefix(pngSignature.count) == pngSignature
    }

    private static func hasPNGIEND(_ data: Data) -> Bool {
        guard data.count >= pngSignature.count + pngIENDChunk.count else { return false }
        let searchStart = max(pngSignature.count, data.count - 4096)
        let tail = data[data.index(data.startIndex, offsetBy: searchStart)..<data.endIndex]
        return tail.range(of: pngIENDChunk) != nil
    }

    private struct JPEGScanResult {
        var isJPEG = false
        var isProgressiveSOF2 = false
        var hasCompletedScan = false
        var hasEOIAfterSOS = false
        var exifOrientation: Int?
        var embeddedThumbnailData: Data?
    }

    private static func inspectJPEGHeader(buffer: UnsafeRawBufferPointer) -> JPEGScanResult {
        var result = JPEGScanResult()
        let count = buffer.count
        guard count >= 4, buffer[0] == 0xFF, buffer[1] == 0xD8 else {
            return result
        }
        result.isJPEG = true

        var pos = 2
        var markerIterations = 0
        let maxMarkerIterations = 512

        while pos < count, markerIterations < maxMarkerIterations {
            markerIterations += 1
            guard buffer[pos] == 0xFF else { break }
            while pos < count && buffer[pos] == 0xFF {
                pos += 1
            }
            guard pos < count else { break }

            let marker = buffer[pos]
            pos += 1

            // Stuffed zero or standalone markers without length.
            if marker == 0x00 {
                break
            }
            if marker == 0xD9 {
                // EOI
                break
            }
            if marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7) {
                continue
            }

            // Markers with a 2-byte big-endian length (inclusive of the 2 length bytes).
            guard pos + 2 <= count else { break }
            let segLen = Int(readUInt16BE(buffer, at: pos))
            guard segLen >= 2 else { break }

            let payloadStart = pos + 2
            let segEnd = pos + segLen
            let availableEnd = min(segEnd, count)

            if marker == 0xC2 {
                // SOF2: Progressive DCT
                result.isProgressiveSOF2 = true
            } else if marker == 0xE1, result.embeddedThumbnailData == nil {
                // APP1: Check for EXIF header ("Exif\0\0")
                let parsed = parseExifAPP1(buffer: buffer, payloadStart: payloadStart, availableEnd: availableEnd)
                if result.exifOrientation == nil {
                    result.exifOrientation = parsed.orientation
                }
                if let thumb = parsed.thumbnailData {
                    result.embeddedThumbnailData = thumb
                }
            } else if marker == 0xDA {
                // SOS: Start of Scan. Scan entropy-coded bytes for scan termination / EOI.
                if segEnd < count {
                    let scanInfo = inspectJPEGEntropyScans(buffer: buffer, startOffset: segEnd)
                    result.hasCompletedScan = scanInfo.hasCompletedScan
                    result.hasEOIAfterSOS = scanInfo.hasEOI
                }
                break
            }

            if segEnd > count {
                break
            }
            pos = segEnd
        }

        return result
    }

    private static func inspectJPEGEntropyScans(
        buffer: UnsafeRawBufferPointer,
        startOffset: Int
    ) -> (hasCompletedScan: Bool, hasEOI: Bool) {
        let count = buffer.count
        var pos = startOffset
        var hasCompletedScan = false
        var hasEOI = false

        while pos + 1 < count {
            if buffer[pos] != 0xFF {
                pos += 1
                continue
            }

            var nextPos = pos + 1
            while nextPos < count && buffer[nextPos] == 0xFF {
                nextPos += 1
            }
            guard nextPos < count else { break }

            let code = buffer[nextPos]
            if code == 0x00 || (code >= 0xD0 && code <= 0xD7) {
                // Byte-stuffed 0xFF or restart marker within the same scan.
                pos = nextPos + 1
                continue
            }

            // Any other marker terminates the current scan.
            hasCompletedScan = true
            if code == 0xD9 {
                hasEOI = true
                break
            }

            // Skip past marker segment length if present to continue looking for EOI.
            let lenPos = nextPos + 1
            if lenPos + 2 <= count {
                let segLen = Int(readUInt16BE(buffer, at: lenPos))
                if segLen >= 2 && lenPos + segLen <= count {
                    pos = lenPos + segLen
                    continue
                }
            }
            break
        }

        return (hasCompletedScan, hasEOI)
    }

    private static func parseExifAPP1(
        buffer: UnsafeRawBufferPointer,
        payloadStart: Int,
        availableEnd: Int
    ) -> (orientation: Int?, thumbnailData: Data?) {
        // Need "Exif\0\0" (6 bytes) + TIFF header (8 bytes).
        guard payloadStart + 14 <= availableEnd else {
            return (nil, nil)
        }
        guard buffer[payloadStart] == 0x45,     // 'E'
              buffer[payloadStart + 1] == 0x78, // 'x'
              buffer[payloadStart + 2] == 0x69, // 'i'
              buffer[payloadStart + 3] == 0x66, // 'f'
              buffer[payloadStart + 4] == 0x00,
              buffer[payloadStart + 5] == 0x00 else {
            return (nil, nil)
        }

        let tiffStart = payloadStart + 6
        let isLittleEndian: Bool
        if buffer[tiffStart] == 0x49 && buffer[tiffStart + 1] == 0x49 {
            isLittleEndian = true
        } else if buffer[tiffStart] == 0x4D && buffer[tiffStart + 1] == 0x4D {
            isLittleEndian = false
        } else {
            return (nil, nil)
        }

        let magic = readUInt16(buffer, at: tiffStart + 2, littleEndian: isLittleEndian)
        guard magic == 42 else {
            return (nil, nil)
        }

        let ifd0RelOffset = Int64(readUInt32(buffer, at: tiffStart + 4, littleEndian: isLittleEndian))
        guard ifd0RelOffset >= 8 else {
            return (nil, nil)
        }

        let availableEnd64 = Int64(availableEnd)
        let tiffStart64 = Int64(tiffStart)
        let (ifd0Offset64, ifd0Overflow) = tiffStart64.addingReportingOverflow(ifd0RelOffset)
        guard !ifd0Overflow, ifd0Offset64 + 2 <= availableEnd64 else {
            return (nil, nil)
        }

        let ifd0Offset = Int(ifd0Offset64)
        let ifd0Count = Int(readUInt16(buffer, at: ifd0Offset, littleEndian: isLittleEndian))
        guard ifd0Count <= 512 else {
            return (nil, nil)
        }

        let ifd0EntriesEnd64 = ifd0Offset64 + 2 + Int64(ifd0Count) * 12
        guard ifd0EntriesEnd64 + 4 <= availableEnd64 else {
            return (nil, nil)
        }

        var orientation: Int?
        for i in 0..<ifd0Count {
            let entryOffset = ifd0Offset + 2 + i * 12
            let tag = readUInt16(buffer, at: entryOffset, littleEndian: isLittleEndian)
            if tag == 0x0112 {
                if let value = readTIFFScalarUInt64(buffer: buffer, entryOffset: entryOffset, littleEndian: isLittleEndian),
                   value >= 1,
                   value <= 8 {
                    orientation = Int(value)
                }
                break
            }
        }

        let nextIFDRelOffset = Int64(readUInt32(buffer, at: Int(ifd0EntriesEnd64), littleEndian: isLittleEndian))
        guard nextIFDRelOffset >= 8 else {
            return (orientation, nil)
        }

        let (ifd1Offset64, ifd1Overflow) = tiffStart64.addingReportingOverflow(nextIFDRelOffset)
        guard !ifd1Overflow, ifd1Offset64 + 2 <= availableEnd64 else {
            return (orientation, nil)
        }

        let ifd1Offset = Int(ifd1Offset64)
        let ifd1Count = Int(readUInt16(buffer, at: ifd1Offset, littleEndian: isLittleEndian))
        guard ifd1Count <= 512 else {
            return (orientation, nil)
        }

        let ifd1EntriesEnd64 = ifd1Offset64 + 2 + Int64(ifd1Count) * 12
        guard ifd1EntriesEnd64 <= availableEnd64 else {
            return (orientation, nil)
        }

        var thumbRelOffset: Int64?
        var thumbLength: Int64?

        for i in 0..<ifd1Count {
            let entryOffset = ifd1Offset + 2 + i * 12
            let tag = readUInt16(buffer, at: entryOffset, littleEndian: isLittleEndian)
            if tag == 0x0201 {
                if let value = readTIFFScalarUInt64(buffer: buffer, entryOffset: entryOffset, littleEndian: isLittleEndian),
                   value <= UInt64(Int64.max) {
                    thumbRelOffset = Int64(value)
                }
            } else if tag == 0x0202 {
                if let value = readTIFFScalarUInt64(buffer: buffer, entryOffset: entryOffset, littleEndian: isLittleEndian),
                   value <= UInt64(Int64.max) {
                    thumbLength = Int64(value)
                }
            }
        }

        guard let relOffset = thumbRelOffset,
              let length = thumbLength,
              relOffset >= 0,
              length >= 16 else {
            return (orientation, nil)
        }

        let (thumbStart64, startOverflow) = tiffStart64.addingReportingOverflow(relOffset)
        guard !startOverflow else { return (orientation, nil) }
        let (thumbEnd64, endOverflow) = thumbStart64.addingReportingOverflow(length)
        guard !endOverflow,
              thumbStart64 >= tiffStart64,
              thumbEnd64 <= availableEnd64 else {
            return (orientation, nil)
        }

        let thumbStart = Int(thumbStart64)
        let thumbEnd = Int(thumbEnd64)
        guard buffer[thumbStart] == 0xFF, buffer[thumbStart + 1] == 0xD8 else {
            return (orientation, nil)
        }

        let sliceData = Data(buffer[thumbStart..<thumbEnd])
        return (orientation, sliceData)
    }

    private static func readTIFFScalarUInt64(
        buffer: UnsafeRawBufferPointer,
        entryOffset: Int,
        littleEndian: Bool
    ) -> UInt64? {
        guard entryOffset + 12 <= buffer.count else { return nil }
        let fieldType = readUInt16(buffer, at: entryOffset + 2, littleEndian: littleEndian)
        let valueCount = readUInt32(buffer, at: entryOffset + 4, littleEndian: littleEndian)
        guard valueCount >= 1 else { return nil }

        switch fieldType {
        case 3: // SHORT (16-bit unsigned)
            return UInt64(readUInt16(buffer, at: entryOffset + 8, littleEndian: littleEndian))
        case 4: // LONG (32-bit unsigned)
            return UInt64(readUInt32(buffer, at: entryOffset + 8, littleEndian: littleEndian))
        default:
            return nil
        }
    }

    private static func decodeJPEGEmbeddedThumbnail(
        thumbData: Data,
        maxPixelSize: Int,
        exifOrientation: Int?
    ) -> UIImage? {
        let sourceOptions: [CFString: Any] = [
            kCGImageSourceTypeIdentifierHint: UTType.jpeg.identifier
        ]
        guard let source = CGImageSourceCreateWithData(thumbData as CFData, sourceOptions as CFDictionary) else {
            return nil
        }
        let thumbOptions: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true
        ]
        guard let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOptions as CFDictionary),
              cgImage.width >= minQuickThumbnailDimension,
              cgImage.height >= minQuickThumbnailDimension else {
            return nil
        }
        let orientation = uiImageOrientation(fromEXIF: exifOrientation)
        return UIImage(cgImage: cgImage, scale: 1.0, orientation: orientation)
    }

    private static func extractImageIOEmbeddedThumbnail(
        headBytes: Data,
        maxPixelSize: Int,
        typeHint: String?
    ) -> UIImage? {
        let sourceOptions: CFDictionary? = typeHint.map {
            [kCGImageSourceTypeIdentifierHint: $0] as CFDictionary
        }
        let embeddedOptions: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageIfAbsent: false,
            kCGImageSourceCreateThumbnailFromImageAlways: false,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true
        ]

        if let directSource = CGImageSourceCreateWithData(headBytes as CFData, sourceOptions),
           let cgImage = CGImageSourceCreateThumbnailAtIndex(directSource, 0, embeddedOptions as CFDictionary),
           cgImage.width >= minQuickThumbnailDimension,
           cgImage.height >= minQuickThumbnailDimension {
            return UIImage(cgImage: cgImage)
        }

        let incremental = CGImageSourceCreateIncremental(sourceOptions)
        CGImageSourceUpdateData(incremental, headBytes as CFData, false)
        if let cgImage = CGImageSourceCreateThumbnailAtIndex(incremental, 0, embeddedOptions as CFDictionary),
           cgImage.width >= minQuickThumbnailDimension,
           cgImage.height >= minQuickThumbnailDimension {
            return UIImage(cgImage: cgImage)
        }

        return nil
    }

    private static func orientationFromImageSource(_ source: CGImageSource) -> Int? {
        guard let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [String: Any],
              let raw = properties[kCGImagePropertyOrientation as String] as? NSNumber else {
            return nil
        }
        let value = raw.intValue
        return (1...8).contains(value) ? value : nil
    }

    private static func downsampleCGImage(
        _ cgImage: CGImage,
        maxPixelSize: Int,
        exifOrientation: Int?
    ) -> UIImage? {
        let orientation = uiImageOrientation(fromEXIF: exifOrientation)
        let srcWidth = cgImage.width
        let srcHeight = cgImage.height
        let maxDim = max(srcWidth, srcHeight)
        guard maxDim > 0 else { return nil }

        if maxDim <= maxPixelSize {
            return UIImage(cgImage: cgImage, scale: 1.0, orientation: orientation)
        }

        let scaleFactor = min(1.0, Double(maxPixelSize) / Double(maxDim))
        let targetWidth = max(1, Int(floor(Double(srcWidth) * scaleFactor)))
        let targetHeight = max(1, Int(floor(Double(srcHeight) * scaleFactor)))

        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
        guard let context = CGContext(
            data: nil,
            width: targetWidth,
            height: targetHeight,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            return UIImage(cgImage: cgImage, scale: 1.0, orientation: orientation)
        }
        context.interpolationQuality = .medium
        context.draw(cgImage, in: CGRect(x: 0, y: 0, width: targetWidth, height: targetHeight))
        guard let scaledCG = context.makeImage() else {
            return UIImage(cgImage: cgImage, scale: 1.0, orientation: orientation)
        }
        return UIImage(cgImage: scaledCG, scale: 1.0, orientation: orientation)
    }

    // MARK: - 3. Audio Cover Art Extraction

    static func extractAudioCoverArt(
        headBytes: Data,
        fileExtension: String,
        maxPixelSize: CGFloat
    ) -> UIImage? {
        guard !headBytes.isEmpty, maxPixelSize.isFinite, maxPixelSize > 0 else {
            return nil
        }
        let targetMaxPixels = max(1, Int(ceil(maxPixelSize)))
        let normalizedExt = normalizeExtension(fileExtension)

        let imageData: Data? = headBytes.withUnsafeBytes { buffer in
            // 1. MP3 / ID3v2 ("ID3" at offset 0)
            if buffer.count >= 10,
               buffer[0] == 0x49, // 'I'
               buffer[1] == 0x44, // 'D'
               buffer[2] == 0x33 { // '3'
                if let art = extractID3v2CoverArtData(buffer: buffer) {
                    return art
                }
            }

            // 2. FLAC ("fLaC" at offset 0)
            if buffer.count >= 8,
               buffer[0] == 0x66, // 'f'
               buffer[1] == 0x4C, // 'L'
               buffer[2] == 0x61, // 'a'
               buffer[3] == 0x43 { // 'C'
                if let art = extractFLACCoverArtData(buffer: buffer) {
                    return art
                }
            }

            // 3. M4A / MP4 (`ftyp` box or ISO BMFF extension)
            if startsWithFtypBox(buffer) || audioISOBMFFExtensions.contains(normalizedExt) {
                if let art = extractMP4CovrArtData(buffer: buffer) {
                    return art
                }
            }

            return nil
        }

        guard let artData = imageData, !artData.isEmpty else {
            return nil
        }
        return decodeDownsampledCoverImage(from: artData, maxPixelSize: targetMaxPixels)
    }

    private static func extractID3v2CoverArtData(buffer: UnsafeRawBufferPointer) -> Data? {
        let count64 = Int64(buffer.count)
        guard count64 >= 10 else { return nil }

        let majorVersion = buffer[3]
        guard majorVersion == 2 || majorVersion == 3 || majorVersion == 4 else {
            return nil
        }

        let headerFlags = buffer[5]
        let tagUnsync = (headerFlags & 0x80) != 0
        let hasExtendedHeader = (headerFlags & 0x40) != 0

        guard let tagSize = readSynchsafeUInt32(buffer, at: 6) else {
            return nil
        }

        let (rawTagEnd, tagOverflow) = Int64(10).addingReportingOverflow(Int64(tagSize))
        let tagEnd = tagOverflow ? count64 : min(count64, rawTagEnd)

        var pos: Int64 = 10

        if hasExtendedHeader, majorVersion >= 3 {
            guard pos + 4 <= tagEnd else { return nil }
            if majorVersion == 4 {
                guard let extSize = readSynchsafeUInt32(buffer, at: Int(pos)), extSize >= 6 else {
                    return nil
                }
                let (nextPos, overflow) = pos.addingReportingOverflow(Int64(extSize))
                guard !overflow, nextPos <= tagEnd else { return nil }
                pos = nextPos
            } else {
                let extSize = Int64(readUInt32BE(buffer, at: Int(pos)))
                let (nextPos, overflow) = pos.addingReportingOverflow(4 + extSize)
                guard !overflow, nextPos <= tagEnd else { return nil }
                pos = nextPos
            }
        }

        var frameIterations = 0
        let maxFrameIterations = 512

        if majorVersion == 2 {
            // ID3v2.2 uses 6-byte frame headers: 3-byte ID + 3-byte big-endian size.
            while pos + 6 <= tagEnd, frameIterations < maxFrameIterations {
                frameIterations += 1
                let idx = Int(pos)
                if buffer[idx] == 0x00 { break }

                let isPIC = buffer[idx] == 0x50 && buffer[idx + 1] == 0x49 && buffer[idx + 2] == 0x43 // "PIC"
                let frameSize = (Int64(buffer[idx + 3]) << 16) | (Int64(buffer[idx + 4]) << 8) | Int64(buffer[idx + 5])
                guard frameSize > 0 else { break }

                let payloadStart = pos + 6
                let (payloadEnd, overflow) = payloadStart.addingReportingOverflow(frameSize)
                guard !overflow else { break }

                if isPIC, payloadEnd <= count64 {
                    let rawSlice = Array(buffer[Int(payloadStart)..<Int(payloadEnd)])
                    let payload = tagUnsync ? deunsynchronize(rawSlice) : rawSlice
                    if let art = parseID3v22PICPayload(payload) {
                        return art
                    }
                }

                guard payloadEnd <= tagEnd else { break }
                pos = payloadEnd
            }
            return nil
        }

        // ID3v2.3 / ID3v2.4: 10-byte frame header (4-byte ID, 4-byte size, 2-byte flags).
        while pos + 10 <= tagEnd, frameIterations < maxFrameIterations {
            frameIterations += 1
            let idx = Int(pos)
            if buffer[idx] == 0x00 { break }

            let frameID = readUInt32BE(buffer, at: idx)
            let frameSize: Int64
            if majorVersion == 4 {
                if let synchsafe = readSynchsafeUInt32(buffer, at: idx + 4) {
                    frameSize = Int64(synchsafe)
                } else {
                    // Fallback for non-compliant v2.4 encoders that write raw big-endian sizes.
                    frameSize = Int64(readUInt32BE(buffer, at: idx + 4))
                }
            } else {
                frameSize = Int64(readUInt32BE(buffer, at: idx + 4))
            }

            guard frameSize > 0 else { break }

            let frameFlag2 = buffer[idx + 9]
            let payloadStart = pos + 10
            let (payloadEnd, overflow) = payloadStart.addingReportingOverflow(frameSize)
            guard !overflow else { break }

            if frameID == 0x41504943 { // "APIC"
                if payloadEnd <= count64 {
                    let isCompressed: Bool
                    let isEncrypted: Bool
                    let hasDataLengthIndicator: Bool
                    let hasGroupingIdentity: Bool
                    let frameUnsync: Bool

                    if majorVersion == 4 {
                        isCompressed = (frameFlag2 & 0x08) != 0
                        isEncrypted = (frameFlag2 & 0x04) != 0
                        frameUnsync = (frameFlag2 & 0x02) != 0
                        hasDataLengthIndicator = (frameFlag2 & 0x01) != 0
                        hasGroupingIdentity = (frameFlag2 & 0x40) != 0
                    } else {
                        isCompressed = (frameFlag2 & 0x80) != 0
                        isEncrypted = (frameFlag2 & 0x40) != 0
                        hasGroupingIdentity = (frameFlag2 & 0x20) != 0
                        frameUnsync = false
                        hasDataLengthIndicator = false
                    }

                    if !isCompressed && !isEncrypted {
                        var adjustedStart = Int(payloadStart)
                        if hasGroupingIdentity { adjustedStart += 1 }
                        if hasDataLengthIndicator { adjustedStart += 4 }

                        if adjustedStart < Int(payloadEnd) {
                            let rawSlice = Array(buffer[adjustedStart..<Int(payloadEnd)])
                            let payload = (tagUnsync || frameUnsync) ? deunsynchronize(rawSlice) : rawSlice
                            if let art = parseID3APICPayload(payload) {
                                return art
                            }
                        }
                    }
                }
            }

            guard payloadEnd <= tagEnd else { break }
            pos = payloadEnd
        }

        return nil
    }

    private static func parseID3APICPayload(_ payload: [UInt8]) -> Data? {
        // Layout: [encoding(1)] [MIME\0] [pictureType(1)] [description\0(1 or 2)] [imageData...]
        guard payload.count >= 6 else { return nil }
        let encoding = payload[0]
        var cursor = 1

        // Skip null-terminated MIME string.
        let mimeStart = cursor
        while cursor < payload.count && payload[cursor] != 0x00 {
            cursor += 1
        }
        guard cursor < payload.count else { return nil }

        // Skip URL-link APIC frames (MIME == "-->").
        if cursor - mimeStart == 3,
           payload[mimeStart] == 0x2D,
           payload[mimeStart + 1] == 0x2D,
           payload[mimeStart + 2] == 0x3E {
            return nil
        }

        cursor += 1 // Skip MIME null terminator.
        guard cursor < payload.count else { return nil }

        // Skip picture type byte.
        cursor += 1
        guard cursor < payload.count else { return nil }

        // Skip null-terminated description string (UTF-16 uses 2-byte null terminator).
        if encoding == 1 || encoding == 2 {
            var foundNull = false
            while cursor + 1 < payload.count {
                if payload[cursor] == 0x00 && payload[cursor + 1] == 0x00 {
                    cursor += 2
                    foundNull = true
                    break
                }
                cursor += 2
            }
            guard foundNull else { return nil }
        } else {
            while cursor < payload.count && payload[cursor] != 0x00 {
                cursor += 1
            }
            guard cursor < payload.count else { return nil }
            cursor += 1
        }

        guard cursor + 8 <= payload.count else { return nil }
        return Data(payload[cursor..<payload.count])
    }

    private static func parseID3v22PICPayload(_ payload: [UInt8]) -> Data? {
        // Layout: [encoding(1)] [imageFormat(3)] [pictureType(1)] [description\0(1 or 2)] [imageData...]
        guard payload.count >= 8 else { return nil }
        let encoding = payload[0]
        var cursor = 5 // 1 (encoding) + 3 (format) + 1 (pictureType)

        if encoding == 1 || encoding == 2 {
            var foundNull = false
            while cursor + 1 < payload.count {
                if payload[cursor] == 0x00 && payload[cursor + 1] == 0x00 {
                    cursor += 2
                    foundNull = true
                    break
                }
                cursor += 2
            }
            guard foundNull else { return nil }
        } else {
            while cursor < payload.count && payload[cursor] != 0x00 {
                cursor += 1
            }
            guard cursor < payload.count else { return nil }
            cursor += 1
        }

        guard cursor + 8 <= payload.count else { return nil }
        return Data(payload[cursor..<payload.count])
    }

    private static func deunsynchronize(_ bytes: [UInt8]) -> [UInt8] {
        var output: [UInt8] = []
        output.reserveCapacity(bytes.count)
        var i = 0
        while i < bytes.count {
            let current = bytes[i]
            output.append(current)
            if current == 0xFF, i + 1 < bytes.count, bytes[i + 1] == 0x00 {
                i += 2
            } else {
                i += 1
            }
        }
        return output
    }

    private static func extractMP4CovrArtData(buffer: UnsafeRawBufferPointer) -> Data? {
        let count = buffer.count
        let count64 = Int64(count)
        guard count >= 32 else { return nil }

        // Scan safely for `"covr"` atom headers followed by a `"data"` atom inside headBytes.
        var i = 4
        while i + 4 <= count {
            if buffer[i] == 0x63,     // 'c'
               buffer[i + 1] == 0x6F, // 'o'
               buffer[i + 2] == 0x76, // 'v'
               buffer[i + 3] == 0x72 { // 'r'
                let covrStart = Int64(i - 4)
                let covrSize32 = Int64(readUInt32BE(buffer, at: i - 4))

                var covrHeaderSize: Int64 = 8
                var covrEnd: Int64?

                if covrSize32 == 1 {
                    if covrStart + 16 <= count64 {
                        let size64 = readUInt64BE(buffer, at: i + 4)
                        if size64 >= 32, size64 <= UInt64(Int64.max) {
                            covrHeaderSize = 16
                            let (end, overflow) = covrStart.addingReportingOverflow(Int64(size64))
                            covrEnd = overflow ? count64 : min(count64, end)
                        }
                    }
                } else if covrSize32 >= 24 {
                    let (end, overflow) = covrStart.addingReportingOverflow(covrSize32)
                    covrEnd = overflow ? count64 : min(count64, end)
                }

                if let limit = covrEnd {
                    var childOffset = covrStart + covrHeaderSize
                    var childIterations = 0
                    while childOffset + 8 <= limit, childIterations < 64 {
                        childIterations += 1
                        let childIdx = Int(childOffset)
                        let childSize32 = Int64(readUInt32BE(buffer, at: childIdx))
                        let childType = readUInt32BE(buffer, at: childIdx + 4)

                        var childHeaderSize: Int64 = 8
                        var childSize: Int64 = 0
                        if childSize32 == 1 {
                            guard childOffset + 16 <= limit else { break }
                            let size64 = readUInt64BE(buffer, at: childIdx + 8)
                            guard size64 >= 16, size64 <= UInt64(Int64.max) else { break }
                            childHeaderSize = 16
                            childSize = Int64(size64)
                        } else if childSize32 >= 8 {
                            childSize = childSize32
                        } else {
                            break
                        }

                        let (childEnd, overflow) = childOffset.addingReportingOverflow(childSize)
                        guard !overflow, childEnd > childOffset else { break }

                        if childType == 0x64617461 { // "data"
                            // data atom layout: size(4 or 12) + "data"(4) + typeFlags(4) + locale(4) + payload
                            let dataHeaderTotal = childHeaderSize + 8
                            let payloadStart = childOffset + dataHeaderTotal
                            if childSize >= dataHeaderTotal + 8,
                               payloadStart < childEnd,
                               childEnd <= count64 {
                                let candidate = Data(buffer[Int(payloadStart)..<Int(childEnd)])
                                if looksLikeImageData(candidate) {
                                    return candidate
                                }
                            }
                        }

                        if childEnd > limit {
                            break
                        }
                        childOffset = childEnd
                    }
                }
            }
            i += 1
        }

        return nil
    }

    private static func extractFLACCoverArtData(buffer: UnsafeRawBufferPointer) -> Data? {
        let count64 = Int64(buffer.count)
        guard count64 >= 8 else { return nil }

        var pos: Int64 = 4
        var blockIterations = 0
        let maxBlockIterations = 256

        while pos + 4 <= count64, blockIterations < maxBlockIterations {
            blockIterations += 1
            let idx = Int(pos)
            let headerByte = buffer[idx]
            let isLast = (headerByte & 0x80) != 0
            let blockType = headerByte & 0x7F
            if blockType == 127 {
                break
            }

            let blockLength = (Int64(buffer[idx + 1]) << 16)
                | (Int64(buffer[idx + 2]) << 8)
                | Int64(buffer[idx + 3])
            let blockStart = pos + 4
            let (blockEnd, overflow) = blockStart.addingReportingOverflow(blockLength)
            guard !overflow else { break }

            if blockType == 6, blockEnd <= count64 {
                if let art = parseFLACPictureBlock(buffer: buffer, start: blockStart, end: blockEnd) {
                    return art
                }
            }

            if isLast || blockEnd > count64 {
                break
            }
            pos = blockEnd
        }

        return nil
    }

    private static func parseFLACPictureBlock(
        buffer: UnsafeRawBufferPointer,
        start: Int64,
        end: Int64
    ) -> Data? {
        var cursor = start
        // pictureType (4) + mimeLength (4)
        guard cursor + 8 <= end else { return nil }
        cursor += 4
        let mimeLength = Int64(readUInt32BE(buffer, at: Int(cursor)))
        cursor += 4
        let (afterMime, mimeOverflow) = cursor.addingReportingOverflow(mimeLength)
        guard !mimeOverflow, afterMime + 4 <= end else { return nil }
        cursor = afterMime

        // descriptionLength (4) + description
        let descLength = Int64(readUInt32BE(buffer, at: Int(cursor)))
        cursor += 4
        let (afterDesc, descOverflow) = cursor.addingReportingOverflow(descLength)
        guard !descOverflow, afterDesc + 20 <= end else { return nil }
        cursor = afterDesc

        // width (4) + height (4) + depth (4) + indexedColors (4) + dataLength (4)
        cursor += 16
        let dataLength = Int64(readUInt32BE(buffer, at: Int(cursor)))
        cursor += 4
        guard dataLength >= 8 else { return nil }

        let (dataEnd, dataOverflow) = cursor.addingReportingOverflow(dataLength)
        guard !dataOverflow, dataEnd <= end else { return nil }

        return Data(buffer[Int(cursor)..<Int(dataEnd)])
    }

    private static func looksLikeImageData(_ data: Data) -> Bool {
        data.withUnsafeBytes { buffer in
            guard buffer.count >= 8 else { return false }
            // JPEG: FF D8
            if buffer[0] == 0xFF && buffer[1] == 0xD8 { return true }
            // PNG: 89 50 4E 47 0D 0A 1A 0A
            if buffer[0] == 0x89 && buffer[1] == 0x50 && buffer[2] == 0x4E && buffer[3] == 0x47 { return true }
            // GIF: GIF8
            if buffer[0] == 0x47 && buffer[1] == 0x49 && buffer[2] == 0x46 && buffer[3] == 0x38 { return true }
            // BMP: BM
            if buffer[0] == 0x42 && buffer[1] == 0x4D { return true }
            // WebP: RIFF....WEBP
            if buffer.count >= 12,
               buffer[0] == 0x52, buffer[1] == 0x49, buffer[2] == 0x46, buffer[3] == 0x46,
               buffer[8] == 0x57, buffer[9] == 0x45, buffer[10] == 0x42, buffer[11] == 0x50 {
                return true
            }
            return false
        }
    }

    private static func decodeDownsampledCoverImage(
        from imageData: Data,
        maxPixelSize: Int
    ) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(imageData as CFData, nil) else {
            return nil
        }
        let thumbOptions: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: maxPixelSize,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true
        ]
        if let cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0, thumbOptions as CFDictionary),
           cgImage.width > 0,
           cgImage.height > 0 {
            return UIImage(cgImage: cgImage)
        }
        return nil
    }

    // MARK: - 4. Compact Thumbnail Encoding

    /// Serializes VideoToolbox HEIC hardware encoder sessions so bursty encrypted-directory
    /// thumbnail generation never exhausts or deadlocks Apple's MediaToolbox XPC encoder pool.
    private static let heicEncodeLock = NSLock()

    static func encodeCompactThumbnail(
        _ image: UIImage,
        quality: CGFloat = 0.78
    ) -> (data: Data, isHEIC: Bool)? {
        let clampedQuality = min(max(quality, 0.0), 1.0)

        if let cgImage = image.cgImage {
            var properties: [CFString: Any] = [
                kCGImageDestinationLossyCompressionQuality: clampedQuality
            ]
            if image.imageOrientation != .up {
                properties[kCGImagePropertyOrientation] = exifOrientation(from: image.imageOrientation)
            }

            #if !targetEnvironment(simulator)
            let heicData: Data? = heicEncodeLock.withLock {
                let mutableData = NSMutableData()
                guard let destination = CGImageDestinationCreateWithData(
                    mutableData as CFMutableData,
                    UTType.heic.identifier as CFString,
                    1,
                    nil
                ) else {
                    return nil
                }
                CGImageDestinationAddImage(destination, cgImage, properties as CFDictionary)
                guard CGImageDestinationFinalize(destination), mutableData.length > 0 else {
                    return nil
                }
                return mutableData as Data
            }
            if let heicData {
                return (heicData, true)
            }
            #endif

            let jpegMutable = NSMutableData()
            if let jpegDest = CGImageDestinationCreateWithData(
                jpegMutable as CFMutableData,
                UTType.jpeg.identifier as CFString,
                1,
                nil
            ) {
                CGImageDestinationAddImage(jpegDest, cgImage, properties as CFDictionary)
                if CGImageDestinationFinalize(jpegDest), jpegMutable.length > 0 {
                    return (jpegMutable as Data, false)
                }
            }
        }

        if let jpegData = image.jpegData(compressionQuality: clampedQuality), !jpegData.isEmpty {
            return (jpegData, false)
        }
        return nil
    }

    // MARK: - Helpers

    private static func normalizeExtension(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if trimmed.hasPrefix(".") {
            return String(trimmed.dropFirst())
        }
        return trimmed
    }

    private static func utiIdentifier(for normalizedExtension: String) -> String? {
        guard !normalizedExtension.isEmpty else { return nil }
        return UTType(filenameExtension: normalizedExtension)?.identifier
    }

    private static func uiImageOrientation(fromEXIF exifOrientation: Int?) -> UIImage.Orientation {
        switch exifOrientation {
        case 2: return .upMirrored
        case 3: return .down
        case 4: return .downMirrored
        case 5: return .leftMirrored
        case 6: return .right
        case 7: return .rightMirrored
        case 8: return .left
        default: return .up
        }
    }

    private static func exifOrientation(from orientation: UIImage.Orientation) -> UInt32 {
        switch orientation {
        case .up: return 1
        case .upMirrored: return 2
        case .down: return 3
        case .downMirrored: return 4
        case .leftMirrored: return 5
        case .right: return 6
        case .rightMirrored: return 7
        case .left: return 8
        @unknown default: return 1
        }
    }

    private static func readUInt16BE(_ buffer: UnsafeRawBufferPointer, at offset: Int) -> UInt16 {
        (UInt16(buffer[offset]) << 8) | UInt16(buffer[offset + 1])
    }

    private static func readUInt16LE(_ buffer: UnsafeRawBufferPointer, at offset: Int) -> UInt16 {
        UInt16(buffer[offset]) | (UInt16(buffer[offset + 1]) << 8)
    }

    private static func readUInt16(_ buffer: UnsafeRawBufferPointer, at offset: Int, littleEndian: Bool) -> UInt16 {
        littleEndian ? readUInt16LE(buffer, at: offset) : readUInt16BE(buffer, at: offset)
    }

    private static func readUInt32BE(_ buffer: UnsafeRawBufferPointer, at offset: Int) -> UInt32 {
        (UInt32(buffer[offset]) << 24)
            | (UInt32(buffer[offset + 1]) << 16)
            | (UInt32(buffer[offset + 2]) << 8)
            | UInt32(buffer[offset + 3])
    }

    private static func readUInt32LE(_ buffer: UnsafeRawBufferPointer, at offset: Int) -> UInt32 {
        UInt32(buffer[offset])
            | (UInt32(buffer[offset + 1]) << 8)
            | (UInt32(buffer[offset + 2]) << 16)
            | (UInt32(buffer[offset + 3]) << 24)
    }

    private static func readUInt32(_ buffer: UnsafeRawBufferPointer, at offset: Int, littleEndian: Bool) -> UInt32 {
        littleEndian ? readUInt32LE(buffer, at: offset) : readUInt32BE(buffer, at: offset)
    }

    private static func readUInt64BE(_ buffer: UnsafeRawBufferPointer, at offset: Int) -> UInt64 {
        let hi = UInt64(readUInt32BE(buffer, at: offset))
        let lo = UInt64(readUInt32BE(buffer, at: offset + 4))
        return (hi << 32) | lo
    }

    private static func readSynchsafeUInt32(_ buffer: UnsafeRawBufferPointer, at offset: Int) -> UInt32? {
        let b0 = buffer[offset]
        let b1 = buffer[offset + 1]
        let b2 = buffer[offset + 2]
        let b3 = buffer[offset + 3]
        guard (b0 & 0x80) == 0,
              (b1 & 0x80) == 0,
              (b2 & 0x80) == 0,
              (b3 & 0x80) == 0 else {
            return nil
        }
        return (UInt32(b0) << 21)
            | (UInt32(b1) << 14)
            | (UInt32(b2) << 7)
            | UInt32(b3)
    }
}
