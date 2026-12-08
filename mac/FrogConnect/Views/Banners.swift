import ConnectCore
import ConnectLink
import SwiftUI

/// A note at the top of the window about something that keeps the phone from working, with what to do.
struct Banner: Identifiable {
    let id: String
    let symbol: String
    let message: String
    var actionTitle: String?
    var action: (() -> Void)?

    static func current(_ model: AppModel) -> [Banner] {
        let link = model.link
        var banners: [Banner] = []
        if let conflict = link.conflict {
            banners.append(Banner(id: "conflict", symbol: "exclamationmark.triangle.fill", message: conflict.message))
        }
        for phone in link.phones {
            switch link.keyProblems[phone.id] {
            case .unreadable(let error):
                banners.append(Banner(id: "key-\(phone.id)", symbol: "key.slash",
                                      message: String(localized: "The pairing key for \(phone.name) couldn't be read, so it can't connect. \(error.localizedDescription)"),
                                      actionTitle: String(localized: "Try Again"), action: model.retryKeys))
            case .missing:
                banners.append(Banner(id: "key-\(phone.id)", symbol: "key.slash",
                                      message: String(localized: "The pairing key for \(phone.name) is missing from the Keychain. Unpair it, then pair it again.")))
            case nil:
                break
            }
        }
        switch link.listener {
        case .localNetworkDenied:
            banners.append(Banner(id: "network", symbol: "wifi.exclamationmark",
                                  message: String(localized: "Local Network access is off for Frog Connect, so your phone can't reach this Mac over Wi-Fi."),
                                  actionTitle: String(localized: "Open System Settings"), action: { SystemSettingsPane.localNetwork.open() }))
        case .failed(let reason):
            banners.append(Banner(id: "listener", symbol: "wifi.exclamationmark",
                                  message: String(localized: "Wi-Fi connections aren't available right now (\(reason)). Frog Connect keeps trying.")))
        default:
            break
        }
        if let note = link.bluetooth.note {
            var banner = Banner(id: "bluetooth", symbol: "antenna.radiowaves.left.and.right.slash", message: note)
            if link.bluetooth != .unsupported {
                let pane: SystemSettingsPane = link.bluetooth == .unauthorized ? .bluetoothPrivacy : .bluetooth
                banner.actionTitle = String(localized: "Open System Settings")
                banner.action = { pane.open() }
            }
            banners.append(banner)
        }
        if model.pasteboardNeedsPermission, !link.phones.isEmpty {
            banners.append(Banner(id: "pasteboard", symbol: "doc.on.clipboard",
                                  message: String(localized: "To send copies automatically, allow Frog Connect to paste from other apps in System Settings → Privacy & Security."),
                                  actionTitle: String(localized: "Open System Settings"), action: { SystemSettingsPane.pasteboard.open() }))
        }
        if let error = link.lastError {
            banners.append(Banner(id: "error", symbol: "exclamationmark.circle", message: error))
        }
        return banners
    }
}

struct BannerSection: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let banners = Banner.current(model)
        if !banners.isEmpty {
            Section {
                ForEach(banners) { banner in
                    HStack(alignment: .firstTextBaseline, spacing: 10) {
                        Image(systemName: banner.symbol)
                            .foregroundStyle(.orange)
                            .accessibilityHidden(true)
                        Text(banner.message)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 8)
                        if let title = banner.actionTitle, let action = banner.action {
                            Button(title, action: action)
                        }
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
    }
}
