package xyz.beffa.frog.companion.keyboard

/**
 * Tells whether a login request (FrogKeyboardService.onCreateInlineSuggestionsRequest) is for the field
 * input is starting in, from when it runs against input's starts. Pure, so the orders are JVM-tested
 * (AutofillRequestFieldTest); the EditorInfos are compared by identity only.
 *
 * The framework (InlineSuggestionSessionController) holds a request until a field with its autofill
 * view id starts, then runs it inside that start: after the service took the new EditorInfo, before
 * onStartInput sees it ([Timing.FRESH]). It runs it at once when such a field has already started:
 * either the started field itself (the request came after its start, [Timing.OWN]), or a field that only
 * shares its view id with the one the request is for (the playground relaunched, or the next field of
 * one WebView or Compose host, which has not started yet: [Timing.STALE]). The two are told apart by the
 * time since the start: a field's own request follows its start within [ownWindowMs], a request for
 * the next field comes once the user has moved on (r20c: some 2 s later). A second request under one
 * start, and any under a TYPE_NULL start (no editor), are [Timing.STALE] too.
 */
class AutofillRequestField(private val ownWindowMs: Long = OWN_REQUEST_WINDOW_MS) {
    enum class Timing(val known: Boolean) {
        /** Inside the start of the EditorInfo it runs under: for that field. */
        FRESH(true),

        /** Soon after the start of the EditorInfo it runs under, the first under it: that field's own. */
        OWN(true),

        /** Under a start it may not be for: the field cannot be told. */
        STALE(false),
    }

    private var started: Any? = null
    private var startedAt = 0L
    private var requestedUnder: Any? = null

    /** Input started (or restarted: a WebView or Compose host's next field) with [info] at [now] ms. */
    fun onStartInput(info: Any?, now: Long) {
        started = info
        startedAt = now
    }

    /** A request runs while the service's EditorInfo is [info] (of [inputType]) at [now] ms. */
    fun onRequest(info: Any?, inputType: Int?, now: Long): Timing {
        val timing = when {
            info !== started -> Timing.FRESH
            info != null && inputType != null && inputType != 0 && requestedUnder !== info &&
                now - startedAt in 0..ownWindowMs -> Timing.OWN
            else -> Timing.STALE
        }
        requestedUnder = info
        return timing
    }

    companion object {
        /** How long after its field's start a request still counts as that field's own. */
        const val OWN_REQUEST_WINDOW_MS = 500L
    }
}
