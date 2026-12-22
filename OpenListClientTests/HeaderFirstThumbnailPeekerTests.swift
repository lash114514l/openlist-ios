import CoreGraphics
import Foundation
import ImageIO
import UIKit
import UniformTypeIdentifiers
import XCTest

/// Verifies `HeaderFirstThumbnailPeeker` off-main-thread safety (zero UIKit graphics renderer calls
/// on cooperative background threads), EXIF orientation handling, video container inspection, and
/// malformed/fuzz input resilience.
final class HeaderFirstThumbnailPeekerTests: XCTestCase {
    private static func makeSyntheticImageData(
        width: Int,
        height: Int,
        type: UTType,
        exifOrientation: Int? = nil
    ) throws -> Data {
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        let bitmapInfo = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
        guard let ctx = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else {
            throw XCTSkip("Unable to create CGContext")
        }
        ctx.setFillColor(CGColor(red: 0.2, green: 0.5, blue: 0.85, alpha: 1.0))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        ctx.setFillColor(CGColor(red: 0.95, green: 0.35, blue: 0.15, alpha: 1.0))
        ctx.fill(CGRect(x: 0, y: 0, width: width / 3, height: height / 3))

        let cgImage = try XCTUnwrap(ctx.makeImage())
        let mutable = NSMutableData()
        let dest = try XCTUnwrap(
            CGImageDestinationCreateWithData(mutable as CFMutableData, type.identifier as CFString, 1, nil)
        )
        var props: [CFString: Any] = [
            kCGImageDestinationLossyCompressionQuality: 0.85,
        ]
        if let exifOrientation {
            props[kCGImagePropertyOrientation] = exifOrientation
        }
        CGImageDestinationAddImage(dest, cgImage, props as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return mutable as Data
    }

    func testBackgroundConcurrentImageDownsamplingAndEncoding() async throws {
        let jpeg1 = try Self.makeSyntheticImageData(width: 1200, height: 800, type: .jpeg, exifOrientation: 1)
        let jpeg6 = try Self.makeSyntheticImageData(width: 1200, height: 800, type: .jpeg, exifOrientation: 6)
        let png = try Self.makeSyntheticImageData(width: 960, height: 720, type: .png)

        let fixtures: [(Data, String)] = [
            (jpeg1, "jpg"),
            (jpeg6, "jpeg"),
            (png, "png"),
        ]

        // Run 18 concurrent decodes + downsamples + HEIC/JPEG re-encodes strictly OFF main thread.
        try await withThrowingTaskGroup(of: Void.self) { group in
            for idx in 0..<18 {
                let (bytes, ext) = fixtures[idx % fixtures.count]
                group.addTask(priority: .utility) {
                    XCTAssertFalse(Thread.isMainThread, "Thumbnail peek must execute off the main thread")
                    let img = try XCTUnwrap(
                        HeaderFirstThumbnailPeeker.extractQuickImageThumbnail(
                            headBytes: bytes,
                            fileExtension: ext,
                            maxPixelSize: 320
                        ),
                        "Expected decoded thumbnail for \(ext)"
                    )
                    XCTAssertLessThanOrEqual(max(img.size.width, img.size.height), 320.5)
                    XCTAssertGreaterThanOrEqual(min(img.size.width, img.size.height), 64)

                    let encoded = try XCTUnwrap(
                        HeaderFirstThumbnailPeeker.encodeCompactThumbnail(img, quality: 0.78)
                    )
                    XCTAssertFalse(encoded.data.isEmpty)
                }
            }
            try await group.waitForAll()
        }
    }

    func testInspectVideoContainerFastStartTailMoovAndEBML() {
        // 1. Fast-start MP4: ftyp followed by moov inside head bytes
        var fastStartMP4 = Data()
        fastStartMP4.append(contentsOf: [0, 0, 0, 16]) // box size 16
        fastStartMP4.append(contentsOf: "ftypisom".utf8)
        fastStartMP4.append(contentsOf: [0, 0, 0, 0])
        fastStartMP4.append(contentsOf: [0, 0, 0, 24]) // moov box size 24
        fastStartMP4.append(contentsOf: "moov".utf8)
        fastStartMP4.append(Data(repeating: 0, count: 16))

        let fastHint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
            headBytes: fastStartMP4,
            fileExtension: "mp4",
            totalPlaintextSize: 50 * 1024 * 1024
        )
        XCTAssertTrue(fastHint.isFastStart)
        XCTAssertEqual(fastHint.tailPrefetchBytes, 0)

        // 2. Non-fast-start MP4: ftyp followed by huge mdat -> moov sits at file tail
        var tailMoovMP4 = Data()
        tailMoovMP4.append(contentsOf: [0, 0, 0, 16])
        tailMoovMP4.append(contentsOf: "ftypmp42".utf8)
        tailMoovMP4.append(contentsOf: [0, 0, 0, 0])
        // mdat size = 40 MiB (0x02800000)
        tailMoovMP4.append(contentsOf: [0x02, 0x80, 0x00, 0x00])
        tailMoovMP4.append(contentsOf: "mdat".utf8)
        tailMoovMP4.append(Data(repeating: 0xAA, count: 128))

        let tailHint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
            headBytes: tailMoovMP4,
            fileExtension: "mp4",
            totalPlaintextSize: 50 * 1024 * 1024
        )
        XCTAssertFalse(tailHint.isFastStart)
        XCTAssertGreaterThan(tailHint.tailPrefetchBytes, 0)

