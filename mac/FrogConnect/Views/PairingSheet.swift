import AppKit
import ConnectCore
import CoreImage.CIFilterBuiltins
import SwiftUI

/// Shows the pairing code until a phone scans it, then says it worked.
struct PairingSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            switch model.link.pairing.state {
            case .showing(let expiresAt): ShowingCode(expiresAt: expiresAt)
            case .paired(let name): Paired(phoneName: name)
            case .expired: Expired()
            case .idle: ProgressView().frame(width: 200, height: 120)
            }
        }
        .padding(24)
    }
}

private struct ShowingCode: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let expiresAt: Date

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack(alignment: .top, spacing: 24) {
                Group {
                    if let url = model.link.pairingURL {
                        QRCodeImage(text: url)
                    } else {
                        ProgressView("Making a code…")
                            .frame(width: 244, height: 244)
                    }
                }
                VStack(alignment: .leading, spacing: 14) {
                    Text("Pair a Phone").font(.title2.bold())
                    if model.permissionsUndetermined {
                        Label("macOS will ask to let Frog Connect use Bluetooth and the local network. Allow both so your phone can find this Mac.",
                              systemImage: "info.circle")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Step(number: 1, text: "Open Frog Companion on your Android phone.")
                    Step(number: 2, text: "Tap Scan pairing code and point it at this code.")
                    Step(number: 3, text: "Keep the phone on the same Wi-Fi, or nearby with Bluetooth on.")
                    if model.link.pairingURL != nil, model.link.pairingHosts.isEmpty {
                        Label("No Wi-Fi address found; your phone can still connect over Bluetooth.", systemImage: "wifi.slash")
                            .font(.callout)
                            .foregroundStyle(.orange)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer(minLength: 0)
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text("Waiting for your phone…").foregroundStyle(.secondary)
                    }
                    .accessibilityElement(children: .combine)
                    Countdown(expiresAt: expiresAt, now: model.link.now)
                }
                .frame(width: 280, alignment: .leading)
            }
            Text("The code holds a one-time key. Don't share pictures of it.")
                .font(.footnote)
                .foregroundStyle(.secondary)
            HStack {
                #if DEBUG
                if let url = model.link.pairingURL {
                    Button("Copy Pairing Link") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(url, forType: .string)
                    }
                }
                #endif
                Spacer()
                Button("Cancel") { dismiss() }
                    .keyboardShortcut(.cancelAction)
            }
        }
        .fixedSize()
    }
}

private struct Step: View {
    let number: Int
    let text: LocalizedStringKey

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("\(number)")
                .font(.callout.monospacedDigit().weight(.semibold))
                .frame(width: 20, height: 20)
                .background(.quaternary, in: Circle())
                .accessibilityHidden(true)
            Text(text)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

private struct Countdown: View {
    let expiresAt: Date
    let now: @Sendable () -> Date

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            let remaining = max(0, Int(expiresAt.timeIntervalSince(now()).rounded(.up)))
            Text("Code expires in \(remaining / 60):\(String(format: "%02d", remaining % 60))")
                .font(.callout.monospacedDigit())
                .foregroundStyle(.secondary)
        }
    }
}

private struct Paired: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var bounce = false
    let phoneName: String

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 56))
                .foregroundStyle(.green)
                .symbolEffect(.bounce, value: bounce)
                .accessibilityHidden(true)
            Text("\(phoneName) is paired").font(.title2.bold())
            Text("Copies and files now move between this Mac and your phone.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Button("Done") { dismiss() }
                .keyboardShortcut(.defaultAction)
                .controlSize(.large)
                .padding(.top, 8)
        }
        .frame(width: 360)
        .onAppear { if !reduceMotion { bounce.toggle() } }
    }
}

private struct Expired: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "clock.badge.exclamationmark")
                .font(.system(size: 44))
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
            Text("This code expired.").font(.title3.bold())
            Text("Codes last ten minutes. Make a new one when your phone is ready.")
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            HStack {
                Button("Close") { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Button("New Code", action: model.newPairingCode)
                    .keyboardShortcut(.defaultAction)
            }
            .padding(.top, 8)
        }
        .frame(width: 360)
    }
}

/// The pairing code, black on white in light and dark mode, drawn without smoothing.
struct QRCodeImage: View {
    let text: String
    @State private var image: CGImage?

    var body: some View {
        ZStack {
            if let image {
                Image(decorative: image, scale: 1)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
            } else {
                ProgressView()
            }
        }
        .frame(width: 220, height: 220)
        .padding(12)
        .background(.white, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .environment(\.colorScheme, .light)
        .accessibilityElement()
        .accessibilityLabel("Pairing code")
        .accessibilityHint("Scan with Frog Companion on your phone")
        .task(id: text) { image = await QRCode.image(for: text) }
    }
}

nonisolated enum QRCode {
    /// Made off the main thread, at eight pixels per module.
    @concurrent
    static func image(for text: String) async -> CGImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: 8, y: 8))
        return CIContext(options: [.useSoftwareRenderer: false]).createCGImage(scaled, from: scaled.extent)
    }
}
