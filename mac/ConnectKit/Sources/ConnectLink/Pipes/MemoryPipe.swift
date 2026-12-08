public import ConnectCore
public import Foundation
import os

/// A pipe in memory: the test (or a fake phone) feeds the phone's bytes in and reads what the Mac sent
/// from `outgoing`.
public final class MemoryPipe: BytePipe {
    public let transport: CompanionTransport
    public let incoming: AsyncStream<Data>
    /// Every chunk the Mac sent, in order; finishes when the pipe closes.
    public let outgoing: AsyncStream<Data>

    private let incomingContinuation: AsyncStream<Data>.Continuation
    private let outgoingContinuation: AsyncStream<Data>.Continuation
    private let state: OSAllocatedUnfairLock<State>

    private struct State {
        var closed = false
        var lastByteAt: Date
        var sentCount = 0
    }

    public init(transport: CompanionTransport = .tcp, now: Date = Date()) {
        self.transport = transport
        (incoming, incomingContinuation) = AsyncStream.makeStream(of: Data.self)
        (outgoing, outgoingContinuation) = AsyncStream.makeStream(of: Data.self)
        state = OSAllocatedUnfairLock(initialState: State(lastByteAt: now))
    }

    public var lastByteAt: Date { state.withLock { $0.lastByteAt } }
    public var isClosed: Bool { state.withLock { $0.closed } }
    public var sentCount: Int { state.withLock { $0.sentCount } }

    /// Bytes from the phone. `at` moves `lastByteAt`, for tests of the receive timeout.
    public func feed(_ data: Data, at date: Date = Date()) {
        let open = state.withLock { state -> Bool in
            guard !state.closed else { return false }
            state.lastByteAt = date
            return true
        }
        if open { incomingContinuation.yield(data) }
    }

    public func send(_ data: Data) {
        let open = state.withLock { state -> Bool in
            guard !state.closed else { return false }
            state.sentCount += data.count
            return true
        }
        if open { outgoingContinuation.yield(data) }
    }

    public func close() {
        let first = state.withLock { state -> Bool in
            guard !state.closed else { return false }
            state.closed = true
            return true
        }
        guard first else { return }
        incomingContinuation.finish()
        outgoingContinuation.finish()
    }
}
