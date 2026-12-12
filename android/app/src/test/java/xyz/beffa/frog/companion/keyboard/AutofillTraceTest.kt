package xyz.beffa.frog.companion.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [AutofillTrace]'s lines, through an injected [AutofillTrace.Env]: one per event, none while the tag is off. */
class AutofillTraceTest {
    private class FakeEnv(var loggable: Boolean) : AutofillTrace.Env {
        var now = 5_000L
        val lines = ArrayList<String>()
        override fun now() = now
        override fun loggable() = loggable
        override fun write(line: String) {
            lines += line
        }
    }

    @After fun reset() {
        AutofillTrace.stop()
        AutofillTrace.env = AutofillTrace.AndroidEnv
    }

    @Test fun offWritesNothing() {
        val env = FakeEnv(loggable = false)
        AutofillTrace.env = env
        AutofillTrace.startField()
        assertFalse(AutofillTrace.on)
        AutofillTrace.request(0x81, true, 1080, 372, null)
        AutofillTrace.response(1, 3)
        AutofillTrace.finish(4)
        assertTrue(env.lines.isEmpty())
    }

    @Test fun oneLinePerEvent() {
        val env = FakeEnv(loggable = true)
        AutofillTrace.env = env
        AutofillTrace.startField()
        assertTrue(AutofillTrace.on)
        AutofillTrace.request(0x81, true, 1080, 372, null)
        AutofillTrace.request(0x1, false, 0, 0, IllegalStateException())
        AutofillTrace.response(1, 3)
        env.now = 5_120
        AutofillTrace.inflated(1, 3, 3)
        AutofillTrace.logins(AutofillReveal.Step.HOLD, 3)
        AutofillTrace.stage(1)
        AutofillTrace.surface(0)
        AutofillTrace.reveal(1)
        AutofillTrace.rebuild(0, 1, 3)
        AutofillTrace.carry(AutofillCarry.Carry.SHOWN)
        AutofillTrace.finish(5)
        assertEquals(
            listOf(
                "t=5000 ev=request field=0x81 known=1 width=1080 lead=372 ok=1 err=-",
                "t=5000 ev=request field=0x1 known=0 width=0 lead=0 ok=0 err=java.lang.IllegalStateException",
                "t=5000 ev=response n=1 gen=3",
                "t=5120 ev=inflated n=1 gen=3 current=3",
                "t=5120 ev=logins step=HOLD gen=3",
                "t=5120 ev=stage n=1",
                "t=5120 ev=surface i=0",
                "t=5120 ev=reveal count=1",
                "t=5120 ev=rebuild staged=0 shown=1 gen=3",
                "t=5120 ev=carry what=reparent reason=shown",
                "t=5120 ev=finish gen=5",
            ),
            env.lines,
        )
        // The tag turned off: the next field's start turns the trace off.
        env.loggable = false
        AutofillTrace.startField()
        AutofillTrace.reveal(1)
        assertEquals(11, env.lines.size)
    }
}
