public import ConnectCore
@preconcurrency import CoreBluetooth
public import Foundation
import os

/// The byte stream with the one phone subscribed to tx.
///
/// `@unchecked Sendable`: its mutable state (closed flag, last byte time, outgoing bytes) sits behind a
/// lock; the peripheral it pumps through is an actor.
public final class BLEPipe: BytePipe, @unchecked Sendable {
    public let transport = CompanionTransport.bluetooth
    public let incoming: AsyncStream<Data>

    private let continuation: AsyncStream<Data>.Continuation
    private let peripheral: BluetoothPeripheral
    private let state: OSAllocatedUnfairLock<State>

    private struct State {
        var closed = false
        var lastByteAt = Date()
        var outgoing = CompanionByteQueue()
    }

    init(peripheral: BluetoothPeripheral) {
        self.peripheral = peripheral
        state = OSAllocatedUnfairLock(initialState: State())
        (incoming, continuation) = AsyncStream.makeStream(of: Data.self)
    }

    public var lastByteAt: Date { state.withLock { $0.lastByteAt } }
    public var isClosed: Bool { state.withLock { $0.closed } }

    public func send(_ data: Data) {
        let open = state.withLock { state -> Bool in
            guard !state.closed else { return false }
            state.outgoing.append(data)
            return true
        }
        if open { peripheral.schedulePump() }
    }

    /// Ends the stream. Bytes already queued (such as `unpair`) still go out.
    public func close() {
        let first = state.withLock { state -> Bool in
            guard !state.closed else { return false }
            state.closed = true
            return true
        }
        guard first else { return }
        continuation.finish()
        peripheral.schedulePump()
    }

    /// Drops what was not sent yet, as when Bluetooth goes off or another phone subscribes.
    func abandon() {
        state.withLock { $0.outgoing.removeAll() }
        close()
    }

    /// A write from the phone, on the Bluetooth queue.
    func deliver(_ data: Data) {
        let open = state.withLock { state -> Bool in
            guard !state.closed else { return false }
            state.lastByteAt = Date()
            return true
        }
        if open { continuation.yield(data) }
    }

    func peekOutgoing(max: Int) -> Data? {
        state.withLock { $0.outgoing.count > 0 ? $0.outgoing.peek(upTo: max) : nil }
    }

    func consumeOutgoing(_ count: Int) {
        state.withLock { $0.outgoing.skip(count) }
    }

    var isDrained: Bool { state.withLock { $0.outgoing.count == 0 } }
}

