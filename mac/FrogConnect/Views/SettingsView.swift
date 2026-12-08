import AppKit
import ConnectCore
import ConnectLink
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        Form {
            Section("General") {
                Toggle("Open at login", isOn: Binding(get: { model.login.enabled }, set: model.setOpenAtLogin))
                if let note = model.login.note {
                    Note(text: note) {
                        if model.login.needsApproval {
                            Button("Open System Settings", action: LoginItem.openSystemSettings)
                        }
                    }
                }
            }

            Section("Clipboard") {
                Toggle(isOn: $model.autoSend) {
                    Text("Send copies from this Mac automatically")
                    Text("Text and images go to your connected phone as you copy them. Passwords, keys and copies apps mark as private stay on this Mac.")
                }
                .disabled(model.link.phones.isEmpty)
                if model.link.phones.isEmpty {
                    Text("Pair a phone first.").foregroundStyle(.secondary)
                }
                Toggle(isOn: $model.receiveToClipboard) {
                    Text("Put copies from your phone on this Mac's clipboard")
                    Text("When off, they wait in Recent.")
                }
                if model.pasteboardNeedsPermission {
                    Note(text: "To send copies automatically, allow Frog Connect to paste from other apps in System Settings → Privacy & Security.") {
                        Button("Open System Settings", action: SystemSettingsPane.pasteboard.open)
                    }
                }
            }

            Section("Files") {
                LabeledContent("Save received files to") {
                    HStack(spacing: 6) {
                        Image(nsImage: NSWorkspace.shared.icon(forFile: model.saveFolder.path))
                            .resizable()
                            .frame(width: 16, height: 16)
                            .accessibilityHidden(true)
                        Text(FileManager.default.displayName(atPath: model.saveFolder.path))
                    }
                }
                HStack {
                    Button("Choose…", action: model.chooseSaveFolder)
                    Button("Show in Finder") { NSWorkspace.shared.open(model.saveFolder) }
                    if model.preferences.saveFolderBookmark != nil {
                        Button("Use Downloads", action: model.useDownloads)
                    }
                }
                if let note = model.saveFolderNote {
                    Note(text: note) { EmptyView() }
                }
            }

            Section("Notifications") {
                Toggle("Notify when a file arrives", isOn: $model.notifyOnFile)
                if model.notificationsDenied {
                    Note(text: "Notifications are off for Frog Connect.") {
                        Button("Open System Settings", action: SystemSettingsPane.notifications.open)
                    }
                }
            }

            Section("Phones") {
                if model.link.phones.isEmpty {
                    Text("No phone paired.").foregroundStyle(.secondary)
                }
                ForEach(model.link.phones) { phone in
                    PhoneSettingsRow(phone: phone) { model.unpair(phone.id) }
                }
                Button(model.link.phones.isEmpty ? "Pair a Phone…" : "Pair Another Phone…", action: model.pairPhone)
            }

            Section("About") {
                LabeledContent("Frog Connect", value: AppPaths.version)
                Text("Open source under the MIT License.")
                    .foregroundStyle(.secondary)
                HStack(spacing: 16) {
                    Link("Source code", destination: AppPaths.repository)
                    Link("Protocol", destination: AppPaths.protocolSpec)
                }
                if case .listening(_, true) = model.link.listener {
                    Text("Port 47321 is in use; phones find this Mac through Bonjour.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .formStyle(.grouped)
        .frame(minWidth: 460, minHeight: 360)
    }
}

private struct PhoneSettingsRow: View {
    let phone: PairedPhone
    let unpair: () -> Void
    @State private var confirming = false

    var body: some View {
        LabeledContent {
            Button("Unpair…") { confirming = true }
        } label: {
            Text(phone.name)
            Text("Paired \(phone.pairedAt, format: .dateTime.day().month().year())")
        }
        .confirmationDialog("Unpair \(phone.name)?", isPresented: $confirming) {
            Button("Unpair", role: .destructive, action: unpair)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your phone will need to scan a new code to connect to this Mac again.")
        }
    }
}

private struct Note<Action: View>: View {
    let text: LocalizedStringKey
    @ViewBuilder let action: Action

    init(text: String, @ViewBuilder action: () -> Action) {
        self.text = LocalizedStringKey(text)
        self.action = action()
    }

    init(text: LocalizedStringKey, @ViewBuilder action: () -> Action) {
        self.text = text
        self.action = action()
    }

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Image(systemName: "exclamationmark.circle")
                .foregroundStyle(.orange)
                .accessibilityHidden(true)
            Text(text)
                .font(.callout)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 8)
            action
        }
    }
}