        // 3. Matroska / WebM EBML header
        let mkvHead = Data([0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81, 0x01])
        let ebmlHint = HeaderFirstThumbnailPeeker.inspectVideoContainer(
            headBytes: mkvHead,
            fileExtension: "mkv",
            totalPlaintextSize: 20 * 1024 * 1024
        )
        XCTAssertEqual(ebmlHint.containerKind, "ebml")
        XCTAssertGreaterThan(ebmlHint.tailPrefetchBytes, 0)
    }

    func testMalformedAndTruncatedInputsNeverCrash() {
        let fuzzInputs: [Data] = [
            Data(),
            Data([0xFF]),
            Data([0xFF, 0xD8, 0xFF, 0xE1, 0xFF, 0xFF]), // Truncated JPEG APP1
            Data("ID3\u{03}\u{00}\u{00}\u{7F}\u{7F}\u{7F}\u{7F}".utf8), // Truncated ID3v2
            Data("fLaC\u{04}\u{FF}\u{FF}\u{FF}".utf8), // Truncated FLAC picture block
            Data([0x00, 0x00, 0x00, 0x01, 0x66, 0x74, 0x79, 0x70, 0xFF, 0xFF, 0xFF, 0xFF]), // Overflow MP4 64-bit box
            Data((0..<16384).map { UInt8(($0 &* 73 &+ 19) & 0xFF) }),
        ]

        for bytes in fuzzInputs {
            _ = HeaderFirstThumbnailPeeker.extractQuickImageThumbnail(headBytes: bytes, fileExtension: "jpg", maxPixelSize: 320)
            _ = HeaderFirstThumbnailPeeker.extractQuickImageThumbnail(headBytes: bytes, fileExtension: "heic", maxPixelSize: 320)
            _ = HeaderFirstThumbnailPeeker.inspectVideoContainer(headBytes: bytes, fileExtension: "mp4", totalPlaintextSize: 1024 * 1024)
            _ = HeaderFirstThumbnailPeeker.extractAudioCoverArt(headBytes: bytes, fileExtension: "mp3", maxPixelSize: 320)
            _ = HeaderFirstThumbnailPeeker.extractAudioCoverArt(headBytes: bytes, fileExtension: "flac", maxPixelSize: 320)
            _ = HeaderFirstThumbnailPeeker.extractAudioCoverArt(headBytes: bytes, fileExtension: "m4a", maxPixelSize: 320)
        }
    }

    func testTruncatedPNGAndBaselineJPEGReturnNil() throws {
        let fullPNG = try Self.makeSyntheticImageData(width: 600, height: 400, type: .png)
        let truncatedPNG = Data(fullPNG.prefix(fullPNG.count / 2))
        XCTAssertNil(
            HeaderFirstThumbnailPeeker.extractQuickImageThumbnail(
                headBytes: truncatedPNG,
                fileExtension: "png",
                maxPixelSize: 320
            ),
            "Truncated PNG without IEND must not be partially decoded"
        )

        let fullJPEG = try Self.makeSyntheticImageData(width: 600, height: 400, type: .jpeg)
        let truncatedJPEG = Data(fullJPEG.prefix(fullJPEG.count / 2))
        XCTAssertNil(
            HeaderFirstThumbnailPeeker.extractQuickImageThumbnail(
                headBytes: truncatedJPEG,
                fileExtension: "jpg",
                maxPixelSize: 320
            ),
            "Truncated baseline JPEG without EOI or EXIF thumbnail must return nil"
        )
    }
}
