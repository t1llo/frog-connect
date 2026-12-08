// Draws the Frog Connect app icon (a laptop and a phone linked by a wave, on frog green) into the asset
// catalog's AppIcon.appiconset, at every size macOS uses.
// Usage: swift Scripts/make-icon.swift FrogConnect/Resources/Assets.xcassets/AppIcon.appiconset
import AppKit
import Foundation

guard CommandLine.arguments.count == 2 else {
    FileHandle.standardError.write(Data("usage: make-icon.swift <AppIcon.appiconset>\n".utf8))
    exit(2)
}
let destination = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
try FileManager.default.createDirectory(at: destination, withIntermediateDirectories: true)

func color(_ hex: UInt32, _ alpha: CGFloat = 1) -> NSColor {
    NSColor(srgbRed: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255, blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
}

/// Draws on a 1024-point canvas; the context is scaled to the pixel size.
func draw() {
    // The macOS icon grid: an 824-point rounded square with room for the shadow.
    let tile = NSRect(x: 100, y: 100, width: 824, height: 824)
    let tilePath = NSBezierPath(roundedRect: tile, xRadius: 185, yRadius: 185)
    NSGraphicsContext.saveGraphicsState()
    let shadow = NSShadow()
    shadow.shadowColor = NSColor.black.withAlphaComponent(0.28)
    shadow.shadowBlurRadius = 24
    shadow.shadowOffset = NSSize(width: 0, height: -10)
    shadow.set()
    color(0x2E9D47).setFill()
    tilePath.fill()
    NSGraphicsContext.restoreGraphicsState()
    NSGradient(starting: color(0x6BD173), ending: color(0x23873C))?.draw(in: tilePath, angle: -90)

    let white = NSColor.white
    let ink = color(0x1F6E33)

    // Laptop: screen and base, lower left.
    let screen = NSRect(x: 215, y: 330, width: 380, height: 260)
    white.setFill()
    NSBezierPath(roundedRect: screen, xRadius: 26, yRadius: 26).fill()
    ink.withAlphaComponent(0.9).setFill()
    NSBezierPath(roundedRect: screen.insetBy(dx: 22, dy: 22), xRadius: 10, yRadius: 10).fill()
    let base = NSBezierPath()
    base.move(to: NSPoint(x: 170, y: 300))
    base.line(to: NSPoint(x: 640, y: 300))
    base.line(to: NSPoint(x: 610, y: 330))
    base.line(to: NSPoint(x: 200, y: 330))
    base.close()
    white.setFill()
    base.fill()
    NSBezierPath(roundedRect: NSRect(x: 170, y: 282, width: 470, height: 26), xRadius: 13, yRadius: 13).fill()

    // Phone, lower right, in front of the laptop's edge.
    let phone = NSRect(x: 628, y: 282, width: 196, height: 350)
    ink.setFill()
    NSBezierPath(roundedRect: phone.insetBy(dx: -12, dy: -12), xRadius: 50, yRadius: 50).fill()
    white.setFill()
    NSBezierPath(roundedRect: phone, xRadius: 40, yRadius: 40).fill()
    ink.withAlphaComponent(0.9).setFill()
    NSBezierPath(roundedRect: phone.insetBy(dx: 16, dy: 22), xRadius: 24, yRadius: 24).fill()

    // The wave linking them, above.
    let wave = NSBezierPath()
    wave.lineWidth = 34
    wave.lineCapStyle = .round
    wave.move(to: NSPoint(x: 405, y: 730))
    wave.curve(to: NSPoint(x: 565, y: 730), controlPoint1: NSPoint(x: 450, y: 830), controlPoint2: NSPoint(x: 520, y: 830))
    wave.curve(to: NSPoint(x: 726, y: 730), controlPoint1: NSPoint(x: 610, y: 630), controlPoint2: NSPoint(x: 680, y: 630))
    white.setStroke()
    wave.stroke()
    white.setFill()
    for point in [NSPoint(x: 405, y: 730), NSPoint(x: 726, y: 730)] {
        NSBezierPath(ovalIn: NSRect(x: point.x - 36, y: point.y - 36, width: 72, height: 72)).fill()
    }
}

func png(pixels: Int) -> Data {
    let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: pixels, pixelsHigh: pixels, bitsPerSample: 8,
                                  samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB,
                                  bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    let context = NSGraphicsContext(bitmapImageRep: bitmap)!
    NSGraphicsContext.current = context
    context.imageInterpolation = .high
    context.cgContext.scaleBy(x: CGFloat(pixels) / 1024, y: CGFloat(pixels) / 1024)
    draw()
    NSGraphicsContext.restoreGraphicsState()
    return bitmap.representation(using: .png, properties: [:])!
}

var images: [[String: String]] = []
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let name = scale == 1 ? "icon_\(size)x\(size).png" : "icon_\(size)x\(size)@2x.png"
        try png(pixels: size * scale).write(to: destination.appendingPathComponent(name))
        images.append(["filename": name, "idiom": "mac", "scale": "\(scale)x", "size": "\(size)x\(size)"])
    }
}
let contents: [String: Any] = ["images": images, "info": ["author": "xcode", "version": 1]]
let json = try JSONSerialization.data(withJSONObject: contents, options: [.prettyPrinted, .sortedKeys])
try json.write(to: destination.appendingPathComponent("Contents.json"))
print("Wrote \(images.count) icons to \(destination.lastPathComponent)")
