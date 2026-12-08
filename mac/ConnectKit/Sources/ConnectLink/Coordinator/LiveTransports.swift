import ConnectCore
import Foundation

/// The real transports of a running link: the TCP listener with its Bonjour advert, the Bluetooth
/// peripheral, the network watch and the conflict browser. Each runs on its own queue; their events
/// reach the link on the main queue, in order.
@MainActor
final class LiveTransports {
    private let tcp: TCPServer
    private let bluetooth: BluetoothPeripheral
    private let network: NetworkWatcher
    private let browser: ServiceBrowser

    init(macID: UUID, link: PhoneLink) {
        let hop = MainHop(link: link)
        tcp = TCPServer(macID: macID) { event in
            switch event {
            case let .state(state, taken): hop.run { $0.listenerChanged(state, portTaken: taken) }
            case let .serviceName(name): hop.run { $0.serviceRegistered(name) }
            case let .pipe(pipe): hop.run { $0.accept(pipe) }
            }
        }
        bluetooth = BluetoothPeripheral { event in
            switch event {
            case let .availability(availability): hop.run { $0.bluetoothChanged(availability) }
            case let .pipe(pipe): hop.run { $0.accept(pipe) }
            }
        }
        let tcp = self.tcp
        network = NetworkWatcher {
            hop.run { $0.networkChanged() }
            Task { await tcp.retryIfFailed() }
        }
        browser = ServiceBrowser { servers in hop.run { $0.serversChanged(servers) } }
    }

    func start() {
        let tcp = self.tcp, bluetooth = self.bluetooth
        Task { await tcp.start() }
        Task { await bluetooth.start() }
        network.start()
        browser.start()
    }

    func stop() {
        let tcp = self.tcp, bluetooth = self.bluetooth
        Task { await tcp.stop() }
        Task { await bluetooth.stop() }
        network.stop()
        browser.stop()
    }
}

/// Runs work on the main queue, in the order asked, while the link still exists.
private struct MainHop: Sendable {
    weak var link: PhoneLink?

    func run(_ work: @escaping @MainActor @Sendable (PhoneLink) -> Void) {
        DispatchQueue.main.async {
            MainActor.assumeIsolated {
                if let link { work(link) }
            }
        }
    }
}
