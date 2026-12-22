import Foundation
import ImageIO
import CoreLocation

struct PhotoEXIFInfo: Equatable {
    var pixelWidth: Int?
    var pixelHeight: Int?
    var cameraModel: String?
    var lensModel: String?
    var focalLength: String?
    var aperture: String?
    var shutterSpeed: String?
    var iso: String?
    var dateTimeOriginal: String?
    var colorModel: String?
    var coordinate: CLLocationCoordinate2D?

    static func == (lhs: PhotoEXIFInfo, rhs: PhotoEXIFInfo) -> Bool {
        lhs.pixelWidth == rhs.pixelWidth
            && lhs.pixelHeight == rhs.pixelHeight
            && lhs.cameraModel == rhs.cameraModel
            && lhs.lensModel == rhs.lensModel
            && lhs.focalLength == rhs.focalLength
            && lhs.aperture == rhs.aperture
            && lhs.shutterSpeed == rhs.shutterSpeed
            && lhs.iso == rhs.iso
            && lhs.dateTimeOriginal == rhs.dateTimeOriginal
            && lhs.colorModel == rhs.colorModel
            && lhs.coordinate?.latitude == rhs.coordinate?.latitude
            && lhs.coordinate?.longitude == rhs.coordinate?.longitude
    }

    var hasCameraDetails: Bool {
        cameraModel != nil || lensModel != nil || aperture != nil || shutterSpeed != nil || iso != nil || focalLength != nil
    }
}

enum ImageMetadataParser {
    private static let noCacheOptions = [kCGImageSourceShouldCache: false] as CFDictionary

    static func parse(data: Data) -> PhotoEXIFInfo {
        guard let source = CGImageSourceCreateWithData(data as CFData, noCacheOptions) else {
            return PhotoEXIFInfo()
        }
        return parse(source: source)
    }

    static func parse(url: URL) -> PhotoEXIFInfo {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, noCacheOptions) else {
            return PhotoEXIFInfo()
        }
        return parse(source: source)
    }

    private static func parse(source: CGImageSource) -> PhotoEXIFInfo {
        var info = PhotoEXIFInfo()
        guard let props = CGImageSourceCopyPropertiesAtIndex(source, 0, noCacheOptions) as? [CFString: Any] else {
            return info
        }

        info.pixelWidth = props[kCGImagePropertyPixelWidth] as? Int
        info.pixelHeight = props[kCGImagePropertyPixelHeight] as? Int
        info.colorModel = props[kCGImagePropertyColorModel] as? String

        if let tiff = props[kCGImagePropertyTIFFDictionary] as? [CFString: Any] {
            let make = (tiff[kCGImagePropertyTIFFMake] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            let model = (tiff[kCGImagePropertyTIFFModel] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            if let model, !model.isEmpty {
                if let make, !make.isEmpty, !model.lowercased().hasPrefix(make.lowercased()) {
                    info.cameraModel = "\(make) \(model)"
                } else {
                    info.cameraModel = model
                }
            }
        }

        if let exif = props[kCGImagePropertyExifDictionary] as? [CFString: Any] {
            if let lens = (exif[kCGImagePropertyExifLensModel] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
               !lens.isEmpty {
                info.lensModel = lens
            }
            if let f = exif[kCGImagePropertyExifFNumber] as? Double, f.isFinite, f > 0 {
                info.aperture = String(format: "ƒ/%.1f", f)
            }
            if let exp = exif[kCGImagePropertyExifExposureTime] as? Double, exp.isFinite, exp > 0 {
                if exp >= 1.0 {
                    info.shutterSpeed = String(format: "%.1fs", exp)
                } else {
                    let inv = (1.0 / exp).rounded()
                    if inv.isFinite && inv >= 1 && inv < Double(Int.max) {
                        info.shutterSpeed = "1/\(max(1, Int(inv)))s"
                    }
                }
            }
            if let isoArr = exif[kCGImagePropertyExifISOSpeedRatings] as? [Int], let first = isoArr.first, first > 0 {
                info.iso = "ISO \(first)"
            }
            if let fl = exif[kCGImagePropertyExifFocalLength] as? Double, fl.isFinite, fl > 0 {
                info.focalLength = String(format: "%.0f mm", fl)
            }
            if let dt = exif[kCGImagePropertyExifDateTimeOriginal] as? String, !dt.isEmpty {
                info.dateTimeOriginal = dt
            }
        }

        if let gps = props[kCGImagePropertyGPSDictionary] as? [CFString: Any],
           var lat = gps[kCGImagePropertyGPSLatitude] as? Double,
           var lon = gps[kCGImagePropertyGPSLongitude] as? Double,
           lat.isFinite, lon.isFinite {
            if (gps[kCGImagePropertyGPSLatitudeRef] as? String)?.uppercased() == "S" { lat = -lat }
            if (gps[kCGImagePropertyGPSLongitudeRef] as? String)?.uppercased() == "W" { lon = -lon }
            if abs(lat) <= 90 && abs(lon) <= 180 && (lat != 0 || lon != 0) {
                info.coordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
            }
        }

        return info
    }
}
