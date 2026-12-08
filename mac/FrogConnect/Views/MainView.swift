import ConnectCore
import ConnectLink
import SwiftUI

/// The main window: notes that need action, the phones, sending, and what moved recently.
struct MainView: View {
    @Environment(AppModel.self) private var model
    @State private var dropTargeted = false

    var body: some View {
        @Bindable var model = model
        Group {
            if !model.link.isLoaded {
                ProgressView("Loading…")
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if model.link.phones.isEmpty {
                EmptyStateView()
            } else {
                PhonesForm(dropTargeted: dropTargeted)
            }
        }
        .frame(minWidth: 460, minHeight: 480)
        .dropDestination(for: URL.self) { urls, _ in
            guard model.canSend else { return false }
            model.sendFiles(urls.filter(\.isFileURL), fromMenu: false)
            return true
        } isTargeted: { targeted in
            dropTargeted = targeted && model.canSend
        }
        .sheet(isPresented: $model.showsPairingSheet, onDismiss: model.pairingSheetClosed) {
            PairingSheet().environment(model)
        }
        .sheet(isPresented: $model.showsMoveSheet) {
            MoveFromFrogSheet().environment(model)
        }
    }
}

private struct PhonesForm: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let dropTargeted: Bool

    var body: some View {
        Form {
            BannerSection()
            Section {
                ForEach(model.link.phones) { phone in
                    PhoneRow(phone: phone, state: model.link.state(of: phone.id), keyProblem: model.link.keyProblems[phone.id]) {
                        model.unpair(phone.id)
                    }
                }
                Button("Pair Another Phone…", action: model.pairPhone)
            } header: {
                Text("Phones")
            }
            SendSection(dropTargeted: dropTargeted)
            if !model.link.recents.items.isEmpty {
                RecentSection()
                    .transition(reduceMotion ? .identity : .opacity)
            }
        }
        .formStyle(.grouped)
        .animation(reduceMotion ? nil : .default, value: model.link.recents.items.isEmpty)
    }
}

private struct SendSection: View {
    @Environment(AppModel.self) private var model
    let dropTargeted: Bool

    var body: some View {
        Section {
            LabeledContent {
                Button("Send") { model.sendClipboard(fromMenu: false) }
                    .disabled(!model.canSend)
            } label: {
                Text("Clipboard")
                Text("Text, an image, or files copied in Finder")
            }
            LabeledContent {
                Button("Choose…") { model.chooseFilesToSend(fromMenu: false) }
                    .disabled(!model.canSend)
            } label: {
                Text("Files")
                Text("Up to 200 MB each, or drop files on this window")
            }
            if let result = model.sendResult {
                Label(result.message, systemImage: result.succeeded ? "checkmark.circle" : "exclamationmark.circle")
                    .foregroundStyle(result.succeeded ? AnyShapeStyle(.secondary) : AnyShapeStyle(.orange))
            } else if !model.canSend {
                Text("Your phone needs to be connected to send.")
                    .foregroundStyle(.secondary)
            }
        } header: {
            Text("Send")
        }
        .listRowBackground(dropTargeted ? Color.accentColor.opacity(0.12) : nil)
    }
}

private struct RecentSection: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Section {
            ForEach(model.link.recents.items) { item in
                RecentRow(item: item)
            }
        } header: {
            HStack {
                Text("Recent")
                Spacer()
                Button("Clear") { model.link.clearRecents() }
                    .buttonStyle(.link)
                    .font(.callout)
            }
        }
    }
}

