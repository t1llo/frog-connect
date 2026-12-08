import Dispatch
import Testing
@testable import ConnectLink

/// An actor on its own queue, entered from plain GCD blocks as Network and CoreBluetooth call back.
private actor QueueCounter: QueueActor {
    nonisolated let queue = DispatchSerialQueue(label: "frog-connect.test.queue-actor")
    nonisolated var unownedExecutor: UnownedSerialExecutor { queue.asUnownedSerialExecutor() }
    private(set) var count = 0

    func bump() { count += 1 }

    nonisolated func bumpFromCallback() {
        queue.async { [self] in onQueue { $0.bump() } }
    }
}

@Suite("Queue actors")
struct QueueActorTests {
    @Test func callbacksOnTheQueueEnterTheActorInOrder() async {
        let counter = QueueCounter()
        for _ in 0..<100 { counter.bumpFromCallback() }
        // The actor's own jobs run on the same serial queue, after the callbacks queued before them.
        await counter.bump()
        #expect(await counter.count == 101)
    }
}
