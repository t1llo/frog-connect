public import ConnectCore
public import Foundation

/// A two-way, ordered byte stream to one phone. TCP and the Bluetooth GATT pipe both look like this, so
/// one `SessionConnection` runs the protocol over either.
///
/// `incoming` has exactly one consumer and finishes when the pipe closes, whoever closed it. `send`
/// keeps call order. `lastByteAt` is when the last byte arrived off the wire, which the receive timeout
/// counts from (as the phone does), so a slow save on the Mac never looks like a silent phone.
public protocol BytePipe: AnyObject, Sendable {
    var transport: CompanionTransport { get }
    var incoming: AsyncStream<Data> { get }
    var lastByteAt: Date { get }
    var isClosed: Bool { get }
    func send(_ data: Data)
    func close()
}
