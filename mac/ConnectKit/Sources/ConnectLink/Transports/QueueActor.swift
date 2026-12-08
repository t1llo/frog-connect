import Dispatch

/// An actor whose serial executor is a dispatch queue that Network or CoreBluetooth also calls back on.
protocol QueueActor: Actor {
    nonisolated var queue: DispatchSerialQueue { get }
}

extension QueueActor {
    /// Runs `body` isolated to this actor, from a callback that already runs on the actor's queue.
    ///
    /// `Actor.assumeIsolated` cannot be used here: before macOS 15 the Swift runtime recognises a
    /// dispatch queue as the current executor only inside Swift jobs (the `checkIsolated` fallback of
    /// SE-0424 came with the Swift 6.0 runtime), so on macOS 14 it stops the app from a plain GCD
    /// callback. The queue is the actor's serial executor, so a block running on it excludes every other
    /// job of the actor; `dispatchPrecondition` proves the caller is on it, in release builds too. The
    /// cast is the one `assumeIsolated` itself makes after its check.
    nonisolated func onQueue(_ body: (isolated Self) -> Void) {
        dispatchPrecondition(condition: .onQueue(queue))
        withoutActuallyEscaping(body) { body in
            let entered = unsafeBitCast(body, to: ((Self) -> Void).self)
            entered(self)
        }
    }
}