/// One paired phone: how it is reached right now, and Unpair.
struct PhoneRow: View {
    let phone: PairedPhone
    let state: PhoneConnectionState
    var keyProblem: KeyProblem?
    let unpair: () -> Void
    @State private var confirming = false

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "iphone")
                .font(.title2)
                .foregroundStyle(.secondary)
                .frame(width: 32, height: 32)
                .background(.quaternary, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                Text(phone.name).font(.headline)
                HStack(spacing: 6) {
                    Circle().fill(dotColor).frame(width: 7, height: 7)
                    Text(statusText)
                }
                .font(.subheadline)
                .foregroundStyle(keyProblem == nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.orange))
                Text("Paired \(phone.pairedAt, format: .relative(presentation: .named))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                if state == .bluetooth {
                    Text("Large files wait for Wi-Fi.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer()
            Menu {
                Button("Unpair…", role: .destructive) { confirming = true }
            } label: {
                Image(systemName: "ellipsis.circle")
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .fixedSize()
            .help("More")
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilityText)
        .accessibilityAction(named: "Unpair") { confirming = true }
        .confirmationDialog("Unpair \(phone.name)?", isPresented: $confirming) {
            Button("Unpair", role: .destructive, action: unpair)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Your phone will need to scan a new code to connect to this Mac again.")
        }
    }

    /// How the phone is reached; a phone whose key can't be read can't connect at all.
    private var statusText: String {
        switch keyProblem {
        case .unreadable: String(localized: "Can't connect: pairing key not readable")
        case .missing: String(localized: "Can't connect: pairing key missing")
        case nil: state.label
        }
    }

    private var dotColor: Color {
        if keyProblem != nil { return .orange }
        return switch state {
        case .wifi, .bluetooth: .green
        case .connecting: .orange
        case .offline: .secondary
        }
    }

    private var accessibilityText: String {
        let paired = phone.pairedAt.formatted(.relative(presentation: .named))
        return "\(phone.name), \(statusText.lowercased()), paired \(paired)"
    }
}

/// One item sent or received.
struct RecentRow: View {
    @Environment(AppModel.self) private var model
    let item: RecentItem

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: item.direction == .sent ? "arrow.up.right" : "arrow.down.left")
                .foregroundStyle(.secondary)
                .frame(width: 14)
            Image(systemName: kindSymbol)
                .foregroundStyle(.secondary)
                .frame(width: 18)
            VStack(alignment: .leading, spacing: 1) {
                Text(item.title)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text("\(item.statusText) · \(item.date, format: .dateTime.hour().minute())")
                    .font(.caption)
                    .foregroundStyle(item.needsAttention ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary))
            }
            Spacer(minLength: 8)
            if let url = item.fileURL, item.direction == .received {
                Button("Show in Finder") { model.reveal(url) }
                    .controlSize(.small)
            }
            if item.text != nil {
                Button("Copy") { model.copyRecent(item.id) }
                    .controlSize(.small)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilityText)
    }

    private var kindSymbol: String {
        switch item.kind {
        case .text: "text.alignleft"
        case .image: "photo"
        case .file: "doc"
        }
    }

    private var accessibilityText: String {
        let time = item.date.formatted(date: .omitted, time: .shortened)
        let kind = switch item.kind {
        case .text: String(localized: "text")
        case .image: String(localized: "image")
        case .file: String(localized: "file")
        }
        let what = item.direction == .sent ? String(localized: "Sent \(kind)") : String(localized: "Received \(kind)")
        return "\(what), \(item.statusText) at \(time): \(item.title)"
    }
}

/// Shown until a phone is paired.
private struct EmptyStateView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack(spacing: 0) {
            if hasBanners {
                Form { BannerSection() }
                    .formStyle(.grouped)
                    .scrollDisabled(true)
                    .frame(maxHeight: 180)
            }
            ContentUnavailableView {
                Label("Connect your Android phone", systemImage: "iphone.radiowaves.left.and.right")
            } description: {
                Text("Install Frog Companion on your phone, then scan a code. Copies and files move both ways, end-to-end encrypted.")
            } actions: {
                VStack(spacing: 12) {
                    Button("Pair a Phone…", action: model.pairPhone)
                        .buttonStyle(.borderedProminent)
                        .controlSize(.large)
                        .keyboardShortcut(.defaultAction)
                    if model.legacy != nil {
                        Button("Already paired in Frog? Move your phone over…", action: model.showMoveSheet)
                            .buttonStyle(.link)
                    }
                }
            }
        }
    }

    private var hasBanners: Bool { !Banner.current(model).isEmpty }
}
