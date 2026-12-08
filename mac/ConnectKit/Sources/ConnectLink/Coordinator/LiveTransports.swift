public import ConnectCore
import Foundation

/// One running set of transports. The link makes a set when it needs one (a phone is paired, or the
/// pairing sheet is open) and stops it when it no longer does; a new set starts only after the stopped one
/// has let go of the TCP port.
@MainActor
public protocol LinkTransports: AnyObject {
    func start()
    /// Stops everything; returns once the listener has released its port.
    func stop() async
}

/// Where a set of transports reports, on the main queue and in order. Every set gets its own generation;
/// the link drops what a set reports after it was stopped, so a late event from an old listener cannot
/// overwrite the state of the set that replaced it.
public struct TransportEvents: Sendable {
    public let generation: Int
    weak var link: PhoneLink?

    init(generation: Int, link: PhoneLink) {
        self.generation = generation
        self.link = link
    }

    public func listener(_ state: ListenerState, portTaken: Bool) { hop { $0.listenerChanged(state, portTaken: portTaken) } }
    public func bluetooth(_ availability: BluetoothAvailability) { hop { $0.bluetoothChanged(availability) } }
    public func serviceName(_ name: String?) { hop { $0.serviceRegistered(name) } }
    public func servers(_ servers: [DiscoveredServer]) { hop { $0.serversChanged(servers) } }
    public func networkChanged() { hop { $0.networkChanged() } }
    public func accept(_ pipe: any BytePipe) {
        hop { $0.accept(pipe) } orElse: { pipe.close() }
    }

    private func hop(_ work: @escaping @MainActor @Sendable (PhoneLink) -> Void,
                     orElse dropped: @escaping @Sendable () -> Void = {}) {
        DispatchQueue.main.async {
            MainActor.assumeIsolated {
                if let link, link.isCurrentTransports(generation) { work(link) } else { dropped() }
            }
        }
    }
}

/// The real transports: the TCP listener with its Bonjour advert, the Bluetooth peripheral, the network
/// watch and the conflict browser. Each runs on its own queue.
@MainActor
final class LiveTransports: LinkTransports {
    private let tcp: TCPServer
    private let bluetooth: BluetoothPeripheral
    private let network: NetworkWatcher
    private let browser: ServiceBrowser
    private var starting: Task<Void, Never>?

    init(macID: UUID, events: TransportEvents) {
        tcp = TCPServer(macID: macID) { event in
            switch event {
            case let .state(state, taken): events.listener(state, portTaken: taken)
            case let .serviceName(name): events.serviceName(name)
            case let .pipe(pipe): events.accept(pipe)
            }
        }
        bluetooth = BluetoothPeripheral { event in
            switch event {
            case let .availability(availability): events.bluetooth(availability)
            case let .pipe(pipe): events.accept(pipe)
            }
        }
        let tcp = self.tcp
        network = NetworkWatcher {
            events.networkChanged()
            Task { await tcp.retryIfFailed() }
        }
        browser = ServiceBrowser { servers in events.servers(servers) }
    }

    func start() {
        let tcp = self.tcp, bluetooth = self.bluetooth
        starting = Task {
            await tcp.start()
            await bluetooth.start()
        }
        network.start()
        browser.start()
    }

    func stop() async {
        // A start still on its way would otherwise run after the stop and leave a listener behind.
        await starting?.value
        network.stop()
        browser.stop()
        async let tcpStopped: Void = tcp.stop()
        async let bluetoothStopped: Void = bluetooth.stop()
        _ = await (tcpStopped, bluetoothStopped)
    }
}
