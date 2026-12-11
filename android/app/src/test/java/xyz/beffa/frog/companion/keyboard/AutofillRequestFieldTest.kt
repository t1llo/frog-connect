package xyz.beffa.frog.companion.keyboard

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.beffa.frog.companion.keyboard.AutofillRequestField.Timing

class AutofillRequestFieldTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val email = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    /** An EditorInfo stand-in: compared by identity, as the service's are. */
    private class Info

    /** The login budget the service asks for: 1080 px at density 3, the leading chip [lead] px wide. */
    private fun budget(t: Timing, type: Int, shown: Int, lead: Int): Int {
        val s = AutofillLayout.requestSizing(t.known, type, StripModeRules.FieldInfo(shown))
        return AutofillLayout.maxChipWidth(1080, 3f, 1f, s.passwordField, lead)
    }

    @Test fun aRequestInsideAStartIsFresh() {
        val f = AutofillRequestField()
        val a = Info()
        val b = Info()
        f.onStartInput(a, 0)
        // The service already holds B's EditorInfo; onStartInput has not seen it yet.
        assertEquals(Timing.FRESH, f.onRequest(b, password, 4_000))
        assertEquals(661, budget(Timing.FRESH, password, text, lead = 371))
        f.onStartInput(b, 4_000)
        // A second request under B's start can no longer tell its field.
        assertEquals(Timing.STALE, f.onRequest(b, password, 4_100))
    }

    @Test fun aStartedFieldsOwnRequestIsSizedForIt() {
        // An email field whose request reaches the keyboard after its start: sized for it exactly, the
        // first login beside the 389 px clip chip in its 804 px row, never cut (R12-01).
        val f = AutofillRequestField()
        val e = Info()
        f.onStartInput(e, 10_000)
        val t = f.onRequest(e, email, 10_120)
        assertEquals(Timing.OWN, t)
        assertEquals(391, budget(t, email, email, lead = 389))
        // Up to the window's end.
        val g = AutofillRequestField()
        g.onStartInput(e, 0)
        assertEquals(Timing.OWN, g.onRequest(e, email, AutofillRequestField.OWN_REQUEST_WINDOW_MS))
    }

    @Test fun aRequestUnderAnEarlierFieldsStartIsStale() {
        // r20c extras_autofill: the playground's text field started some 2 s before the relaunched
        // playground's password field (same view id) asked; the IME's EditorInfo was still the text
        // field's. Sized for a password field now: 4 dp insets, the 372 px masked chip leading.
        val t0 = Info()
        val g = AutofillRequestField()
        g.onStartInput(t0, 50_000)
        val t = g.onRequest(t0, text, 52_300)
        assertEquals(Timing.STALE, t)
        assertEquals(660, budget(t, text, text, lead = 372))
        // Just past the window.
        val h = AutofillRequestField()
        h.onStartInput(t0, 0)
        assertEquals(Timing.STALE, h.onRequest(t0, text, AutofillRequestField.OWN_REQUEST_WINDOW_MS + 1))
    }

    @Test fun aSecondRequestUnderOneStartIsStale() {
        // The next field of one Compose or WebView host asking before its restart, soon after the first.
        val f = AutofillRequestField()
        val a = Info()
        f.onStartInput(a, 0)
        assertEquals(Timing.OWN, f.onRequest(a, email, 80))
        assertEquals(Timing.STALE, f.onRequest(a, email, 300))
    }

    @Test fun aRestartStartsTheClockAgain() {
        // A Compose or WebView host restarts input for its next field with a new EditorInfo: a request
        // after that restart is the new field's own.
        val f = AutofillRequestField()
        val user = Info()
        val pass = Info()
        f.onStartInput(user, 0)
        assertEquals(Timing.OWN, f.onRequest(user, email, 100))
        f.onStartInput(pass, 6_000)
        val t = f.onRequest(pass, password, 6_090)
        assertEquals(Timing.OWN, t)
        assertEquals(661, budget(t, password, email, lead = 371))
        // Asked before that restart instead, under the username's start: cannot be told.
        val g = AutofillRequestField()
        g.onStartInput(user, 0)
        assertEquals(Timing.OWN, g.onRequest(user, email, 100))
        assertEquals(Timing.STALE, g.onRequest(user, email, 6_000))
    }

    @Test fun noEditorOrATypeNullStartCannotTellTheField() {
        val f = AutofillRequestField()
        // Nothing started, no EditorInfo.
        assertEquals(Timing.STALE, f.onRequest(null, null, 10))
        f.onStartInput(null, 20)
        assertEquals(Timing.STALE, f.onRequest(null, null, 30))
        // A window with no editor starts input with a TYPE_NULL EditorInfo: no login is for it.
        val none = Info()
        f.onStartInput(none, 100)
        assertEquals(Timing.STALE, f.onRequest(none, InputType.TYPE_NULL, 150))
    }

    @Test fun aClockThatWentBackCannotTellTheField() {
        val f = AutofillRequestField()
        val a = Info()
        f.onStartInput(a, 1_000)
        assertEquals(Timing.STALE, f.onRequest(a, text, 900))
    }
}
