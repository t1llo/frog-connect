import SwiftUI

/// Takes over the phone paired in the Frog app, so it reconnects without a new code.
struct MoveFromFrogSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Move Your Phone from Frog").font(.title2.bold())
            if let legacy = model.legacy, !legacy.phones.isEmpty {
                Text("Frog Connect takes over the pairing of \(ListFormatter.localizedString(byJoining: legacy.phones.map(\.name))). Your phone reconnects without scanning a new code.")
                    .fixedSize(horizontal: false, vertical: true)
            }
            VStack(alignment: .leading, spacing: 8) {
                Text("1. Turn off Phone in Frog (Frog → Features → Phone).")
                Text("2. Click Move.")
                Text("3. macOS asks to let Frog Connect use the pairing key Frog stored: click Allow.")
            }
            .fixedSize(horizontal: false, vertical: true)
            status
            HStack {
                Spacer()
                if case .done = model.move {
                    Button("Done") { dismiss() }
                        .keyboardShortcut(.defaultAction)
                } else {
                    Button("Cancel") { dismiss() }
                        .keyboardShortcut(.cancelAction)
                        .disabled(model.move.isBusy)
                    Button("Move", action: model.moveFromFrog)
                        .keyboardShortcut(.defaultAction)
                        .disabled(model.move.isBusy || model.legacy == nil)
                }
            }
        }
        .padding(24)
        .frame(width: 440)
    }

    @ViewBuilder private var status: some View {
        switch model.move {
        case .idle:
            EmptyView()
        case .checking:
            ProgressRow(text: "Checking that Phone in Frog is off…")
        case .moving:
            ProgressRow(text: "Moving your phone…")
        case .done(let message):
            Label(message, systemImage: "checkmark.circle.fill")
                .foregroundStyle(.green)
        case .failed(let message):
            Label(message, systemImage: "exclamationmark.triangle.fill")
                .foregroundStyle(.orange)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

private struct ProgressRow: View {
    let text: LocalizedStringKey

    var body: some View {
        HStack(spacing: 8) {
            ProgressView().controlSize(.small)
            Text(text).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }
}