/// The Mac as a Bluetooth LE peripheral with the Frog Companion service: the phone writes rx, the Mac
/// notifies tx. The manager, and with it the Bluetooth permission prompt, exists only while the
/// transports run. Its queue is this actor's executor; the delegate enters it with `assumeIsolated`.
public actor BluetoothPeripheral {
    public enum Event: Sendable {
        case availability(BluetoothAvailability)
        case pipe(BLEPipe)
    }

    nonisolated let queue = DispatchSerialQueue(label: "frog-connect.bluetooth", qos: .userInitiated)
    public nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }

    private let onEvent: @Sendable (Event) -> Void
    private var manager: CBPeripheralManager?
    private var proxy: PeripheralDelegate?
    private var txCharacteristic: CBMutableCharacteristic?
    private var serviceAdded = false
    private var current: (pipe: BLEPipe, central: CBCentral)?
    private var availability = BluetoothAvailability.unknown
    private static let log = Logger(subsystem: "frog-connect", category: "bluetooth")

    private let serviceUUID = CBUUID(string: CompanionProtocol.bleServiceUUID)
    private let rxUUID = CBUUID(string: CompanionProtocol.bleRxUUID)
    private let txUUID = CBUUID(string: CompanionProtocol.bleTxUUID)

    public init(onEvent: @escaping @Sendable (Event) -> Void) {
        self.onEvent = onEvent
    }

    public func start() {
        guard manager == nil else { return }
        let proxy = PeripheralDelegate(owner: self)
        self.proxy = proxy
        manager = CBPeripheralManager(delegate: proxy, queue: queue, options: nil)
    }

    public func stop() {
        current?.pipe.abandon()
        current = nil
        if let manager {
            if manager.isAdvertising { manager.stopAdvertising() }
            manager.removeAllServices()
            manager.delegate = nil
        }
        manager = nil
        proxy = nil
        txCharacteristic = nil
        serviceAdded = false
        setAvailability(.unknown)
    }

    nonisolated func schedulePump() {
        queue.async { [weak self] in
            self?.assumeIsolated { peripheral in peripheral.pump() }
        }
    }

    /// Sends as many chunks as the stack takes; `peripheralManagerIsReady` resumes it.
    private func pump() {
        guard let (pipe, central) = current else { return }
        if let manager, let tx = txCharacteristic {
            let chunkSize = min(CompanionProtocol.maxBluetoothChunk, max(20, central.maximumUpdateValueLength))
            while let chunk = pipe.peekOutgoing(max: chunkSize) {
                guard manager.updateValue(chunk, for: tx, onSubscribedCentrals: [central]) else { return }
                pipe.consumeOutgoing(chunk.count)
            }
        }
        if pipe.isClosed, pipe.isDrained || txCharacteristic == nil { current = nil }
    }

    private func setUpService() {
        guard let manager, !serviceAdded else { return }
        let rx = CBMutableCharacteristic(type: rxUUID, properties: [.write], value: nil, permissions: [.writeable])
        let tx = CBMutableCharacteristic(type: txUUID, properties: [.notify], value: nil, permissions: [.readable])
        let service = CBMutableService(type: serviceUUID, primary: true)
        service.characteristics = [rx, tx]
        txCharacteristic = tx
        serviceAdded = true
        manager.add(service)
    }

    private func startAdvertising() {
        guard let manager, manager.state == .poweredOn, !manager.isAdvertising else { return }
        manager.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [serviceUUID],
                                  CBAdvertisementDataLocalNameKey: CompanionProtocol.bleLocalName])
    }

    private func setAvailability(_ value: BluetoothAvailability) {
        guard availability != value else { return }
        availability = value
        onEvent(.availability(value))
    }

    private func resetAfterPowerLoss() {
        current?.pipe.abandon()
        current = nil
        serviceAdded = false
        txCharacteristic = nil
    }

    // MARK: Delegate, entered on the queue

    fileprivate func didUpdateState(_ peripheral: CBPeripheralManager) {
        guard peripheral === manager else { return }
        switch peripheral.state {
        case .poweredOn: setAvailability(.on); setUpService()
        case .poweredOff: setAvailability(.off); resetAfterPowerLoss()
        case .unauthorized: setAvailability(.unauthorized); resetAfterPowerLoss()
        case .unsupported: setAvailability(.unsupported)
        default: setAvailability(.unknown)
        }
    }

    fileprivate func didAdd(error: (any Error)?) {
        if let error {
            Self.log.error("Bluetooth service failed: \(error.localizedDescription, privacy: .public)")
            serviceAdded = false
            return
        }
        startAdvertising()
    }

    fileprivate func didSubscribe(_ peripheral: CBPeripheralManager, central: CBCentral, characteristic: CBCharacteristic) {
        guard characteristic.uuid == txUUID else { return }
        // A new subscription resets the stream; one phone at a time.
        current?.pipe.abandon()
        peripheral.setDesiredConnectionLatency(.low, for: central)
        let pipe = BLEPipe(peripheral: self)
        current = (pipe, central)
        onEvent(.pipe(pipe))
    }

    fileprivate func didUnsubscribe(central: CBCentral, characteristic: CBCharacteristic) {
        guard characteristic.uuid == txUUID, let (pipe, subscribed) = current, subscribed.identifier == central.identifier else { return }
        pipe.abandon()
        current = nil
    }

    fileprivate func didReceiveWrite(_ peripheral: CBPeripheralManager, requests: [CBATTRequest]) {
        guard let first = requests.first else { return }
        // Only the subscribed phone may write, only to rx, and only from offset 0.
        let subscribed = current?.central.identifier
        let valid = requests.allSatisfy { $0.characteristic.uuid == rxUUID && $0.offset == 0 && $0.central.identifier == subscribed }
        guard valid, let pipe = current?.pipe, !pipe.isClosed else {
            peripheral.respond(to: first, withResult: .writeNotPermitted)
            return
        }
        peripheral.respond(to: first, withResult: .success)
        for request in requests { if let value = request.value, !value.isEmpty { pipe.deliver(value) } }
    }

    fileprivate func readyToUpdate() {
        pump()
    }
}

/// CoreBluetooth wants an NSObject delegate; this one forwards each call into the actor, which runs on
/// the same queue the manager calls back on.
private final class PeripheralDelegate: NSObject, CBPeripheralManagerDelegate, @unchecked Sendable {
    weak var owner: BluetoothPeripheral?

    init(owner: BluetoothPeripheral) { self.owner = owner }

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        owner?.assumeIsolated { $0.didUpdateState(peripheral) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: (any Error)?) {
        owner?.assumeIsolated { $0.didAdd(error: error) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        owner?.assumeIsolated { $0.didSubscribe(peripheral, central: central, characteristic: characteristic) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic) {
        owner?.assumeIsolated { $0.didUnsubscribe(central: central, characteristic: characteristic) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        // Handled synchronously on the queue they arrived on; they never leave it.
        nonisolated(unsafe) let requests = requests
        owner?.assumeIsolated { $0.didReceiveWrite(peripheral, requests: requests) }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveRead request: CBATTRequest) {
        peripheral.respond(to: request, withResult: .readNotPermitted)
    }

    func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) {
        owner?.assumeIsolated { $0.readyToUpdate() }
    }
}
