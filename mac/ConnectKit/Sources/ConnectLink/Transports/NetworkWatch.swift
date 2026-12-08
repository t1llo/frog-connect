public import ConnectCore
import Foundation
import Network
import os
import SystemConfiguration

/// Calls back when the set of usable network interfaces changes: new addresses for a pairing code on
/// screen, and a retry for a listener that failed.
final class NetworkWatcher: Sendable {
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "frog-connect.path", qos: .utility)

    init(onChange: @escaping @Sendable () -> Void) {
        monitor.pathUpdateHandler = { _ in onChange() }
    }

    func start() { monitor.start(queue: queue) }
    func stop() { monitor.cancel() }
}

/// Sees every `_frogcompanion._tcp` service with its TXT `id`, to notice a second phone server on this
/// Mac (the Frog app's Phone feature). Only runs while the transports run.
final class ServiceBrowser: Sendable {
    private let browser: NWBrowser
    private let queue = DispatchQueue(label: "frog-connect.browse", qos: .utility)

    init(onChange: @escaping @Sendable ([DiscoveredServer]) -> Void) {
        let parameters = NWParameters()
        parameters.includePeerToPeer = false
        browser = NWBrowser(for: .bonjourWithTXTRecord(type: CompanionProtocol.bonjourType, domain: nil), using: parameters)
        browser.browseResultsChangedHandler = { results, _ in
            let servers = results.compactMap { result -> DiscoveredServer? in
                guard case let .service(name, _, _, _) = result.endpoint else { return nil }
                var id: String?
                if case let .bonjour(txt) = result.metadata { id = txt[CompanionProtocol.bonjourTXTKey] }
                return DiscoveredServer(name: name, txtID: id)
            }
            onChange(servers)
        }
    }

    func start() { browser.start(queue: queue) }
    func stop() { browser.cancel() }
}

/// This Mac's name as people see it, without the DNS lookup `Host.current()` can block on.
public enum ComputerName {
    public static func current() -> String {
        (SCDynamicStoreCopyComputerName(nil, nil) as String?).flatMap { $0.isEmpty ? nil : $0 } ?? "Mac"
    }
}

/// Looks at the Frog Companion servers on the network for a moment: before Move from Frog, to see whether
/// Frog still answers for the Mac ID about to be taken over.
public enum BonjourProbe {
    public static func servers(for duration: Duration = .seconds(2)) async -> [DiscoveredServer] {
        let found = OSAllocatedUnfairLock(initialState: [DiscoveredServer]())
        let browser = ServiceBrowser { servers in found.withLock { $0 = servers } }
        browser.start()
        try? await Task.sleep(for: duration)
        browser.stop()
        return found.withLock { $0 }
    }
}
