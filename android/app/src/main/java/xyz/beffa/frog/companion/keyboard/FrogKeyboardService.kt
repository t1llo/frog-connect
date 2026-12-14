package xyz.beffa.frog.companion.keyboard

import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.beffa.frog.companion.CompanionApp
import xyz.beffa.frog.companion.clipboard.ContentReader
import xyz.beffa.frog.companion.clipboard.OutgoingItem
import xyz.beffa.frog.companion.data.Direction
import xyz.beffa.frog.companion.data.HistoryItem
import xyz.beffa.frog.companion.keyboard.glide.GestureDecoder
import xyz.beffa.frog.companion.keyboard.glide.GlideContextRead
import xyz.beffa.frog.companion.keyboard.glide.GlideEditor
import xyz.beffa.frog.companion.keyboard.glide.GlideLiveGuess
import xyz.beffa.frog.companion.keyboard.glide.GlideLiveOnset
import xyz.beffa.frog.companion.keyboard.glide.GlideLoneWord
import xyz.beffa.frog.companion.keyboard.glide.GlideRules
import xyz.beffa.frog.companion.keyboard.glide.GlideSession
import xyz.beffa.frog.companion.keyboard.spell.SharedLexicons
import xyz.beffa.frog.companion.protocol.ClipKind
import xyz.beffa.frog.companion.service.CompanionStatus
import xyz.beffa.frog.companion.service.Link
import xyz.beffa.frog.companion.service.SendResult
import xyz.beffa.frog.companion.ui.MainActivity
import xyz.beffa.frog.companion.ui.MainRoute

/**
 * Frog Keyboard: a Gboard-grade keyboard that is also Frog's clipboard bridge. While it is the
 * keyboard in use, every copy on the phone goes to your Mac ([ClipSync]), clips from your Mac wait in
 * the strip to paste with one tap, and the clipboard panel lists recent & pinned clips from both sides.
 */
class FrogKeyboardService :
    InputMethodService(),
    KeyboardView.Listener,
    Strip.Listener,
    EmojiPanel.Listener,
    EmojiSearchBar.Listener,
    ClipPanel.Listener,
    QuickPanel.Listener,
    GlideInput.Listener,
    FeaturesMenu.Listener,
    TextEditPanel.Listener,
    ResizePanel.Listener,
    OneHandedFrame.Rail.Listener,
    ChangeKeyboardDialog.Listener {

    private lateinit var theme: KeyboardTheme
    private lateinit var prefs: KeyboardPrefs
    private lateinit var toolbarPrefs: ToolbarPrefs
    private var toolbarConfig = ToolbarConfig.DEFAULT
    private lateinit var suggestionEngine: SuggestionEngine
    private lateinit var localClips: LocalClipStore
    private lateinit var sync: ClipSync
    private var audioManager: AudioManager? = null
    private var keyLayout: KeyLayout = KeyLayout.QWERTY
    private var suggestionLanguages: List<SuggestionLanguage> = listOf(SuggestionLanguage.EN)
    private val primaryLanguage: SuggestionLanguage get() = suggestionLanguages.firstOrNull() ?: SuggestionLanguage.EN
    private val showLanguageKey get() = suggestionLanguages.size > 1
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var appliedAppearanceKey = ""

    private var keys: KeyboardView? = null
    private var strip: Strip? = null
    private var emojiSearchBar: EmojiSearchBar? = null
    private var stripBoxRef: FrameLayout? = null
    private var keyboardFrame: KeyboardFrame? = null
    private var clipPanel: ClipPanel? = null
    /** Whether the features menu showing now opened with its tip, so a rebuild reopens it alike. */
    private var menuTipThisOpen = false
    private var quickPanel: QuickPanel? = null
    private var emoji: EmojiPanel? = null
    private var autofill: AutofillRow? = null
    private var autofillCount = 0
    private var featuresMenu: FeaturesMenu? = null
    private var textEditPanel: TextEditPanel? = null
    private var resizePanel: ResizePanel? = null
    private var oneHandedFrame: OneHandedFrame? = null
    private var changeKeyboard: ChangeKeyboardDialog? = null
    /** The other enabled keyboards, read off the main thread each time the keyboard shows ([prefetchOtherKeyboards]). */
    @Volatile private var otherKeyboardsCache: List<ChangeKeyboardModel.OtherIme>? = null
    private var otherKeyboardsJob: kotlinx.coroutines.Job? = null
    private val textEditState = TextEditState()

    /** Emoji search's state: whether it runs, the field's Enter look it replaces, which keys show. */
    private val emojiSearch = EmojiSearchSession()
    private val emojiSearchActive: Boolean get() = emojiSearch.active
    /** Hides the host field's cursor while emoji search has the typing (Android 12+). */
    private val imeConsumesInput = ImeConsumesInput { on ->
        if (Build.VERSION.SDK_INT >= 31) runCatching { currentInputConnection?.setImeConsumesInput(on) }
    }
    private val emojiQuery = StringBuilder()
    /** Snapshot taken when emoji search starts, so each keystroke only runs the search itself. */
    private var emojiSearchUsage: EmojiUsage = EmojiUsage()
    private var emojiSearchCounts: Map<String, Int> = emptyMap()
    private var emojiSearchChoices: EmojiVariantChoices = EmojiVariantChoices()
    private var emojiSearchTone = SkinTone.NONE
    /** Where the emoji panel's skin-tone popup takes touches, for [onComputeInsets]. */
    private val emojiPopupBounds = android.graphics.Rect()

    // Editor state ---------------------------------------------------------------------------------
    private var field = FieldKind.TEXT
    /** The field takes no words: no strip words, composing, autocorrect or learning ([FieldTyping.words]). */
    private var suggestionsOff = false
    /** Words are offered but never autocorrected: URL, no-suggestion, auto-complete and filter fields. */
    private var autocorrectOff = false
    /** A URL field keeps exactly what was typed: no double-space period, "." and "/" take a pick's space. */
    private var exactField = false
    private var multiLine = false
    private var enterAction = EditorInfo.IME_ACTION_NONE
    private val composing = StringBuilder()
    /** The word just committed with its context; while set, the strip predicts the next word. */
    private var lastCommittedWord: TypingContext? = null
    private var selStart = 0
    private var selEnd = 0
    private var lastSpaceAt = 0L
    /** A space the keyboard added after a picked word; punctuation typed next takes its place. */
    private var autoSpace = false
    /** True when Shift is actively held by a finger (chorded uppercase). */
    private var shiftHeld = false
    /** Swipe-delete anchor state for live selection preview before committing deletion. */
    private var swipeDeleteAnchorEnd = -1
    private var swipeDeleteBeforeText = ""
    private var swipeDeleteSpan = 0
    /** A finger swipes across Delete, from the drag's start to the lift: the strip is idle meanwhile. */
    private var deleteSwiping = false
    private var pendingRecomposeAfterDelete = false
    /** The press whose release the strip settles after was held, not tapped ([DeleteSettle.after]). */
    private var deleteSettleHeld = false
    /** The first character the settling press's last delete took ([DeleteUndo.lastDeleted]). */
    private var deleteSettleStop: Char? = null
    /** The held Delete's fragment a pick completes ([pickAfterHeldDelete]), for how [onPick] learns it. */
    private var behindPickTyped: String? = null
    /** The word a held Delete stopped right after: predicted after, taken up again by the next letter. */
    private val heldDeleteWord = HeldDeleteWord()
    /** Where the cursor lands after the last delete outside a composing word, until onUpdateSelection reports it; -1 = known. */
    private var tapDeleteCursor = -1
    /** The text before the cursor from the keyboard's own reads, so Delete can remove a whole emoji without a read. */
    private val beforeCursor = BeforeCursorMirror()
    /** The text around the cursor as a trackpad drag began, read once ([onCursorDragStart]). */
    private val cursorTrack = CursorTrack()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stripRefreshPosted = false
    private val stripRefresh = Runnable {
        stripRefreshPosted = false
        refreshStrip()
    }
    private var correction: Correction? = null
    private var doubleSpaceUndo = false
    /** Where the double-space period left the cursor ([BeforeCursorMirror.expectedStart]); its undo needs the cursor there. */
    private var doubleSpaceAt = -1
    /** The words before the word being typed; null until read for the current word. */
    private var composingContext: TypingContext? = null
    /** The word being typed is glued to the text before it ("me@gmail"): no autocorrection. */
    private var composingGlued = false
    /** The word being typed follows a space or the field start: deleted back to nothing, the strip predicts there. */
    private var composingAfterSpace = false
    /** The word being typed was taken up again after it was committed: no autocorrection (as LatinIME). */
    private var composingResumed = false
    /** Typed words whose autocorrection the person undid in this session. */
    private val rejectedCorrections = HashSet<String>()
    /** The app asked for no personalised learning (incognito tabs). */
    private var noLearning = false
    /** The question the strip waits for; answers to older ones are dropped. */
    private var stripQuery: SuggestionEngine.Query? = null

    private data class Correction(val typed: String, val corrected: String, val separator: String, val context: TypingContext)

    /**
     * A finished word's autocorrection without waiting for the worker at Space, and the late one when it
     * was not in hand ([SpaceCorrector], [computeAutoCorrection], [finishWord]).
     */
    private val spaceCorrector by lazy(LazyThreadSafetyMode.NONE) { SpaceCorrector(suggestionEngine, spaceHost) }
    private val spaceHost = object : SpaceCorrector.Host {
        override val mirror get() = beforeCursor
        override val composing: CharSequence get() = this@FrogKeyboardService.composing
        override fun relearn(typed: String, fix: String, context: TypingContext) {
            if (!learning()) return
            suggestionEngine.unlearn(typed, context)
            suggestionEngine.learn(fix, context)
        }
        override fun editor(): LateCorrection.Editor? = if (currentInputConnection != null) lateEditor else null
        override fun textBeforeCursor(length: Int): CharSequence? = currentInputConnection?.getTextBeforeCursor(length, 0)
        override fun corrected(late: LateCorrection, fix: String, undoable: Boolean) {
            if (undoable) correction = Correction(late.typed, fix, late.separator, late.context)
            lastCommittedWord = late.corrected(lastCommittedWord, fix)
            composingContext = late.corrected(composingContext, fix)
            refreshStrip()
        }
    }
    /** A late correction's editor calls, on the current connection. */
    private val lateEditor = object : LateCorrection.Editor {
        override fun beginBatchEdit() {
            currentInputConnection?.beginBatchEdit()
        }
        override fun endBatchEdit() {
            currentInputConnection?.endBatchEdit()
        }
        override fun compose(text: CharSequence) {
            currentInputConnection?.setComposingText(composingText(text), 1)
        }
        override fun deleteSurroundingText(beforeLength: Int) {
            currentInputConnection?.deleteSurroundingText(beforeLength, 0)
        }
        override fun commitText(text: CharSequence) {
            currentInputConnection?.commitText(text, 1)
        }
    }

    // Glide typing ---------------------------------------------------------------------------------
    private var glideEngine: GlideEngine? = null
    private val glideSession = GlideSession()
    /** Best guesses while a glide is still in progress, shown live in the strip. */
    private var glideLive: List<String> = emptyList()
    private val glideLiveGuess = GlideLiveGuess()
    /** The words the strip never shows: the blocklist's, a word the person removed, one the engine hides. */
    private val glideHides: (String) -> Boolean = { glideSession.isRemoved(it) || suggestionEngine.isBlocked(it) || glideEngine?.hides(it) == true }
    /** The shift of the stroke last decoded live, for the word [glideLiveDue] shows. */
    private var glideLiveShift = ShiftState.OFF
    /** The live word [glideLiveGuess] keeps for the strip's clock shows when it is due ([GlideLiveGuess.dueAt]). */
    private val glideLiveDue = Runnable {
        if (keys?.glide?.isGliding != true) return@Runnable
        val word = glideLiveGuess.due(SystemClock.uptimeMillis())
        scheduleGlideLiveDue()
        if (word != null) glideOnset.word(GlideRules.applyShift(word, glideLiveShift, primaryLanguage.locale))
    }
    /** The word a glide's lift typed while the strip shows it alone ([GlideRules.afterLiftSlots]); its steps go to the strip trace. */
    private val glideLoneWord = GlideLoneWord { step, reason -> StripTrace.lone(step.trace, reason.trace) }
    /**
     * The lone word's frame clock ([GlideLoneWord.frame]): posted at the lift after the strip's own frame
     * request, so in a frame both run in the strip is rebuilt first, then once per frame until the frame
     * after the one that drew the word alone, which rebuilds the strip with its alternatives before it draws.
     */
    private val glideLoneFrame: Choreographer.FrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            when (glideLoneWord.frame(frameTimeNanos, SystemClock.uptimeMillis())) {
                GlideLoneWord.Tick.AGAIN -> Choreographer.getInstance().postFrameCallback(this)
                GlideLoneWord.Tick.ALTERNATIVES -> refreshStripNow()
                GlideLoneWord.Tick.DONE -> Unit
            }
        }
    }
    /**
     * Holds each stroke's live words until the frame after its ribbon first draws, so the strip keeps
     * what it showed through that frame, as Gboard's does ([GlideLiveOnset]).
     */
    private val glideOnset: GlideLiveOnset = GlideLiveOnset(object : GlideLiveOnset.Host {
        override fun postFrame() = Choreographer.getInstance().postFrameCallback(glideOnsetFrame)
        override fun cancelFrame() = Choreographer.getInstance().removeFrameCallback(glideOnsetFrame)
        override fun postCap(time: Long) {
            mainHandler.removeCallbacks(glideOnsetCap)
            mainHandler.postAtTime(glideOnsetCap, time)
        }
        override fun cancelCap() = mainHandler.removeCallbacks(glideOnsetCap)
        override fun showLive(word: String, thisFrame: Boolean) = showGlideLive(word, thisFrame)
        override fun wordNow(): String? = glideLiveWordNow()
    })
    private val glideOnsetFrame = Choreographer.FrameCallback {
        glideOnsetLog { "frame" }
        glideOnset.frame()
    }
    private val glideOnsetCap = Runnable {
        glideOnsetLog { "cap" }
        glideOnset.cap()
    }
    private var glideContext: GestureDecoder.Context? = null
    /** Counts glides, so a next-word answer that arrives after its glide ended is dropped. */
    private var glideContextSeq = 0
    /** The words before the glided word, for learning it (and unlearning it, deleted or swapped). */
    private var glideWordContext: TypingContext = TypingContext.NONE

    /** Whether the glided word was learned as it went in ([CommitRules.learnsCommitted]), so it is the one to take back. */
    private var glideWordLearned = false

    // Clip state -----------------------------------------------------------------------------------
    private var status = CompanionStatus(false, null, Link.OFFLINE)
    private var history: List<HistoryItem> = emptyList()
    /**
     * The newest clip from either side, offered once per copy as Gboard does: until pasted, deleted,
     * replaced, pushed out by an Undo chip or stale ([ClipChipState]). After a tap it turns into
     * Gboard's "Undo" chip for the paste.
     */
    private val clipChip = ClipChipState()
    /** Wakes the strip when its chip changes by itself: a clip expires or a delete's Undo shows up. */
    private val chipTimer = Runnable { stripRefresher.request() }
    /**
     * Caps how long the strip keeps a cursor drag's content while the new position's words are computed:
     * it then shows the new state without them (they follow when ready), never the old words.
     */
    private val stripSettle = Runnable {
        val s = strip
        if (s != null && s.isAttachedToWindow && s.settleCursorDrag()) {
            showSlots(TextRules.StripSlots.EMPTY)
            refreshStripNow()
        }
    }
    /** The debug build's fake Mac link ([KeyboardDemo]); always null in release. */
    private var demoLink: CompanionStatus? = null
    /** The debug demo's Mac clip, shown on the Mac page while [demoLink] is live ([MacDemoClip]). */
    private var demoMacClip: String? = null
    /** The strip is rebuilt once per frame, after a key's edit reached the app ([refreshStrip]). */
    private val stripFrame: Choreographer.FrameCallback = Choreographer.FrameCallback { stripRefresher.frame() }
    private val stripRefresher: FrameCoalescer = FrameCoalescer(
        schedule = { Choreographer.getInstance().postFrameCallback(stripFrame) },
        unschedule = { Choreographer.getInstance().removeFrameCallback(stripFrame) },
        action = { rebuildStrip() },
    )
    /** The focused field as far as the strip cares (password fields get the number row). */
    private var stripField = StripModeRules.FieldInfo(0)
    /** Counts autofill responses and field changes, so a late inflate never shows another field's logins. */
    private var autofillGeneration = 0
    /** Holds a response's logins off the strip until their surfaces exist and are drawn (R14-06). */
    private val autofillReveal = AutofillReveal()

    override fun onCreate() {
        super.onCreate()
        prefs = KeyboardPrefs(this)
        toolbarPrefs = ToolbarPrefs(this)
        toolbarConfig = toolbarPrefs.toolbar
        theme = buildTheme()
        suggestionEngine = SuggestionEngine(
            // One copy per process, shared with the Frog spell checker.
            openLexicon = { language -> runCatching { SharedLexicons.open(this, language) }.getOrNull() },
            store = PrefsHistoryStore(prefs),
            deliver = mainExecutor,
        )
        localClips = LocalClipStore(this)
        audioManager = getSystemService(AudioManager::class.java)
        sync = ClipSync(this) { copy -> onLocalCopy(copy) }
        sync.start()
        runCatching { clipboardManager()?.addPrimaryClipChangedListener(macClipListener) }
        glideEngine = GlideEngine()
        // The system lists Frog's languages from the start, as its prefs have them (also prefs written while it was stopped).
        syncSubtypes(makeCurrent = false)

        // Debug builds log the chip's offer decisions (stamps and hashes, never text) under FrogClip.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            clipChip.log = { android.util.Log.d("FrogClip", it) }
        }
        // Mac clips that arrived before this process started are not offered again ([ClipChipState.processStart]);
        // the first copy of each recent text is kept with the keyboard's prefs ([CopyAnchors]).
        clipChip.processStart = android.os.Process.getStartElapsedRealtime()
        clipChip.anchors.store = PrefsCopyAnchorStore(getSharedPreferences("keyboard", MODE_PRIVATE))
        // So is the last copy whose offer ended (pasted, deleted): a restart does not offer it again.
        clipChip.endedStore = PrefsCopyAnchorStore(getSharedPreferences("keyboard", MODE_PRIVATE), PrefsCopyAnchorStore.ENDED_KEY)
        val controller = CompanionApp.controller(this)
        controller.start()
        scope.launch {
            combine(controller.status, controller.history.items) { s, h -> s to h }.collect { (s, h) ->
                val age = h.firstOrNull()?.let { System.currentTimeMillis() - it.timeMillis } ?: Long.MAX_VALUE
                // A Mac clip is offered like a phone copy: while young, and only if it came after this
                // process started (a restarted keyboard reads the stored history again).
                val newestReceived = h.firstOrNull()?.takeIf {
                    it.direction == Direction.RECEIVED && it.id != history.firstOrNull()?.id &&
                        clipChip.mayOffer(age, SystemClock.elapsedRealtime())
                }
                status = s
                history = h
                if (newestReceived != null && newestReceived.kind == ClipKind.TEXT && !newestReceived.text.isNullOrEmpty()) {
                    clipChip.onMacClip(newestReceived.text, SystemClock.elapsedRealtime() - age)
                }
                refreshStrip()
                when (strip?.activePanel) {
                    Strip.ActivePanel.CLIPBOARD -> refreshClipPanel()
                    Strip.ActivePanel.MAC -> showMacPage()
                    else -> Unit
                }
            }
        }
    }

    override fun onDestroy() {
        // An open dialog's window would outlive the service and keep it referenced.
        changeKeyboard?.dismiss()
        changeKeyboard = null
        mainHandler.removeCallbacks(stripRefresh)
        endChoiceClose()
        // No strip rebuild after the engines below are closed.
        stripRefresher.cancel()
        // Nor a glide's waiting live word (its frame callback and cap, the strip's clock), nor its lone word's end.
        glideOnset.end()
        mainHandler.removeCallbacks(glideLiveDue)
        mainHandler.removeCallbacks(glideContextLate)
        endGlideLoneWord(refresh = false)
        strip?.removeCallbacks(chipTimer)
        sync.stop()
        runCatching { clipboardManager()?.removePrimaryClipChangedListener(macClipListener) }
        suggestionEngine.close()
        glideEngine?.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildTheme(): KeyboardTheme {
        // One-handed, Gboard shrinks the whole keyboard, bar included: it is laid out for a narrower window.
        val oneHandedWidth = if (oneHandedLayout()) OneHandedGeometry.layoutWidthDp(resources.configuration.screenWidthDp) else null
        // Floating, Gboard's card has a geometry (and a Resize height) of its own ([FloatingGeometry]).
        val floats = floatingPrefs.enabled()
        return KeyboardTheme(
            this, prefs.themeStyle, prefs.heightPreset, prefs.bottomLift, toolbarPrefs.scale(floats), oneHandedWidth,
            resizeLiftDp = toolbarPrefs.resizeLiftDp,
            floating = floats,
        ).apply {
            vibrateEnabled = prefs.vibrate
        }
    }

    private fun appearanceKey(config: Configuration = resources.configuration): String {
        val night = config.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val style = prefs.themeStyle
        // A "My themes" slot can be reused for new colours, so its colours are part of the key too.
        val mine = if (style.isMine) MyThemeStore(this).get(style)?.encode().orEmpty() else ""
        return "$night|${style.id}$mine|${prefs.heightPreset.id}|${prefs.bottomLift.id}|${toolbarPrefs.scale(floatingPrefs.enabled())}|${oneHandedLayout()}" +
            "|${toolbarPrefs.resizeLiftDp}|${floatingPrefs.enabled()}"
    }

    override fun onCreateInputView(): View {
        // A new input view starts on the keys: a search in progress ends (and restores the old keys'
        // Enter, which rebuildInputView carries over; a system rebuild restarts the input anyway).
        exitEmojiSearch(restoreEmojiPanel = false)
        theme = buildTheme()
        appliedAppearanceKey = appearanceKey()
        floating = floatingPrefs.load(landscape())
        val keyboard = KeyboardView(this, theme, this)
        // Every input view is built here, once per call (the system's first, rebuildInputView and an
        // appearance change as a field starts): only the process's first draws the smaller ?123.
        keyboard.setFirstInputView(FirstInputView.onBuilt())
        val stripView = Strip(this, theme, this).apply { floatingOn = floating.enabled }
        val searchBar = EmojiSearchBar(this, theme, this).apply { visibility = View.GONE }
        val clips = ClipPanel(this, theme, this).apply { visibility = View.GONE }
        val quick = QuickPanel(this, theme, this).apply { visibility = View.GONE }
        val emojiPanel = EmojiPanel(this, theme, this).apply { visibility = View.GONE }
        val menu = FeaturesMenu(this, theme, this).apply { visibility = View.GONE }
        val textEdit = TextEditPanel(this, theme, this).apply { visibility = View.GONE }
        val resize = ResizePanel(this, theme, this).apply { visibility = View.GONE }
        val autofillRow = AutofillRow(this, theme, stripField.password)
        val overlay = KeyOverlay(this, theme)
        // A rebuilt keyboard (a new theme, say) closes the dialog its predecessor opened.
        changeKeyboard?.dismiss()
        keyboard.overlay = overlay
        keyboard.glide.listener = this
        keys = keyboard
        // A hold for words belonged to the old strip.
        endWordsHold()
        strip = stripView
        emojiSearchBar = searchBar
        clipPanel = clips
        quickPanel = quick
        emoji = emojiPanel
        // The emoji catalog loads in the background, once per process; the strip then gains its emoji.
        if (EmojiData.catalogOrNull() == null) EmojiData.prepare(this) { refreshStrip() }
        // A password manager's logins move to the new row: the system sends a field's once (R24-06).
        val carriedLogins = takeAutofillForRebuild()
        autofill = autofillRow
        featuresMenu = menu
        textEditPanel = textEdit
        resizePanel = resize
        changeKeyboard = ChangeKeyboardDialog(this, this)
        autofillCount = 0
        carriedLogins?.let { restageAutofill(it) }

        val body = FrameLayout(this).apply {
            addView(keyboard, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(clips, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(quick, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(emojiPanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(menu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(textEdit, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // Password-manager chips sit on the strip's content row between left grid and right clipboard pill.
        val stripBox = FrameLayout(this).apply {
            addView(stripView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(autofillRow, AutofillRow.layoutParams(theme, stripField.password))
        }
        stripBoxRef = stripBox
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(stripBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // Row 1's anti-aliased top, floating and one-handed, paints over the strip's last pixel row.
        allowKeysToPaintAbove(column, body, keyboard)
        // One-handed mode narrows the whole column (bar, keys, panels) and adds Gboard's control rail.
        // It never combines with the floating keyboard.
        val frame = OneHandedFrame(this, theme, column, body, this).apply {
            side = if (floating.enabled) OneHandedSide.OFF else toolbarPrefs.oneHanded
        }
        oneHandedFrame = frame
        // The keyboard itself, never the headroom band over the app.
        val panel = FrameLayout(this).apply {
            setBackgroundColor(theme.background)
            addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // Floating: the same keyboard on Gboard's rounded card, with the drag handle under it.
        val shown: View = if (floating.enabled) FloatingCard(this, theme, panel) else panel
        return KeyboardFrame(this, theme, shown, overlay, floating.takeIf { it.enabled }).apply {
            keyboardFrame = this
            floatingListener = floatingCallbacks
            searchView = searchBar
            above = menu
            menu.aboveHost = this
            // Resize lies over the live keyboard (bar and keys), so the frame holds it, not the body.
            resizeOverlay = resize
            fun applyBottomInset(insets: android.view.WindowInsets) {
                val systemNav = if (Build.VERSION.SDK_INT >= 30) {
                    maxOf(
                        insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom,
                        insets.getInsets(android.view.WindowInsets.Type.mandatorySystemGestures()).bottom,
                        insets.getInsets(android.view.WindowInsets.Type.tappableElement()).bottom,
                    )
                } else {
                    @Suppress("DEPRECATION") insets.systemWindowInsetBottom
                }
                if (isFloating) {
                    // The card floats above the navigation bar instead of padding the keyboard down to it.
                    bottomInset = maxOf(systemNav, theme.dp(48f).toInt())
                    if (panel.paddingBottom != 0) panel.setPadding(0, 0, 0, 0)
                    return
                }
                // OEM ROMs (e.g. OxygenOS/ColorOS Android 17) place the IME collapse chevron & keyboard
                // switcher in a ~48dp bar even when navigationBars inset only reports 16dp.
                val bottom = KeyboardLift.bottomPaddingPx(systemNav, theme.dp(48f).toInt(), theme.extraBottomPx)
                if (panel.paddingBottom != bottom) panel.setPadding(0, 0, 0, bottom)
            }
            setOnApplyWindowInsetsListener { _, insets ->
                applyBottomInset(insets)
                insets
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.rootWindowInsets?.let(::applyBottomInset)
                    v.requestApplyInsets()
                    applySystemBarsAppearance()
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
            post { applySystemBarsAppearance() }
            applyFloatingWindow()
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        // Hiding the keyboard ended Resize, keeping its changes (Gboard): a leftover overlay goes.
        endResize()
        applySystemBarsAppearance()
        applyImeNavButtons()
        prefetchOtherKeyboards()
    }

    private fun applySystemBarsAppearance() {
        val w = window?.window ?: return
        // Floating, the window spans the screen: its bar must not paint a keyboard band over the app.
        val bars = NavBarLook.of(keyboardFrame?.isFloating == true, theme.background, theme.dark, systemDark())
        @Suppress("DEPRECATION")
        w.navigationBarColor = bars.color
        if (Build.VERSION.SDK_INT >= 29) {
            w.isNavigationBarContrastEnforced = false
        }
        WindowInsetsControllerCompat(w, w.decorView).isAppearanceLightNavigationBars = bars.lightIcons
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (keys != null && appearanceKey(newConfig) != appliedAppearanceKey) {
            rebuildInputView(reopenPanel = strip?.activePanel ?: Strip.ActivePanel.NONE)
        }
    }

    private fun rebuildInputView(reopenPanel: Strip.ActivePanel = Strip.ActivePanel.NONE) {
        // End an emoji search first, so the field's Enter look (not the search key's) carries over.
        exitEmojiSearch(restoreEmojiPanel = false)
        val prevLayoutName = keys?.layout?.name ?: "letters"
        val prevEnter = keys?.enterLook ?: EnterLook.NEWLINE
        val prevShift = keys?.shift ?: ShiftState.OFF
        setInputView(onCreateInputView())
        applyKeyboardConfig(layoutName = prevLayoutName, enterLook = prevEnter, shift = prevShift)
        applySystemBarsAppearance()
        if (reopenPanel != Strip.ActivePanel.NONE) {
            keys?.post {
                when (reopenPanel) {
                    Strip.ActivePanel.CLIPBOARD -> openClipPanel(animate = false)
                    Strip.ActivePanel.LANGUAGE -> openQuickPanel(QuickPanel.Mode.LANGUAGE, animate = false)
                    Strip.ActivePanel.EMOJI -> openEmoji(animate = false)
                    Strip.ActivePanel.MENU -> openMenu(animate = false, reopen = true)
                    Strip.ActivePanel.TEXT_EDIT -> openTextEdit(animate = false)
                    Strip.ActivePanel.RESIZE -> openResize(animate = false)
                    Strip.ActivePanel.MAC -> openQuickPanel(QuickPanel.Mode.MAC, animate = false)
                    Strip.ActivePanel.NONE -> Unit
                }
            }
        }
        refreshStrip()
    }

    override fun onEvaluateFullscreenMode() = false

    /**
     * The floating keyboard needs a window as tall as the screen, and so does emoji search (its scrim
     * dims the app); the docked one wraps the keyboard.
     */
    override fun onConfigureWindow(win: android.view.Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        if ((floating.enabled || emojiSearchActive) && !isFullscreen) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        applySearchStatusBar(win, SearchWindowCover.wanted(emojiSearchActive, floating.enabled, isFullscreen))
    }

    /** Emoji search starts or ends: the window spans the screen while it shows (see [onConfigureWindow]). */
    private fun applyEmojiSearchWindow() {
        val w = window?.window ?: return
        val tall = (floating.enabled || emojiSearchActive) && !isFullscreenMode
        val height = if (tall) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        if (w.attributes.height != height) w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
        applySearchStatusBar(w, SearchWindowCover.wanted(emojiSearchActive, floating.enabled, isFullscreenMode))
    }

    /** What docked emoji search changed in the window to reach under the status bar, to put back. */
    private val searchCover = SearchWindowCover(
        statusBarsType = if (Build.VERSION.SDK_INT >= 30) android.view.WindowInsets.Type.statusBars() else 0,
        cutoutAlways = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
    )

    /**
     * Docked emoji search lays the window under the status bar ([SearchWindowCover]), so the scrim
     * ([KeyboardFrame]) dims the bar as Gboard's does; the bar's own colour goes transparent so the
     * decor paints nothing over it. The keyboard stays at the window's bottom and the insets keep
     * following its top. When the search ends (or the keyboard floats) the window gets back what it
     * had. Before API 30 an IME window cannot leave the status bar's insets, so it stays below it.
     */
    @Suppress("DEPRECATION")
    private fun applySearchStatusBar(w: android.view.Window, cover: Boolean) {
        if (Build.VERSION.SDK_INT < 30) return
        val lp = w.attributes
        if (cover) {
            searchCover.begin(lp.fitInsetsTypes, lp.layoutInDisplayCutoutMode, w.statusBarColor)
            val display = w.decorView.display
            val cutout = display?.cutout
            val fit = searchCover.fitTypes()
            // Without a display to ask, the window keeps its own cutout mode (it may then stop under a top cutout).
            val mode = if (display == null) {
                searchCover.savedCutoutMode
            } else {
                searchCover.cutoutMode(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
            }
            if (lp.fitInsetsTypes != fit || lp.layoutInDisplayCutoutMode != mode) {
                lp.fitInsetsTypes = fit
                lp.layoutInDisplayCutoutMode = mode
                w.attributes = lp
            }
            w.statusBarColor = android.graphics.Color.TRANSPARENT
        } else if (searchCover.end()) {
            if (lp.fitInsetsTypes != searchCover.savedFitTypes || lp.layoutInDisplayCutoutMode != searchCover.savedCutoutMode) {
                lp.fitInsetsTypes = searchCover.savedFitTypes
                lp.layoutInDisplayCutoutMode = searchCover.savedCutoutMode
                w.attributes = lp
            }
            w.statusBarColor = searchCover.savedStatusBarColor
        }
    }

    /**
     * The input view is taller than the keyboard (see [KeyboardFrame]): report the keyboard's own top
     * edge, so apps resize to it and taps in the transparent band above it reach the app. Floating,
     * the app keeps its whole window and only the card (and a popup outside it) takes touches.
     * The emoji panel's skin-tone popup takes touches where it rises over the app, and emoji search
     * takes the whole window (a tap on its scrim ends it), while apps keep laying out to the keyboard.
     */
    override fun onComputeInsets(outInsets: InputMethodService.Insets) {
        super.onComputeInsets(outInsets)
        if (isFullscreenMode) return
        val frame = keyboardFrame ?: return
        // While the search or the skin-tone popup shows, the whole window takes touches: a tap on the
        // scrim ends the search, and one anywhere off the popup (also over the app) only closes it.
        val modal = frame.searching || frame.popupBoundsInWindow(emojiPopupBounds)
        if (frame.isFloating) {
            computeFloatingInsets(frame, outInsets)
            if (modal) outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_FRAME
            return
        }
        val top = frame.keyboardTopInWindow()
        if (top < 0) return
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        if (modal) outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_FRAME
    }

    private fun computeFloatingInsets(frame: KeyboardFrame, outInsets: InputMethodService.Insets) {
        val windowBottom = if (frame.height > 0) frame.bottomInWindow() else window?.window?.decorView?.height ?: return
        val plan = floatingInsets
        plan.reset(windowBottom)
        if (frame.cardBoundsInWindow(floatingBox)) plan.addTouchable(floatingBox[0], floatingBox[1], floatingBox[2], floatingBox[3])
        outInsets.contentTopInsets = plan.contentTop
        outInsets.visibleTopInsets = plan.visibleTop
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.setEmpty()
        for (i in 0 until plan.count) {
            outInsets.touchableRegion.op(plan.left(i), plan.top(i), plan.right(i), plan.bottom(i), android.graphics.Region.Op.UNION)
        }
    }

    /** Number and phone fields show only the pad, like Gboard, unless a clip or login is waiting. */
    private fun updatePadStrip() {
        val box = stripBoxRef ?: return
        val s = strip
        val padOnly = s != null && StripModeRules.collapses(s.mode, pad = keys?.layout?.standalonePad == true)
        val height = if (padOnly) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
        keyboardFrame?.padShadow = padOnly
        val lp = box.layoutParams ?: return
        if (lp.height != height) {
            lp.height = height
            box.layoutParams = lp
        }
    }

    // region editor lifecycle

    /** Which field a login request ([onCreateInlineSuggestionsRequest]) is for, from input's starts. */
    private val autofillRequestField = AutofillRequestField()

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        autofillRequestField.onStartInput(attribute, SystemClock.uptimeMillis())
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        StripTrace.startField()
        StripTrace.watchFrames { isInputViewShown }
        // The strip is rebuilt for this field below, not held for a panel still lingering from before.
        endChoiceClose()
        ComposingTaps.forget()
        if (appearanceKey() != appliedAppearanceKey) {
            setInputView(onCreateInputView())
        }
        stripField = StripModeRules.FieldInfo(info.inputType)
        // The clip on offer follows into a new field (Gboard), also one a committed word hid in the last
        // field, while it is younger than its lifetime; a restart of the same field keeps it hidden. An
        // Undo stays with the old field.
        val fieldKey = ClipChipState.FieldKey(info.packageName, info.fieldId, info.fieldName, info.inputType, info.hintText?.toString())
        clipChip.onFieldStart(restarting, fieldKey, SystemClock.elapsedRealtime())
        strip?.removeCallbacks(stripSettle)
        strip?.resetHold()
        endWordsHold()
        demoLink = KeyboardDemo.status(this)
        // The pretend Mac's clip goes with the demo; a real Mac clip keeps the normal rules.
        if (demoLink == null) clipChip.onDemoEnded(SystemClock.elapsedRealtime())
        val demoClip = KeyboardDemo.takeMacClip(this)?.also { clipChip.onMacClip(it, SystemClock.elapsedRealtime(), demo = true) }
        demoMacClip = MacDemoClip.kept(demoMacClip, demoClip, live = demoLink != null)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val flags = info.inputType and InputType.TYPE_MASK_FLAGS
        field = when {
            cls == InputType.TYPE_CLASS_NUMBER -> if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) FieldKind.PASSWORD else FieldKind.NUMBER
            cls == InputType.TYPE_CLASS_PHONE -> FieldKind.PHONE
            cls == InputType.TYPE_CLASS_DATETIME -> FieldKind.NUMBER
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> FieldKind.PASSWORD
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> FieldKind.EMAIL
            variation == InputType.TYPE_TEXT_VARIATION_URI -> FieldKind.URL
            else -> FieldKind.TEXT
        }
        val typing = FieldTyping.of(info.inputType, info.imeOptions)
        suggestionsOff = !typing.words
        autocorrectOff = !typing.corrects
        exactField = typing.exact
        multiLine = flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        enterAction = if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) {
            EditorInfo.IME_ACTION_NONE
        } else {
            info.imeOptions and EditorInfo.IME_MASK_ACTION
        }
        selStart = info.initialSelStart
        selEnd = info.initialSelEnd
        beforeCursor.restart(selStart, selEnd)
        warmBeforeCursor()
        composing.clear()
        lastCommittedWord = null
        correction = null
        doubleSpaceUndo = false
        shiftHeld = false
        swipeDeleteAnchorEnd = -1
        swipeDeleteBeforeText = ""
        swipeDeleteSpan = 0
        deleteSwiping = false
        pendingRecomposeAfterDelete = false
        strip?.removeCallbacks(deleteQuiet)
        deleteSettleHeld = false
        deleteSettleStop = null
        heldDeleteWord.clear()
        autoSpace = false
        glideSession.clear()
        glideLive = emptyList()
        exitEmojiSearch(restoreEmojiPanel = false)

        adoptSubtypePickedWhileAway()
        keyLayout = prefs.keyLayout
        suggestionLanguages = prefs.suggestionLanguages
        syncSubtypes(makeCurrent = true)
        startSuggestions(info)

        val enterLook = when {
            multiLine && enterAction in listOf(EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED) -> EnterLook.NEWLINE
            enterAction == EditorInfo.IME_ACTION_SEARCH -> EnterLook.SEARCH
            enterAction == EditorInfo.IME_ACTION_SEND -> EnterLook.SEND
            enterAction == EditorInfo.IME_ACTION_NEXT -> EnterLook.NEXT
            enterAction == EditorInfo.IME_ACTION_PREVIOUS -> EnterLook.PREVIOUS
            enterAction == EditorInfo.IME_ACTION_GO -> EnterLook.GO
            enterAction == EditorInfo.IME_ACTION_DONE -> EnterLook.DONE
            else -> EnterLook.NEWLINE
        }
        applyKeyboardConfig(layoutName = "letters", enterLook = enterLook, shift = ShiftState.OFF)
        changeKeyboard?.dismiss()
        textEditState.reset()
        closePanel(animate = false)
        updateAutoShift()
        applySystemBarsAppearance()
        offerSystemClip()
        refreshStripNow()
    }

    private fun applyKeyboardConfig(layoutName: String, enterLook: EnterLook, shift: ShiftState) {
        theme.vibrateEnabled = prefs.vibrate
        keys?.apply {
            this.locale = primaryLanguage.locale
            this.vibrateEnabled = prefs.vibrate
            lettersLayout = lettersPage()
            layout = when (field) {
                FieldKind.NUMBER -> Layouts.numbers(phone = false)
                FieldKind.PHONE -> Layouts.numbers(phone = true)
                else -> when (layoutName) {
                    "symbols" -> emojiSearch.symbols(field, showLanguageKey)
                    "more" -> emojiSearch.moreSymbols(field, showLanguageKey)
                    "numbers" -> Layouts.numbers(phone = false, allowReturnToLetters = true)
                    else -> lettersPage()
                }
            }
            this.enterLook = enterLook
            spaceLabel = SuggestionLanguage.spaceLabel(suggestionLanguages)
            spaceLongPressAvailable = languageCardOnSpace
            this.shift = shift
            // A new field opens on the letters; a rebuilt view reopening a symbols page keeps its state.
            if (layout.name != "symbols" && layout.name != "more") symbolReturn.onLeaveSymbols()
        }
        updatePadStrip()
        updateGlide()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        KeyLatencyTrace.flush()
        // The panel dropped just below must not rebuild the strip for a field that is going.
        endChoiceClose()
        keys?.cancelAll()
        endGlideLoneWord(refresh = false)
        changeKeyboard?.dismiss()
        // The field's logins go with it; one still inflating is dropped when it arrives.
        autofillGeneration++
        AutofillTrace.startField()
        AutofillTrace.finish(autofillGeneration)
        showAutofill(emptyList())
        clipChip.endDeleteRun()
        clipChip.onFieldClosed()
        endWordsHold()
        imeConsumesInput.finish()
        // The word still being typed stays in the field as typed: the person kept it. Like Gboard, it is
        // learned from this one keep, and autocorrect leaves it alone from now on where Space would have
        // made it another word ("helo"); a word glued to the text before it was never Space's to correct.
        // A word taken up again after it was committed (Delete back into it) was learned then, and a part
        // of one left half deleted was never typed: neither is learned again. In Schweizerdeutsch nothing
        // is: a word learned once is offered from then on, and one nobody ended is no first use.
        val onClose = CommitRules.onFieldClose(
            prefs, primaryLanguage, composing, learning(), composingResumed, composingGlued, autocorrectOff,
        )
        if (onClose != CommitRules.OnClose.NOTHING) {
            val kept = composing.toString()
            val context = composingContext ?: TypingContext.NONE
            if (onClose == CommitRules.OnClose.KEEP) {
                suggestionEngine.keep(kept, context, taps = ComposingTaps.of(kept))
            } else {
                learn(kept, context)
            }
        }
        composing.clear()
        lastCommittedWord = null
        shiftHeld = false
        suggestionEngine.flush()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        ComposingTaps.forget()
        // Whatever field opens next is a new one, also with the very same attributes ([ClipChipState.onFieldStart]).
        clipChip.onFieldClosed()
        super.onFinishInput()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        val glideSelAt = glideSelStamp()
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Whether the keyboard followed its own edits up to here, so a report elsewhere is someone else's move.
        val tracked = beforeCursor.tracking
        val report = beforeCursor.onSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (report == SelectionReport.BELATED) {
            // The editor is still catching up with the keyboard's own edits (fast typing: "love " reported
            // after "p" started the next word). Nothing moved but them: the word being typed, the pick's
            // space, the predictions and a delete's Undo all stay, and the cursor is where they lead.
            selStart = beforeCursor.expectedStart
            selEnd = beforeCursor.expectedEnd
            if (textEditPanel?.visibility == View.VISIBLE) syncTextEdit()
            return
        }
        selStart = newSelStart
        selEnd = newSelEnd
        val foreign = report == SelectionReport.FOREIGN
        if (autoSpace && composing.isEmpty()) {
            // The space after a picked word stays replaceable only while the cursor stays after it. After
            // an edit the keyboard did not follow, the pick's own report is the only one expected.
            autoSpaceReports++
            if (if (tracked) foreign else autoSpaceReports > 1) autoSpace = false
        }
        if (tapDeleteCursor >= 0 && newSelEnd <= tapDeleteCursor) tapDeleteCursor = -1
        if (report.endsComposing(composing.isNotEmpty(), newSelStart, newSelEnd, candidatesStart, candidatesEnd)) {
            currentInputConnection?.finishComposingText()
            beforeCursor.composingFinished()
            composing.clear()
            glideSession.clear()
            lastCommittedWord = null
            correction = null
            doubleSpaceUndo = false
            autoSpace = false
            refreshStrip()
        } else if (foreign && (newSelStart != oldSelStart || newSelEnd != oldSelEnd)) {
            // The keyboard's own edits keep a double-space period's undo and already set the next word's
            // context; only a move elsewhere ends the one and re-reads the other.
            doubleSpaceUndo = false
            if (composing.isEmpty() && lastCommittedWord != null) recheckNextWordContext(newSelStart, newSelEnd)
        }
        // The cursor left where the deletes put it (a tap in the app, a selection, the field cleared):
        // their text is no longer offered back. A swipe across Delete selects the words it takes, so it is
        // left alone.
        if (swipeDeleteAnchorEnd < 0 && !deleteSwiping && clipChip.deleteUndo.onSelection(newSelStart, newSelEnd, SystemClock.elapsedRealtime())) {
            refreshStrip()
        }
        // A glided word is finished text: only the session can tell the cursor has left it.
        if (composing.isEmpty() && glideSession.selectionChanged(newSelStart, newSelEnd)) refreshStrip()
        if (pendingRecomposeAfterDelete) {
            // The report of the last delete: the strip settles where it left the cursor.
            pendingRecomposeAfterDelete = false
            strip?.removeCallbacks(deleteQuiet)
            settleAfterDelete()
        }
        if (composing.isEmpty()) updateAutoShift()
        if (textEditPanel?.visibility == View.VISIBLE) syncTextEdit()
        StripTrace.glideSel(glideSelAt)
    }

    // endregion

    // region keys

    /** Key-press haptics, also with the system's touch feedback off ([KeyHaptics]). */
    private val keyHaptics by lazy(LazyThreadSafetyMode.NONE) { KeyHapticPlayer(this) }

    override fun onKeyFeedback(kind: KeyFeedback) {
        KeyLatencyTrace.keyDown()
        // A key goes down: a glided word shown alone gets its alternatives now.
        if (glideLoneWord.active) endGlideLoneWord()
        StripTrace.key(kind)
        // One haptic per press, none on release; nothing at all with vibration off (the default).
        keyHaptics.perform(
            keys,
            if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS else HapticFeedbackConstants.KEYBOARD_TAP,
            prefs.vibrate,
        )
        if (prefs.sound) {
            val fx = when (kind) {
                KeyFeedback.DELETE -> AudioManager.FX_KEYPRESS_DELETE
                KeyFeedback.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                KeyFeedback.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                KeyFeedback.STANDARD -> AudioManager.FX_KEYPRESS_STANDARD
            }
            audioManager?.playSoundEffect(fx, -1f)
        }
    }

    override fun onKeyFeedback() = onKeyFeedback(KeyFeedback.STANDARD)

    override fun onKeyReleaseFeedback() {
        // Single crisp press haptic only (no double-pulse buzz on release), matching Gboard's linear-motor feel.
    }

    override fun onText(text: String) {
        val backToLetters = symbolReturn.onTyped(text)
        if (emojiSearchActive) {
            emojiQuery.append(text)
            refreshEmojiSearch()
            if (!shiftHeld && keys?.shift == ShiftState.ON) keys?.shift = ShiftState.OFF
            return
        }
        val ic = currentInputConnection ?: return
        strip?.toolbarForced = false
        val glideBatch = settleGlide(text)
        // Typing ends a paste's Undo; the clip on offer waits behind the suggestions, as on Gboard.
        clipChip.onInput()
        correction = null
        doubleSpaceUndo = false
        val isWord = text.length == 1 && TextRules.isWordChar(text[0]) && field != FieldKind.NUMBER && field != FieldKind.PHONE
        if (isWord && !suggestionsOff && field != FieldKind.PASSWORD) {
            resumeWordAfterHeldDelete()
            if (composing.isEmpty()) startWord()
            lastCommittedWord = null
            ComposingTaps.append(composing, text)
            ic.setComposingText(composingText(composing), 1)
            beforeCursor.composing(composing.length)
        } else {
            // A mark ends what a held Delete left on the strip: the word it stopped at is no longer the last.
            heldDeleteWord.clear()
            if (composing.isEmpty()) beforeCursor.notComposing()
            if (TextRules.attachesToWord(text)) separatorAfterUncomposedWord(ic, readAfter = true)
            ic.beginBatchEdit()
            // The mirror says whether the pick's space is still there. Once the editor reported the pick where
            // the keyboard expected it, with the cursor followed since, the space lasts until a move elsewhere
            // (onUpdateSelection); before that report (an editor may drop the space) one char is read.
            if (autoSpace && TextRules.takesPickedSpace(text, exactField) &&
                (beforeCursor.known()?.endsWith(" ") ?: ((beforeCursor.tracking && autoSpaceReports > 0) || ic.getTextBeforeCursor(1, 0)?.toString() == " "))
            ) {
                // In an address the mark joins the word ("github."); elsewhere the space moves after it.
                val moved = TextRules.movesPickedSpace(text, exactField)
                val out = if (moved) "$text " else text
                ic.deleteSurroundingText(1, 0)
                ic.commitText(out, 1)
                beforeCursor.committed(out, deletedBefore = 1)
                autoSpace = moved
                autoSpaceReports = 0
            } else {
                if (composing.isNotEmpty()) {
                    val punctuation = TextRules.attachesToWord(text)
                    finishWord(autocorrect = punctuation, separator = "", readContext = false, endsOffer = punctuation)
                }
                ic.commitText(text, 1)
                beforeCursor.committed(text)
                // "teh." with the correction still coming: it will keep the mark after the word.
                spaceCorrector.followedBy(text)
                autoSpace = false
            }
            ic.endBatchEdit()
            lastCommittedWord = null
        }
        if (glideBatch) ic.endBatchEdit()
        KeyLatencyTrace.committed()
        StripTrace.commit(composing.length)
        // Keep Shift ON while physically held (chorded typing); drop after 1 letter on tap.
        if (!shiftHeld && keys?.shift == ShiftState.ON) keys?.shift = ShiftState.OFF
        if (!isWord) updateAutoShift()
        refreshStrip()
        if (backToLetters) returnToLetters()
    }

    override fun onSpace() {
        if (emojiSearchActive) {
            if (emojiQuery.isNotEmpty() && !emojiQuery.endsWith(' ')) {
                emojiQuery.append(' ')
                refreshEmojiSearch()
            }
            return
        }
        val ic = currentInputConnection ?: return
        strip?.toolbarForced = false
        clipChip.endDeleteRun()
        // The space ends what a held Delete left on the strip, before the editor reports it.
        heldDeleteWord.clear()
        if (settleGlide(null)) ic.endBatchEdit()
        correction = null
        doubleSpaceUndo = false
        val now = SystemClock.elapsedRealtime()
        if (composing.isNotEmpty()) {
            ic.beginBatchEdit()
            finishWord(autocorrect = true, separator = " ")
            ic.endBatchEdit()
            KeyLatencyTrace.committed()
        } else {
            // The space goes in before anything is read ([CommitFirst.spaceKey]: its batch, then the latency
            // mark): what it followed, when the mirror does not know, is read once after the commit
            // (readAfterCommit, or the strip's rebuild).
            val doubleSpace = prefs.doubleSpacePeriod && !suggestionsOff && !exactField && TouchRules.isDoubleSpace(now, lastSpaceAt)
            when (val press = commitFirst.spaceKey(commitFirstEditor, doubleSpace, spaceCommitted)) {
                CommitFirst.Space.Period -> {
                    doubleSpaceUndo = true
                    doubleSpaceAt = beforeCursor.expectedStart
                    lastCommittedWord = TypingContext.START
                }
                is CommitFirst.Space.After -> {
                    separatorAfterUncomposedWord(ic, press.before)
                    lastCommittedWord = TextRules.typingContext("${press.before} ")
                    spaceCorrector.followedBy(" ")
                }
                CommitFirst.Space.Unread -> {
                    lastCommittedWord = null
                    spaceCorrector.followedBy(" ")
                    postReadAfterCommit()
                }
            }
        }
        autoSpace = false
        lastSpaceAt = now
        // Gboard rule: Space on a symbols page returns to letters once a symbol was typed there.
        val k = keys
        if (symbolReturn.shouldReturnOnSeparator()) returnToLetters()
        if (!shiftHeld && k?.shift == ShiftState.ON) k.shift = ShiftState.OFF
        updateAutoShift()
        refreshStrip()
    }

    /**
     * Ends the word being typed: applies a confident correction, commits it and [separator]. [readContext]
     * false (on the key path) corrects only when the word's context is known without an editor read.
     * [endsOffer]: a separator follows the word (Space, punctuation, Enter), which ends the clip on offer
     * as on Gboard; a word only finished before something else (the emoji panel, a glide, a chip paste)
     * leaves the offer alone.
     */
    private fun finishWord(
        autocorrect: Boolean,
        separator: String,
        readContext: Boolean = true,
        endsOffer: Boolean = separator.isNotEmpty(),
        waitMs: Long = 0L,
    ) {
        val ic = currentInputConnection ?: return
        val typed = composing.toString()
        composing.clear()
        if (typed.isEmpty()) {
            if (separator.isNotEmpty()) {
                ic.commitText(separator, 1)
                beforeCursor.committed(separator)
            }
            return
        }
        // In Schweizerdeutsch, whether the word is glued to the text before it decides whether it is learned:
        // a word ended before its context was read (punctuation on the key path) reads it now.
        if (composingContext == null && primaryLanguage.ownWordsFirst && learning()) readComposingContext(typed)
        val fix = if (CommitRules.correctsOnCommit(prefs, primaryLanguage, autocorrect, suggestionsOff, autocorrectOff)) {
            computeAutoCorrection(typed, readContext, waitMs)
        } else {
            null
        }
        val final = fix ?: typed
        ic.commitText(final + separator, 1)
        beforeCursor.committed(final + separator)
        if (endsOffer) clipChip.onWordCommitted()
        val context = composingContext ?: TypingContext.NONE
        lastCommittedWord = if (separator == " ") context.then(final) else null
        if (fix != null) correction = Correction(typed, fix, separator, context)
        // Committed as typed for want of an answer: corrected in place when it comes.
        spaceCorrector.committed(typed, separator, context)
        // In Schweizerdeutsch a piece of an address glued to the text before it is no word to learn.
        if (CommitRules.learnsCommitted(primaryLanguage, composingGlued)) learn(final, context)
    }

    override fun onDelete(repeat: Int) {
        // Delete takes one character (one whole emoji) per call, tap or held repeat: Gboard never speeds up to words.
        val first = TouchRules.isFirstOfPress(repeat)
        tapDeleteCursor = -1
        if (emojiSearchActive) {
            if (emojiQuery.isNotEmpty()) {
                emojiQuery.setLength((emojiQuery.length - Graphemes.lastLength(emojiQuery)).coerceAtLeast(0))
                refreshEmojiSearch()
            }
            return
        }
        val ic = currentInputConnection ?: return
        strip?.toolbarForced = false
        // A new press ends what the last held run left on the strip; its own release settles it again.
        heldDeleteWord.clear()
        // The editor may not have reported the keyboard's latest edits yet (fast typing): delete where they
        // leave the cursor, not where the last report put it.
        if (beforeCursor.tracking) {
            selStart = beforeCursor.expectedStart
            selEnd = beforeCursor.expectedEnd
        }
        // A press's first delete (a tap, or a hold's first repeat) takes a glided word whole.
        if (deleteGlidedWord(if (first) 0 else repeat)) return
        autoSpace = false
        lastCommittedWord = null

        // Backspace right after a double-space period puts back the two spaces that were typed (Gboard, LatinIME).
        if (first && doubleSpaceUndo) {
            doubleSpaceUndo = false
            lastSpaceAt = 0L
            // Only with the cursor still right after the ". ": an edit since (a pasted clip) moved it.
            val still = !beforeCursor.tracking || beforeCursor.expectedStart == doubleSpaceAt
            if (still && (beforeCursor.at(selStart, selEnd)?.endsWith(". ") ?: (ic.getTextBeforeCursor(2, 0)?.toString() == ". "))) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(2, 0)
                ic.commitText(TouchRules.DOUBLE_SPACE_REVERT, 1)
                ic.endBatchEdit()
                beforeCursor.replaced(". ", TouchRules.DOUBLE_SPACE_REVERT)
                updateAutoShift()
                requestStripRefresh()
                return
            }
        }
        doubleSpaceUndo = false

        // Delete right after an autocorrection brings back what you typed (with its space, like Gboard),
        // counts it once and keeps it: autocorrect leaves that word alone from now on.
        val undo = correction
        correction = null
        if (first && undo != null) {
            val expected = undo.corrected + undo.separator
            val mirrored = beforeCursor.at(selStart, selEnd)
            if (mirrored?.endsWith(expected) ?: (ic.getTextBeforeCursor(expected.length, 0)?.toString() == expected)) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(expected.length, 0)
                ic.commitText(undo.typed + undo.separator, 1)
                ic.endBatchEdit()
                // Same length, so the cursor ends where it was: the mirror must learn the text changed.
                beforeCursor.replaced(expected, undo.typed + undo.separator)
                rejectedCorrections.add(UserHistory.keyOf(undo.typed))
                // A spelling it undid is kept from now on, not only for this session: Space leaves it as typed,
                // as on Gboard. An apostrophe or a capital undone ("its", "i") is learned, per context.
                if (learning()) {
                    suggestionEngine.unlearn(undo.corrected, undo.context)
                    suggestionEngine.keep(undo.typed, undo.context, undone = undo.corrected)
                }
                requestStripRefresh()
                return
            }
        }
        if (composing.isNotEmpty()) {
            val end = composing.length
            val cut = end - Graphemes.lastLength(composing)
            // The word being typed went entirely: a whole word is gone.
            recordDelete(composing.substring(cut, end), held = repeat > 0, wordGone = cut == 0)
            composing.setLength(cut)
            ic.setComposingText(composingText(composing), 1)
            beforeCursor.composing(composing.length)
            if (composing.isEmpty()) {
                // Deleted back to nothing: the strip predicts the word after the text before it, as Gboard
                // does ("are you " -> I, doing, in), or shows its toolbar at a sentence start ("Hi. ").
                lastCommittedWord = contextBeforeEmptiedWord()
                updateAutoShift()
            }
            requestStripRefresh()
            return
        }
        beforeCursor.notComposing()
        if (selEnd > selStart) {
            tapDeleteCursor = selStart
            // A selection was cut, not deleted by the run: Gboard offers no Undo for it.
            clipChip.endDeleteRun()
            ic.commitText("", 1)
            beforeCursor.selectionDeleted()
        } else {
            // One whole emoji (👍🏽, 🇨🇭, 👨‍👩‍👧‍👦) or one character, deleted synchronously so the cursor and
            // selection stay in sync (no async KEYCODE_DEL race). The text before the cursor comes from
            // the mirror of the keyboard's own earlier reads while it is current, so a Delete tap rarely
            // waits on an editor read; otherwise it is read once here.
            val mirrored = beforeCursor.at(selStart, selEnd)
            val before = mirrored ?: ic.getTextBeforeCursor(GRAPHEME_LOOKBACK, 0)
            val count = if (before != null) Graphemes.lastLength(before) else 0
            // A swipe on the next press, before the editor reports this delete, anchors where it leaves the cursor.
            if (selStart > 0) tapDeleteCursor = (selStart - count.coerceAtLeast(1)).coerceAtLeast(0)
            if (before == null || count == 0 || !ic.deleteSurroundingText(count, 0)) {
                beforeCursor.clear()
                clipChip.endDeleteRun()
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            } else {
                recordDelete(
                    before.subSequence(before.length - count, before.length),
                    held = repeat > 0,
                    wordGone = DeleteUndo.reachesWordStart(before, count, atFieldStart = selStart - count <= 0),
                )
                if (mirrored != null) beforeCursor.deleted(count) else beforeCursor.deleted(before, count, GRAPHEME_LOOKBACK)
            }
        }
        updateAutoShift()
        requestStripRefresh()
    }

    /**
     * Keeps what a delete removed for Gboard's Undo chip ([DeleteUndo]): [held] says a repeat of a held
     * Delete took it (taps never offer Undo), [wordGone] that it reached a word's start. Never in
     * passwords (no copy of them is kept) or on the pads.
     */
    private fun recordDelete(
        removed: CharSequence,
        held: Boolean,
        wordGone: Boolean,
        cursorBefore: Int = selStart.takeIf { it == selEnd } ?: -1,
    ) {
        if (!deleteUndoAllowed()) return
        clipChip.deleteUndo.record(removed, SystemClock.elapsedRealtime(), held = held, wordGone = wordGone, cursorBefore = cursorBefore)
    }

    private fun deleteUndoAllowed(): Boolean = field != FieldKind.PASSWORD && StripModeRules.deleteUndoAllowed(stripField.inputType)

    override fun canDeleteBeforeCursor(): Boolean =
        if (emojiSearchActive) emojiQuery.isNotEmpty() else composing.isNotEmpty() || selEnd > selStart || selStart > 0

    /**
     * A drag from Delete became a swipe: Gboard's strip goes idle until the lift (the clip on offer, also
     * after a committed word hid it, else the toolbar), before any word is selected ([StripModeRules.resolve]).
     */
    override fun onDeleteSwipeStart() {
        deleteSwiping = true
        stripRefresher.request()
    }

    /** Gboard-style non-destructive swipe-delete: highlights N words while dragging left/right. */
    override fun onDeleteSwipeUpdate(wordCount: Int) {
        val ic = currentInputConnection ?: return
        if (swipeDeleteAnchorEnd < 0) {
            // The press that started this swipe deleted nothing (Delete acts on release or from its
            // repeat), so the swipe takes exactly the highlighted words before the cursor: where the
            // keyboard's own edits leave it, even before the editor reports them.
            val anchor = when {
                beforeCursor.tracking -> beforeCursor.expectedEnd
                tapDeleteCursor >= 0 -> tapDeleteCursor
                else -> selEnd.coerceAtLeast(selStart)
            }
            tapDeleteCursor = -1
            if (composing.isNotEmpty()) {
                ic.finishComposingText()
                composing.clear()
            }
            swipeDeleteAnchorEnd = anchor
            swipeDeleteBeforeText = ic.getTextBeforeCursor(SWIPE_DELETE_LOOKBEHIND, 0)?.toString().orEmpty()
            swipeDeleteSpan = 0
        }
        // The swipe selects and deletes text the mirror does not follow.
        beforeCursor.clear()
        val span = TouchRules.spanForWordsFromEnd(swipeDeleteBeforeText, wordCount)
        swipeDeleteSpan = span
        val start = (swipeDeleteAnchorEnd - span).coerceAtLeast(0)
        ic.setSelection(start, swipeDeleteAnchorEnd)
    }

    override fun onDeleteSwipeCommit(commit: Boolean) {
        val ic = currentInputConnection
        val anchor = swipeDeleteAnchorEnd
        val span = swipeDeleteSpan
        val swiped = swipeDeleteBeforeText.let { if (commit && span in 1..it.length) it.substring(it.length - span) else null }
        swipeDeleteAnchorEnd = -1
        swipeDeleteBeforeText = ""
        swipeDeleteSpan = 0
        deleteSwiping = false
        if (ic == null) {
            stripRefresher.request()
            return
        }
        beforeCursor.clear()
        if (commit && span > 0) {
            if (anchor >= 0) {
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingText(span, 0)
            }
            lastCommittedWord = null
            autoSpace = false
            correction = null
            // The swiped words join the run: from the lift the strip shows all of it, plain and centred,
            // and a tap puts it back (Gboard 15.1, rec_undo_chip).
            if (swiped != null && deleteUndoAllowed()) {
                clipChip.deleteUndo.swiped(swiped, SystemClock.elapsedRealtime(), cursorBefore = if (anchor >= 0) anchor else selStart)
            }
        } else if (anchor >= 0) {
            ic.setSelection(anchor, anchor)
        }
        // The swipe was the press: a swipe called off ends it like a lift.
        clipChip.deleteUndo.released(SystemClock.elapsedRealtime())
        updateAutoShift()
        requestStripRefresh()
    }

    override fun onDeleteRelease() {
        // A held Delete's Undo shows once the finger is up and the deleting has settled: wake the strip for it.
        if (clipChip.deleteUndo.released(SystemClock.elapsedRealtime())) refreshStrip()
        heldDeleteWord.clear()
        if (suggestionsOff || composing.isNotEmpty()) return
        // A held run settles one behind (the words after a word it stopped right after, or the completions
        // of the fragment it took a letter of last); a tap takes the word up again. Set only for a settle
        // this release starts.
        deleteSettleHeld = clipChip.deleteUndo.heldPress
        deleteSettleStop = clipChip.deleteUndo.lastDeleted
        // The strip settles on what the deletes left ([DeleteSettle]) where the editor says the cursor is:
        // at once when it already reported the last delete (a held run's reports arrive during the hold),
        // else when that report comes (onUpdateSelection), so the word is never recomposed a char off.
        strip?.removeCallbacks(deleteQuiet)
        when (DeleteSettle.waitAtRelease(beforeCursor.tracking, beforeCursor.expectedStart, beforeCursor.expectedEnd, selStart, selEnd)) {
            DeleteSettle.Wait.NONE -> {
                pendingRecomposeAfterDelete = false
                settleAfterDelete()
            }
            DeleteSettle.Wait.REPORT -> pendingRecomposeAfterDelete = true
            DeleteSettle.Wait.REPORT_OR_QUIET -> {
                pendingRecomposeAfterDelete = true
                strip?.postDelayed(deleteQuiet, DeleteSettle.QUIET_MS)
            }
        }
    }

    /** No report followed an untracked delete's release: the last one, from the hold, is where it left the cursor. */
    private val deleteQuiet = Runnable {
        if (pendingRecomposeAfterDelete) {
            pendingRecomposeAfterDelete = false
            settleAfterDelete()
        }
    }

    /**
     * Gboard's strip after deleting ([DeleteSettle]): after a tap, the word right before the cursor taken
     * up again for its completions, the next word predicted after a word and its space, or the idle strip.
     * After a held run, one behind, for the text before its last delete: the words after a word it stopped
     * right after ("The quick brown|": bag, is, and), or the completions of the fragment whose letter it
     * took last ("The quick brown |" after the "f": f, for, fine), nothing composed. Reads only what the
     * mirror does not know.
     */
    private fun settleAfterDelete() {
        val held = deleteSettleHeld
        val stop = deleteSettleStop
        deleteSettleHeld = false
        deleteSettleStop = null
        if (suggestionsOff || composing.isNotEmpty() || selStart != selEnd) return
        val ic = currentInputConnection ?: return
        val before = beforeCursor.at(selStart, selEnd)
            ?: ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.also { beforeCursor.remember(it, CONTEXT_CHARS, selStart) }
            ?: return
        when (val settle = DeleteSettle.after(before, ic.getTextAfterCursor(1, 0), held, stop)) {
            DeleteSettle.Recompose -> {
                lastCommittedWord = null
                tryRecomposeWordBeforeCursor(before)
            }
            is DeleteSettle.Predict -> {
                lastCommittedWord = settle.context
                if (settle.afterWord) heldDeleteWord.settled(selStart, settle.context)
            }
            is DeleteSettle.Behind -> {
                // The fragment's completions as it stood ([rebuildStrip]); nothing goes back into the field.
                lastCommittedWord = null
                heldDeleteWord.settled(selStart, settle)
            }
            DeleteSettle.Idle -> lastCommittedWord = null
        }
        refreshStrip()
    }

    /**
     * A letter right where a held Delete stopped at a word's end or inside it takes what is left of that
     * word up again, as Gboard does ("brown" + "s" composes "browns", "bro" + "w" composes "brow"); after a
     * space (the "f" of "fox" gone), anywhere else, or after any other input, it starts a new word.
     */
    private fun resumeWordAfterHeldDelete() {
        if (!heldDeleteWord.takeForLetter(cursorStart(), cursorEnd()) || composing.isNotEmpty()) return
        val ic = currentInputConnection ?: return
        val before = beforeCursor.at(selStart, selEnd) ?: ic.getTextBeforeCursor(CONTEXT_CHARS, 0) ?: return
        tryRecomposeWordBeforeCursor(before)
    }

    /**
     * Where the keyboard's own edits leave the cursor, reported or not: what a held Delete's strip is
     * checked against, so a key the editor has not reported yet already ends it.
     */
    private fun cursorStart(): Int = if (beforeCursor.tracking) beforeCursor.expectedStart else selStart
    private fun cursorEnd(): Int = if (beforeCursor.tracking) beforeCursor.expectedEnd else selEnd

    /**
     * A suggestion picked while the strip shows a held Delete's fragment completions, one behind
     * ([DeleteSettle.Behind]): what is left of the word in the field ([DeleteSettle.Behind.left], "bro"
     * when the run stopped at "The quick bro|" with "brow" shown) is taken up as the word being typed and
     * [onPick] replaces it with the pick and its space ("The quick brown "); when the run took the whole
     * fragment (the "f" of "fox") nothing is left and the pick goes in at the cursor, after the words before
     * the fragment ("The quick brown for "). All in one editor batch, so nothing is shown underlined. True
     * when it made the pick. [left] came from the text the settle read, and the cursor has not moved since,
     * so nothing is read here.
     */
    private fun pickAfterHeldDelete(index: Int, word: String): Boolean {
        if (emojiSearchActive || composing.isNotEmpty()) return false
        val cursor = cursorStart()
        val behind = heldDeleteWord.behindAt(cursor, cursorEnd(), composing = false) ?: return false
        heldDeleteWord.clear()
        val left = behind.left
        val ic = currentInputConnection ?: return false
        if (cursor < left.length || beforeCursor.at(cursor, cursor)?.endsWith(left) == false) return false
        ic.beginBatchEdit()
        if (left.isEmpty()) {
            lastCommittedWord = behind.context
        } else if (ic.setComposingRegion(cursor - left.length, cursor)) {
            beforeCursor.recomposed(left.length)
            ComposingTaps.forget()
            composing.append(left)
            composingContext = behind.context
            composingAfterSpace = false
            composingResumed = true
        } else {
            // An editor without composing regions: what is left goes, and the pick follows its words.
            ic.deleteSurroundingText(left.length, 0)
            beforeCursor.deleted(left.length)
            lastCommittedWord = behind.context
        }
        // It completes the fragment, even where none of it is left: learned as a completion, not a next word.
        behindPickTyped = behind.typed
        onPick(index, word)
        behindPickTyped = null
        ic.endBatchEdit()
        return true
    }

    /**
     * A suggestion picked where a held Delete stopped right after a word ([Strip.spaceBeforePick]): the
     * space after the word goes in first, in one batch with the pick, so "brown" and "bag" give "brown bag ".
     */
    override fun onSpaceBeforePick(pick: () -> Unit) {
        val ic = currentInputConnection
        if (ic == null || !heldDeleteWord.showing(cursorStart(), cursorEnd(), composing.isNotEmpty(), lastCommittedWord)) {
            pick()
            return
        }
        heldDeleteWord.clear()
        ic.beginBatchEdit()
        ic.commitText(" ", 1)
        beforeCursor.committed(" ")
        pick()
        ic.endBatchEdit()
    }

    /** Takes up the word at the end of [before] (the text before the cursor) as the word being typed. */
    private fun tryRecomposeWordBeforeCursor(before: CharSequence) {
        if (suggestionsOff || composing.isNotEmpty() || selStart != selEnd || selStart <= 0) return
        val ic = currentInputConnection ?: return
        val word = TextRules.wordBefore(before)
        if (word.isEmpty() || word.length > 40) return
        if (ic.setComposingRegion(selStart - word.length, selStart)) {
            beforeCursor.recomposed(word.length)
            ComposingTaps.forget()
            composing.append(word)
            composingContext = null
            composingAfterSpace = false
            composingResumed = true
            refreshStrip()
        }
    }

    override fun onEnter() {
        if (emojiSearchActive) {
            // Gboard's search key inserts the best match and stays in the search.
            emojiSearchBar?.topResult?.let(::onPickSearchEmoji)
            return
        }
        val ic = currentInputConnection ?: return
        strip?.toolbarForced = false
        clipChip.endDeleteRun()
        heldDeleteWord.clear()
        if (settleGlide(null)) ic.endBatchEdit()
        correction = null
        doubleSpaceUndo = false
        autoSpace = false
        lastCommittedWord = null
        separatorAfterUncomposedWord(ic)
        // What Enter sends cannot be corrected after it: it alone waits for a correction not in hand, one frame.
        if (composing.isNotEmpty()) finishWord(autocorrect = true, separator = "", endsOffer = true, waitMs = ENTER_WAIT_MS)
        // A labelled action, then the field's own (Previous, Next, Go…); a multi-line field gets "\n" as
        // text, never an Enter key event an app could read as Send; anything else gets the key event.
        val info = currentInputEditorInfo
        val press = EditorActions.enter(info?.inputType ?: 0, info?.imeOptions ?: 0, info?.actionLabel, info?.actionId ?: 0) {
            ic.performEditorAction(it)
        }
        when (press) {
            EnterPress.LINE_BREAK -> ic.commitText("\n", 1)
            EnterPress.KEY -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            EnterPress.ACTION -> Unit
        }
        // What the editor makes of Enter is its own: the next word reads its context.
        beforeCursor.clear()
        // Return to letters on Enter from a symbols page once a symbol was typed there.
        if (symbolReturn.shouldReturnOnSeparator()) returnToLetters()
        updateAutoShift()
        refreshStrip()
    }

    override fun onShift(state: ShiftState, held: Boolean) {
        // KeyTouchMachine decides tap, double-tap lock and chord; while held, typed letters keep Shift on.
        shiftHeld = held
        keys?.shift = state
    }

    override fun onSymbolChordEnd() {
        val k = keys ?: return
        val onSymbols = k.layout.name == "symbols" || k.layout.name == "more"
        returnToLetters()
        if (onSymbols) updateAutoShift()
    }

    /** The letters page: the field's, or the search keyboard while searching emoji ([EmojiSearchSession]). */
    private fun lettersPage(): KeyboardLayout =
        emojiSearch.letters(field, prefs.numberRow, keyLayout, suggestionLanguages, showLanguageKey)

    /** Space and Enter return from a symbols page only once a symbol was typed there (LatinIME's switch states). */
    private val symbolReturn = SymbolReturn(
        chordHeld = { keys?.isSymbolKeyHeld == true },
        showingSymbols = { keys?.layout?.name.let { it == "symbols" || it == "more" } },
    )

    /** Back to the letters from a symbols page: after a symbol and Space/Enter, a switch-back character, or a ?123 chord. */
    private fun returnToLetters() {
        symbolReturn.onLeaveSymbols()
        val k = keys ?: return
        if (k.layout.name == "symbols" || k.layout.name == "more") {
            k.layout = lettersPage()
        }
    }

    override fun onSwitch(type: KeyType) {
        val k = keys ?: return
        if (type == KeyType.EMOJI) {
            openEmoji()
            return
        }
        if (type == KeyType.LANGUAGE) {
            cyclePrimaryLanguage()
            return
        }
        when (type) {
            KeyType.TO_SYMBOLS -> k.setLayoutPreservingTouches(emojiSearch.symbols(field, showLanguageKey))
            KeyType.TO_MORE_SYMBOLS -> k.layout = emojiSearch.moreSymbols(field, showLanguageKey)
            KeyType.TO_NUMBERS -> k.layout = Layouts.numbers(phone = false, allowReturnToLetters = true)
            else -> k.layout = lettersPage()
        }
        if (type == KeyType.TO_SYMBOLS || type == KeyType.TO_MORE_SYMBOLS) symbolReturn.onEnterSymbols() else symbolReturn.onLeaveSymbols()
        if (type == KeyType.TO_LETTERS) updateAutoShift()
    }

    private fun cyclePrimaryLanguage() {
        if (suggestionLanguages.size <= 1) {
            // Gboard's globe with a single language moves on to the next keyboard.
            if (!switchToNextInputMethod(false)) FrogKeyboard.showPicker(this)
            return
        }
        applyLanguages(SuggestionLanguage.afterGlobe(suggestionLanguages))
    }

    /**
     * Makes [ordered] the active languages (first = primary) and refreshes keys and speller: the keys
     * take the primary language's own layout (Spanish brings its ñ key, as on Gboard), and the system's
     * current subtype follows.
     */
    private fun applyLanguages(ordered: List<SuggestionLanguage>) {
        if (composing.isNotEmpty()) {
            currentInputConnection?.finishComposingText()
            beforeCursor.committed(composing)
            composing.clear()
        }
        suggestionLanguages = ordered
        prefs.suggestionLanguages = ordered
        keyLayout = prefs.layoutFor(primaryLanguage)
        syncLexicons()
        updateGlide()
        keys?.apply {
            // Gboard builds another keyboard view for a new language, and that view draws ?123 at its
            // later size, not the process's first-view one (FirstInputView, C141c).
            setFirstInputView(false)
            locale = primaryLanguage.locale
            spaceLabel = SuggestionLanguage.spaceLabel(suggestionLanguages)
            if (layout.name == "letters") {
                layout = lettersPage()
            }
        }
        syncSubtypes(makeCurrent = true)
        refreshStrip()
    }

    /** Frog's languages as system subtypes ([LanguageSubtypes]); tells Frog's own switches from a person's pick. */
    private val subtypeSwitches = SubtypeSwitches()

    /** Android 14+ takes Frog's subtypes; below that, or once the system refused, Frog's languages live in its prefs alone. */
    private var systemSubtypes = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    private val imeId: String by lazy { android.content.ComponentName(this, FrogKeyboardService::class.java).flattenToShortString() }

    /**
     * Mirrors Frog's languages into the system, which lists them in its picker and other keyboards'
     * switchers: the enabled subtypes are the enabled languages, each on its own layout, and with
     * [makeCurrent] the primary language's subtype becomes the current one. Frog's prefs are the
     * source of truth (also when they were written while the keyboard was stopped). IPC happens only
     * when something changed. False when the system takes no subtypes from Frog (below Android 14,
     * or it refused).
     */
    private fun syncSubtypes(makeCurrent: Boolean): Boolean {
        if (!systemSubtypes || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java) ?: return false
        val specs = LanguageSubtypes.enabled(prefs.suggestionLanguages, prefs::layoutFor, java.util.Locale.getDefault().country)
        val ids = specs.map { it.id }
        val now = SystemClock.uptimeMillis()
        try {
            if (subtypeSwitches.enable(ids, now)) imm.setExplicitlyEnabledInputMethodSubtypes(imeId, ids.toIntArray())
            if (!makeCurrent) return true
            if (subtypeSwitches.current == null) subtypeSwitches.actual(imm.currentInputMethodSubtype?.hashCode())
            val primary = specs.first()
            // Within one keyboard a subtype switch only tells the keyboard (no restart, the field keeps its text).
            if (subtypeSwitches.switchTo(primary.id, now)) switchInputMethod(imeId, systemSubtype(primary))
            if (prefs.lastSubtypeId != primary.id) prefs.lastSubtypeId = primary.id
        } catch (e: RuntimeException) {
            // A SecurityException, or a system without the call: Frog's dialog still lists its languages.
            systemSubtypes = false
            subtypeSwitches.reset()
            android.util.Log.w("FrogKeyboard", "IME subtypes unavailable; the system no longer follows Frog's languages", e)
            return false
        }
        return true
    }

    /** Whether this keyboard instance has looked for a subtype picked while it was not running. */
    private var subtypesAdopted = false

    /**
     * Once per keyboard instance, before it first shows: a subtype of Frog's picked in another
     * keyboard's switcher while Frog was not running becomes the primary language, on its layout, as
     * Gboard honours such a pick ([LanguageSubtypes.pickedWhileAway]). Otherwise Frog's prefs win.
     */
    private fun adoptSubtypePickedWhileAway() {
        if (subtypesAdopted) return
        subtypesAdopted = true
        if (!systemSubtypes || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java) ?: return
        val current = runCatching { imm.currentInputMethodSubtype?.hashCode() }.getOrNull()
        subtypeSwitches.actual(current)
        val languages = prefs.suggestionLanguages
        val enabled = LanguageSubtypes.enabled(languages, prefs::layoutFor, java.util.Locale.getDefault().country).map { it.id }
        val picked = LanguageSubtypes.pickedWhileAway(current, prefs.lastSubtypeId, enabled) ?: return
        if (prefs.layoutFor(picked.language) != picked.layout) prefs.setLayoutFor(picked.language, picked.layout)
        LanguageSubtypes.languagesAfterPick(languages, picked.language)?.let { prefs.suggestionLanguages = it }
    }

    /** The declared subtype [spec] stands for: the system matches it by its id (its hash code). */
    private fun systemSubtype(spec: LanguageSubtypes.Spec): android.view.inputmethod.InputMethodSubtype =
        android.view.inputmethod.InputMethodSubtype.InputMethodSubtypeBuilder()
            .setSubtypeId(spec.id)
            .setSubtypeLocale(spec.locale)
            .setLanguageTag(spec.languageTag)
            .setSubtypeMode("keyboard")
            .setSubtypeExtraValue(spec.extraValue)
            .setIsAsciiCapable(true)
            .build()

    /**
     * The system's current subtype changed: after a pick in its "Change keyboard" dialog (or its
     * keyboard switcher) that language becomes the primary one, on the layout picked. Frog's own
     * switches arrive here too and change nothing ([SubtypeSwitches]); so does picking the primary one.
     */
    override fun onCurrentInputMethodSubtypeChanged(newSubtype: android.view.inputmethod.InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        if (!systemSubtypes) return
        val id = newSubtype.hashCode()
        if (!subtypeSwitches.onChanged(id, SystemClock.uptimeMillis())) return
        val spec = LanguageSubtypes.byId(id) ?: LanguageSubtypes.find(newSubtype.languageTag, newSubtype.extraValue) ?: return
        val current = prefs.suggestionLanguages
        val layoutChanged = prefs.layoutFor(spec.language) != spec.layout
        if (layoutChanged) prefs.setLayoutFor(spec.language, spec.layout)
        val next = LanguageSubtypes.languagesAfterPick(current, spec.language)
        if (next != null || layoutChanged) applyLanguages(next ?: current)
    }

    /** Loads the active languages' dictionaries ahead of the first keystroke. */
    private fun syncLexicons() {
        if (suggestionsOff) return
        suggestionEngine.prepare(suggestionLanguages.map { it.id }, keyLayout)
    }

    override fun onCursorDragStart() {
        // One read per side per trackpad drag instead of one per step: the whole characters (grapheme
        // clusters) on each side of the cursor. The mirror spares the read before it when it holds all
        // of that text (or at least as much as a read would return).
        val ic = currentInputConnection
        if (ic == null) {
            cursorTrack.clear()
        } else {
            val mirrored = beforeCursor.at(selStart, selEnd)?.takeIf { it.length >= selStart || it.length >= CURSOR_LOOKAHEAD }
            val before = mirrored ?: ic.getTextBeforeCursor(CURSOR_LOOKAHEAD, 0)
            cursorTrack.start(before, ic.getTextAfterCursor(CURSOR_LOOKAHEAD, 0), selStart, selEnd)
        }
        // Gboard keeps the strip's words for the whole drag: no rebuild, and a late answer is dropped.
        strip?.removeCallbacks(stripSettle)
        strip?.holdForCursorDrag()
        stripQuery = null
    }

    override fun onCursorDragEnd() {
        cursorTrack.clear()
        // Then the strip for the new cursor position, in one frame: rebuilt now, it keeps the drag's
        // content only while words it needs are computed, at most until stripSettle.
        val s = strip ?: return
        if (s.releaseCursorDrag()) {
            s.postDelayed(stripSettle, StripModeRules.SETTLE_MS)
            refreshStripNow()
        }
    }

    override fun onCursor(delta: Int) {
        val ic = currentInputConnection ?: return
        clipChip.endDeleteRun()
        beforeCursor.clear()
        if (composing.isNotEmpty()) {
            ic.finishComposingText()
            composing.clear()
            requestStripRefresh()
        }
        lastCommittedWord = null
        correction = null
        doubleSpaceUndo = false
        autoSpace = false
        val track = cursorTrack
        if (track.known) {
            // Whole characters from where the drag began: left from the selection's start, right from
            // its end, never inside 👍🏽 or 👨‍👩‍👧. At either end of the text read the steps stop, so
            // turning back moves at once.
            if (!track.move(delta)) return
            val start = track.targetStart
            val end = track.targetEnd
            if (ic.setSelection(start, end)) {
                selStart = start
                selEnd = end
                return
            }
            // The editor refused the position: arrow keys from here on.
            track.clear()
        }
        // Without the text (or a position) the editor moves by its own characters.
        val code = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(delta)) { sendDownUpKeyEvents(code) }
    }

    /**
     * Long-press on space or the globe, only with 2+ languages (with one, Gboard's held space does
     * nothing): Frog's own "Change keyboard" dialog, as Gboard opens its own ([ChangeKeyboardDialog]),
     * listing Frog's languages with the primary one current, then the other enabled keyboards. The
     * touch machine already gave the one long-press haptic; the held finger is let go of first, so it
     * types nothing and drags no cursor under the dialog. Without a keyboard window to attach the
     * dialog to, the system's picker stands in.
     */
    override fun onSpaceLongPress() {
        if (!languageCardOnSpace()) return
        keys?.cancelAll()
        val rows = ChangeKeyboardModel.rows(
            suggestionLanguages, prefs::layoutFor, primaryLanguage, java.util.Locale.getDefault().country,
            otherKeyboardsCache ?: otherKeyboards(), imeId,
        )
        // An attached dialog names its parent by that window's own token (a view's in it, as AOSP's
        // keyboard does); the keyboard window's layout token is the last resort.
        val ime = window?.window
        val tokens = listOfNotNull(keys?.windowToken, ime?.peekDecorView()?.windowToken, ime?.attributes?.token).distinct()
        // The card follows the keyboard's theme (a fixed dark theme on a light system opens it dark).
        if (tokens.any { changeKeyboard?.show(it, rows, theme.dark) == true }) return
        if (!showSystemLanguagePicker()) FrogKeyboard.showPicker(this)
    }

    /**
     * Reads [otherKeyboards] off the main thread whenever the keyboard shows, so a long-press opens the
     * dialog without the binder calls and other apps' resource loads on the frame of its haptic. A
     * keyboard enabled meanwhile is in Settings, so the keyboard shows again before the next hold.
     */
    private fun prefetchOtherKeyboards() {
        otherKeyboardsJob?.cancel()
        otherKeyboardsJob = scope.launch {
            otherKeyboardsCache = withContext(Dispatchers.Default) { otherKeyboards() }
        }
    }

    /**
     * The other enabled keyboards with their enabled subtypes, in the system's order, for the dialog's
     * rows after Frog's languages. Read in the background as the keyboard shows; on the long-press
     * itself only if that read has not finished yet.
     */
    private fun otherKeyboards(): List<ChangeKeyboardModel.OtherIme> {
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java) ?: return emptyList()
        return runCatching {
            imm.enabledInputMethodList.filter { it.id != imeId }.map { imi ->
                val app = imi.serviceInfo.applicationInfo
                val subtypes = imm.getEnabledInputMethodSubtypeList(imi, true).map { subtype ->
                    val name = runCatching { subtype.getDisplayName(this, imi.packageName, app).toString() }.getOrDefault("")
                    ChangeKeyboardModel.OtherSubtype(name, subtype.hashCode(), subtype.isAuxiliary)
                }
                ChangeKeyboardModel.OtherIme(imi.id, runCatching { imi.loadLabel(packageManager).toString() }.getOrDefault(""), subtypes)
            }
        }.getOrElse { emptyList() }
    }

    /**
     * The fallback: the system's picker with the current language checked. False when Frog's
     * subtypes are unavailable.
     */
    private fun showSystemLanguagePicker(): Boolean {
        if (!systemSubtypes) return false
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java) ?: return false
        // The dialog checks what the system has current, which may have moved without Frog (a switch
        // it ignored): ask once, then make it the primary language's.
        subtypeSwitches.actual(runCatching { imm.currentInputMethodSubtype?.hashCode() }.getOrNull())
        if (!syncSubtypes(makeCurrent = true)) return false
        subtypeSwitches.pickerOpening(SystemClock.uptimeMillis())
        imm.showInputMethodPicker()
        return true
    }

    /**
     * Whether a held space may open the "Change keyboard" dialog: 2+ languages (Gboard's rule) and not
     * while emoji search owns the keys. The view asks on every touch-down, so a language toggled from
     * the quick panel or an emoji search opened since is never stale, and a held space that would open
     * nothing neither buzzes nor swallows its space.
     */
    private val languageCardOnSpace: () -> Boolean = { suggestionLanguages.size > 1 && !emojiSearchActive }

    /** The held space was dragged sideways after its long-press: the cursor drag wins, the dialog closes. */
    override fun onSpaceLongPressCancelled() {
        changeKeyboard?.dismiss()
    }

    /**
     * Recomputes the strip right after the current touch event instead of inside it, so the edit reaches
     * the app and the next touch is handled first; several requests in one event cost one refresh.
     */
    private fun requestStripRefresh() {
        if (stripRefreshPosted) return
        stripRefreshPosted = mainHandler.post(stripRefresh)
    }

    private fun updateAutoShift() {
        val k = keys ?: return
        if (shiftHeld || k.shift == ShiftState.LOCKED || k.layout.name != "letters") return
        val ic = currentInputConnection ?: return
        val caps = prefs.autoCapitalize && field == FieldKind.TEXT && composing.isEmpty() &&
            selStart == selEnd && capsModeAtCursor(ic) != 0
        k.shift = if (caps) ShiftState.ON else ShiftState.OFF
    }

    /** The editor's caps mode at the cursor, from the mirror when it knows the text (no editor read). */
    private fun capsModeAtCursor(ic: InputConnection): Int {
        val inputType = currentInputEditorInfo?.inputType ?: 0
        val before = beforeCursor.known() ?: return ic.getCursorCapsMode(inputType)
        return android.text.TextUtils.getCapsMode(before, before.length, inputType)
    }

    // endregion

    // region suggestions

    /** Resets what the suggestions know about the field that just got focus. */
    private fun startSuggestions(info: EditorInfo) {
        composingContext = null
        composingGlued = false
        composingResumed = false
        rejectedCorrections.clear()
        spaceCorrector.clear()
        noLearning = info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        // Debug builds time Space's wait for its correction (logged by computeAutoCorrection).
        suggestionEngine.timeSpace = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        suggestionEngine.tracePriority()
        syncLexicons()
    }

    /**
     * A new word starts: it follows the word just committed, or the text the mirror knows before the
     * cursor, without an editor read on the key path. Otherwise its context is read right after the key.
     */
    private fun startWord() {
        autoSpace = false
        beforeCursor.notComposing()
        val head = if (lastCommittedWord == null) beforeCursor.known() else null
        composingContext = lastCommittedWord ?: head?.let(TextRules::typingContext)
        composingGlued = head != null && TextRules.inhibitsAutocorrect(head)
        // A committed word's context always ends in a space; otherwise the text before says.
        composingAfterSpace = lastCommittedWord != null || (head != null && BeforeCursorMirror.startsWord(head))
        composingResumed = false
    }

    /**
     * The next word's context once the word being typed is deleted back to nothing: from the mirror's text
     * before it, else the word's own context when it followed a space; null mid-token ("me@").
     */
    private fun contextBeforeEmptiedWord(): TypingContext? {
        val head = beforeCursor.known()
        return if (head != null) BeforeCursorMirror.nextWordContext(head) else composingContext?.takeIf { composingAfterSpace }
    }

    /** Selection reports since the keyboard added [autoSpace]'s space (see onUpdateSelection). */
    private var autoSpaceReports = 0
    private var contextReadPosted = false
    /** Reads the word's context once the key that started it has been committed, then asks again. */
    private val contextRead = Runnable {
        contextReadPosted = false
        if (composing.isNotEmpty() && composingContext == null) {
            readComposingContext(composing.toString())
            refreshStrip()
        }
    }

    /**
     * The question to ask about [typed] (empty: the next word), or null when the strip shows no words: at
     * a sentence start with nothing typed it shows its toolbar, as Gboard. A word whose context is not
     * known yet asks without context and without correcting until [contextRead] has read it, unless
     * [readContext] reads it now.
     */
    private fun suggestionQuery(typed: String, readContext: Boolean = false): SuggestionEngine.Query? {
        if (suggestionsOff) return null
        val context = if (typed.isEmpty()) {
            lastCommittedWord?.takeUnless(TextRules::showsToolbarAt) ?: return null
        } else {
            composingContext ?: if (readContext) {
                readComposingContext(typed)
            } else {
                if (!contextReadPosted) contextReadPosted = mainHandler.post(contextRead)
                // Until then the strip completes the letters without context rather than blank for a frame,
                // and corrects nothing (the word may be glued to the text before it).
                return SuggestionEngine.Query(typed, TypingContext.NONE, suggestionLanguages.map { it.id }, keyLayout, autoCorrect = false, ComposingTaps.of(typed))
            }
        }
        val autoCorrect = CommitRules.asksCorrection(
            prefs, primaryLanguage, typed, autocorrectOff, composingGlued, composingResumed,
            rejected = UserHistory.keyOf(typed) in rejectedCorrections,
        )
        return SuggestionEngine.Query(typed, context, suggestionLanguages.map { it.id }, keyLayout, autoCorrect, ComposingTaps.of(typed))
    }

    /**
     * The cursor moved after a word was committed: by that commit, or because the person tapped elsewhere
     * (after "@" in an address, into another sentence). Re-reads what now precedes the cursor (once per
     * commit) so predictions and the next word's context follow it; mid-token or with a selection, the
     * next word reads its own context and the strip shows no predictions.
     */
    private fun recheckNextWordContext(selStart: Int, selEnd: Int) {
        val before = if (selStart != selEnd) {
            null
        } else {
            beforeCursor.at(selStart, selEnd) ?: currentInputConnection?.getTextBeforeCursor(CONTEXT_CHARS, 0)
                ?.also { beforeCursor.remember(it, CONTEXT_CHARS, selStart) }
        }
        val context = before?.let(BeforeCursorMirror::nextWordContext)
        if (context != lastCommittedWord) {
            lastCommittedWord = context
            refreshStrip()
        }
    }

    /**
     * The words before [typed], from the mirror or else read once per word (the mirror keeps the read), and
     * whether [typed] is glued to them ("me@gmail").
     */
    private fun readComposingContext(typed: String): TypingContext {
        val head = beforeCursor.known() ?: currentInputConnection?.getTextBeforeCursor(CONTEXT_CHARS, 0)?.let { before ->
            beforeCursor.readBeforeComposing(before, typed, CONTEXT_CHARS)
            if (before.endsWith(typed)) before.subSequence(0, before.length - typed.length) else before
        }
        val context = if (head == null) {
            composingGlued = false
            composingAfterSpace = false
            TypingContext.NONE
        } else {
            composingGlued = TextRules.inhibitsAutocorrect(head)
            composingAfterSpace = BeforeCursorMirror.startsWord(head)
            TextRules.typingContext(head)
        }
        composingContext = context
        return context
    }

    private fun showAnswer(answer: SuggestionEngine.Answer) {
        val slots = if (answer.query.typed.isEmpty()) {
            // "hello " -> my, I, how: never an emoji after a committed word, as on Gboard.
            TextRules.arrangePredictions(answer.predictions.map(::caseForShift))
        } else {
            val result = answer.result
            // A word typed right with nothing to correct gets Gboard's one centre emoji ("pizza | 🍕 | Pizza").
            val emoji = if (result.typedIsValid && result.autoCorrection == null) stripEmojiFor(result.typed, result.emoji) else null
            // In Schweizerdeutsch the typed word keeps the left slot even with nothing beside it.
            val typedLeft = SuggestionLanguage.ownWordsFirst(answer.query.languages)
            TextRules.arrangeStrip(result.typed, result.suggestions, result.autoCorrection, emoji, result.besideEmoji, typedLeft)
        }
        showSlots(slots)
    }

    private val emojiPaint = android.graphics.Paint()
    private val drawableEmoji = HashMap<String, Boolean>()

    private fun canDrawEmoji(emoji: String): Boolean = drawableEmoji.getOrPut(emoji) { emojiPaint.hasGlyph(emoji) }

    /**
     * The one emoji the strip shows for [word], typed or glided, from the dictionary's [lexicon] emoji and
     * the word's smiley faces ([StripEmoji]); none while the emoji catalog is still loading.
     */
    private fun stripEmojiFor(word: String, lexicon: List<String>): String? =
        StripEmoji.forWord(word, lexicon, EmojiData.stripFacesOrNull(), EmojiData.catalogOrNull(), ::canDrawEmoji)

    private fun showSlots(slots: TextRules.StripSlots) {
        val s = strip ?: return
        s.suggestions = slots.words
        s.autoIndex = slots.autoIndex
        s.emojiSuggestions = listOfNotNull(slots.emoji)
    }

    /** Predictions follow Shift like Gboard's: "The" with Shift on, "THE" with caps lock. */
    private fun caseForShift(word: String): String = when (keys?.shift) {
        ShiftState.ON -> word.replaceFirstChar { it.titlecase(primaryLanguage.locale) }
        ShiftState.LOCKED -> word.uppercase(primaryLanguage.locale)
        else -> word
    }

    /**
     * What Space commits instead of [typed]: the decision the answer in hand for this word already carries,
     * computed at its last key ([prefetchWord]); else [typed] as is, at once, and the correction follows
     * when it comes ([SpaceCorrector]): Space never waits for the suggestion worker. Enter alone waits, at
     * most [waitMs]. [readContext] false leaves a word whose context is still unknown as typed rather than
     * read the editor.
     */
    private fun computeAutoCorrection(typed: String, readContext: Boolean = true, waitMs: Long = 0L): String? {
        val query = suggestionQuery(typed, readContext)?.takeIf { it.autoCorrect } ?: return null
        val answer = spaceCorrector.decide(query, waitMs)
        val waits = suggestionEngine.spaceWaits
        if (waitMs <= 0L && suggestionEngine.timeSpace && waits.count % WaitStats.LOG_EVERY == 0) {
            android.util.Log.d("FrogKeyboard", "WaitStats, Space's corrections: ${waits.summary()}")
        }
        // Not in hand: committed as typed, and corrected when it comes ([SpaceCorrector.committed]).
        return answer?.result?.autoCorrection
    }

    override fun onPick(index: Int, word: String) {
        if (pickAfterHeldDelete(index, word)) return
        if (emojiSearchActive) {
            pickEmojiSearchWord(word)
            return
        }
        val ic = currentInputConnection ?: return
        clipChip.endDeleteRun()
        if (pickGlideAlternative(word)) return
        val typed = composing.toString()
        val context = (if (typed.isNotEmpty()) composingContext else lastCommittedWord) ?: TypingContext.NONE
        composing.clear()
        ic.beginBatchEdit()
        ic.commitText("$word ", 1)
        ic.endBatchEdit()
        beforeCursor.committed("$word ")
        // The picked word and its space: the clip on offer ends, as after Space.
        clipChip.onWordCommitted()
        // Tapping the word as typed keeps it: autocorrect leaves it alone from now on. A next-word
        // prediction picked counts more than a word typed.
        val completed = behindPickTyped ?: typed
        // A completion picked for a piece of an address ("me@gm" -> "gmail") is no word in Schweizerdeutsch.
        if (CommitRules.learnsCommitted(primaryLanguage, glued = typed.isNotEmpty() && composingGlued)) {
            learn(word, context, StripModeRules.pickWeight(completed, word), picked = StripModeRules.pickIsPrediction(completed))
        }
        lastCommittedWord = context.then(word)
        correction = null
        doubleSpaceUndo = false
        autoSpace = true
        autoSpaceReports = 0
        lastSpaceAt = 0
        if (!shiftHeld && keys?.shift == ShiftState.ON) keys?.shift = ShiftState.OFF
        updateAutoShift()
        refreshStrip()
    }

    /** An emoji from the strip follows the word being typed (corrected as on Space): "pizza 🍕". */
    override fun onPickEmojiSuggestion(emoji: String) {
        if (emojiSearchActive) {
            onPickSearchEmoji(emoji)
            return
        }
        val ic = currentInputConnection ?: return
        clipChip.endDeleteRun()
        // After a glide the emoji takes the pending space too: "world 🌎".
        val glideBatch = settleGlide(emoji, emoji = true)
        ic.beginBatchEdit()
        if (composing.isNotEmpty()) finishWord(autocorrect = true, separator = " ")
        ic.commitText(emoji, 1)
        beforeCursor.committed(emoji)
        // A correction still coming for the word keeps the emoji after it: "the 🍕".
        spaceCorrector.followedBy(emoji)
        ic.endBatchEdit()
        if (glideBatch) ic.endBatchEdit()
        if (learning()) prefs.recordEmoji(emoji)
        lastCommittedWord = null
        correction = null
        doubleSpaceUndo = false
        autoSpace = false
        if (!shiftHeld && keys?.shift == ShiftState.ON) keys?.shift = ShiftState.OFF
        updateAutoShift()
        refreshStrip()
    }

    override fun onRemoveSuggestion(word: String) {
        suggestionEngine.block(word)
        glideSession.remove(word)
        refreshStrip()
    }

    /** False in fields that must leave no trace: passwords and other fields without words, URL and incognito fields. */
    private fun learning(): Boolean = !suggestionsOff && !exactField && !noLearning

    private fun learn(word: String, context: TypingContext, weight: Int = 1, picked: Boolean = false) {
        if (learning()) suggestionEngine.learn(word, context, weight, picked)
    }

    // endregion

    // region strip, clipboard, and inline quick panels

    /**
     * Asks for the strip to be rebuilt on the next frame, after the key's edit reached the app: any number
     * of requests in between cost one rebuild, and the key handler does no editor reads for it. What the
     * strip shows stays until then (and until a pending suggestion answer arrives). A refresh is not
     * input: the input handlers end a run of deletes themselves, and a cursor that moved away from
     * where the deletes left it ends it too ([DeleteUndo.onSelection]).
     */
    private fun refreshStrip() {
        noteFirstLetter()
        prefetchWord()
        stripRefresher.request()
    }

    /**
     * A word's first letter is committed while the strip shows a state its words replace (a chip, Undo,
     * the toolbar): its words show no sooner than [FirstLetterSwitch.MIN_MS] from now ([rebuildStrip]).
     * Only a first letter: a word taken up again (a Delete tap back into it) and a held Delete's settle
     * keep their timing. A clock an earlier word left behind restarts ([FirstLetterHold.noteLetter]).
     * A long-press panel's choice starts none ([choiceClose]): the strip changes in the frame the panel
     * goes ([onChoicesClosed]), to the words asked for at the commit, or holds for them as any rebuild does.
     */
    private fun noteFirstLetter() {
        if (composing.length != 1 || emojiSearchActive) return
        val s = strip ?: return
        firstLetter.noteLetter(
            SystemClock.uptimeMillis(),
            composing.length,
            s.hold == StripHold.LIVE && StripModeRules.waitsForWords(typed = true, showing = s.mode),
            choiceClosing = choiceClose.isClosing,
        )
        StripTrace.firstLetter(firstLetter.since)
    }

    /**
     * Asks for the word being typed as its key is handled (every key that changes it, and the read of its
     * context), not a frame later when the strip is rebuilt: the answer carries Space's autocorrection, so
     * Space finds it made ([SuggestionEngine.prefetch], [SuggestionEngine.spaceAnswer]). A first letter is
     * asked for also before its context is read, without correcting ([SuggestionEngine.asksAtKey]): its
     * words are the strip's first after a chip, and the worker starts on them at the key.
     */
    private fun prefetchWord() {
        if (composing.isEmpty() || emojiSearchActive) return
        val query = suggestionQuery(composing.toString())?.takeIf(SuggestionEngine::asksAtKey) ?: return
        // While the strip waits for a first letter's words, this answer may be the one it shows.
        suggestionEngine.prefetch(query, prefetched)
    }

    /** A [prefetchWord] answer, which the strip takes only while it waits for a first letter's words. */
    private val prefetched: (SuggestionEngine.Answer) -> Unit = { if (wordsHeld && firstLetter.active) onWordsAnswer(it) }

    /** Rebuilds the strip before returning, for paths that show it at once (a new field, a panel). */
    private fun refreshStripNow() = stripRefresher.runNow()

    /**
     * Rebuilds the strip in one go, so it goes from one kind of content to the next in a single frame
     * (Gboard's recordings show nothing in between): chip, tools and words are applied together. It never
     * waits for words: when the strip would otherwise show a frame of another state
     * ([StripModeRules.waitsForWords]), or after a cursor drag, it keeps what it shows until they are in
     * ([arrived], [onStripAnswer]) or [wordsCap] / [stripSettle] gives up on them.
     */
    private fun rebuildStrip(arrived: SuggestionEngine.Answer? = null) {
        val s = strip ?: return
        // A space committed unread: what it followed is read here if the posted read has not run yet.
        readAfterCommitNow()
        // While the space bar is a trackpad the strip keeps what it showed: nothing is rebuilt.
        if (s.hold == StripHold.FROZEN) return
        if (choiceClose.holds(SystemClock.uptimeMillis())) {
            prefetchHeldWords()
            return
        }
        // A swipe across Delete just lifted: its text shows DeleteUndo.SWIPE_SETTLE_MS later, about a frame
        // after the lift as on Gboard. Until then the strip keeps the swipe's idle look, nothing in between.
        StripModeRules.holdsForSwipeText(clipChip.deleteUndo.msUntilSwipeShows(SystemClock.elapsedRealtime()), emojiSearchActive)?.let { ms ->
            s.removeCallbacks(chipTimer)
            s.postDelayed(chipTimer, ms)
            return
        }
        // Words after a word a held Delete stopped at: a pick puts the space after that word first.
        s.spaceBeforePick = heldDeleteWord.showing(cursorStart(), cursorEnd(), composing.isNotEmpty(), lastCommittedWord) && !emojiSearchActive
        val settling = s.hold == StripHold.SETTLING
        val showing = s.mode
        val chip = stripChip()
        if (emojiSearchActive) {
            refreshToolbar(s, chip)
            updatePadStrip()
            showEmojiSearchSuggestions()
            settleStrip(s)
            return
        }

        val typed = composing.toString()
        if (typed.isEmpty()) composingContext = null
        val glided = glideStripSlots()
        // One behind after a held Delete: the completions of the fragment its last delete took a letter of.
        val behind = if (typed.isEmpty() && glided == null) heldDeleteWord.behindAt(cursorStart(), cursorEnd(), composing = false) else null
        val query = when {
            behind != null -> behindQuery(behind)
            // Next-word predictions hide a clip on offer (Gboard's nextword scene) but not an Undo chip, nor
            // the text a swipe across Delete took.
            glided == null && (typed.isNotEmpty() || (chip?.kind != Strip.ChipKind.UNDO && chip?.kind != Strip.ChipKind.RESTORE)) -> suggestionQuery(typed)
            else -> null
        }
        stripQuery = query
        // Never a wait here: words already in show in this frame; a first letter after a chip, Undo or the
        // toolbar keeps that state until its words come, so the strip goes from it to them in one frame.
        val words = StripModeRules.wordsFor(
            query = query,
            typed = query?.typed?.isNotEmpty() == true,
            showing = showing,
            settling = settling,
            gaveUp = wordsGaveUp,
            arrived = arrived,
            source = stripWords,
        ) { onWordsAnswer(it) }
        var answer = (words as? StripModeRules.Words.Ready)?.answer
        var stale = false
        var hold = words == StripModeRules.Words.Hold
        if (firstLetter.active && !settling && query != null && typed.isNotEmpty() && StripModeRules.waitsForWords(typed = true, showing = showing)) {
            // The first letter over a chip, Undo or the toolbar ([noteFirstLetter]): its words, or an earlier
            // prefix's, show no sooner than FirstLetterSwitch.MIN_MS after its commit, never in the key's own
            // frame (Gboard's 41-122 ms); an earlier prefix's show meanwhile, as Gboard's "how | hey" for "h"
            // with "hel" typed.
            val candidate = answer ?: SuggestionEngine.closer(query, SuggestionEngine.closer(query, arrived, firstLetter.buffered), suggestionEngine.latestPrefixOf(query))
            if (candidate != null) {
                val now = SystemClock.uptimeMillis()
                val step = firstLetter.offer(now, candidate, candidate.query.typed, candidate.query == query, query.typed, showing)
                StripTrace.offer(step, query.typed, candidate.query.typed)
                when (step) {
                    is FirstLetterHold.Step.Show -> {
                        answer = step.answer
                        stale = step.stale
                        hold = false
                        StripTrace.show(query.typed, step.answer.query.typed, step.stale)
                    }
                    is FirstLetterHold.Step.Wait -> {
                        // One switch at the floor, with the best words then in hand (a newer exact answer wins).
                        mainHandler.removeCallbacks(firstLetterSwitch)
                        mainHandler.postAtTime(firstLetterSwitch, step.untilMs)
                        hold = true
                    }
                    // Not this word's: the strip keeps holding, or, given up on ([wordsCap]), shows the rest.
                    FirstLetterHold.Step.Pass -> Unit
                }
            }
        }
        if (hold) {
            // Kept until these words are in; a cursor drag's hold has its own cap ([stripSettle]).
            if (!settling && !wordsHeld) {
                wordsHeld = true
                mainHandler.postDelayed(wordsCap, StripModeRules.SETTLE_MS)
                StripTrace.holdStart()
            }
            return
        }
        endWordsHold()
        refreshToolbar(s, chip)
        updatePadStrip()
        when {
            // Glide: the live guess while gliding, then the glided word's alternatives and emoji.
            glided != null -> showSlots(glided)
            query == null -> showSlots(TextRules.StripSlots.EMPTY)
            // An earlier prefix's words: the word as typed on the left, never bold, no emoji, as nothing of
            // them is what Space commits now ([FirstLetterSwitch.staleSlots]). The word's own question is
            // still out ([stripQuery]); its answer replaces them.
            answer != null -> if (stale) showSlots(FirstLetterSwitch.staleSlots(typed, answer.result.suggestions)) else showAnswer(answer)
        }
        settleStrip(s)
    }

    /**
     * Words for the strip came in: [stripQuery]'s go on as they did ([onStripAnswer]); an earlier prefix's
     * of the same word only finish a first letter's hold ([FirstLetterSwitch]).
     */
    private fun onWordsAnswer(answer: SuggestionEngine.Answer) {
        val query = stripQuery ?: return
        when {
            answer.query == query -> onStripAnswer(answer)
            wordsHeld && firstLetter.active && SuggestionEngine.sameWord(answer.query, query) -> rebuildStrip(answer)
        }
    }

    /**
     * The question for the completions of a held Delete's fragment ([DeleteSettle.Behind]): the fragment
     * alone, without the words before it ([DeleteSettle.Behind.queryContext]; Schweizerdeutsch keeps them),
     * as Gboard's one-behind strip. Nothing in the field changes, so nothing is corrected.
     */
    private fun behindQuery(behind: DeleteSettle.Behind): SuggestionEngine.Query? =
        if (suggestionsOff) null else SuggestionEngine.Query(behind.typed, behind.queryContext(suggestionLanguages), suggestionLanguages.map { it.id }, keyLayout, autoCorrect = false)

    /** The strip's words, without a way to wait for them ([StripModeRules.WordSource]). */
    private val stripWords = object : StripModeRules.WordSource<SuggestionEngine.Query, SuggestionEngine.Answer> {
        override fun latest(query: SuggestionEngine.Query) = suggestionEngine.latest(query)
        override fun answers(answer: SuggestionEngine.Answer, query: SuggestionEngine.Query) = answer.query == query
        override fun request(query: SuggestionEngine.Query, onAnswer: (SuggestionEngine.Answer) -> Unit) {
            suggestionEngine.request(query, onAnswer)
        }
    }

    /** The strip keeps what it shows for words not computed yet ([rebuildStrip]); [wordsCap] ends that. */
    private var wordsHeld = false
    /** Set while [wordsCap]'s rebuild applies the new state without the words. */
    private var wordsGaveUp = false

    /**
     * The first letter of the word the strip holds a chip, Undo or the toolbar for: when it was committed
     * ([SystemClock.uptimeMillis]), the start of [FirstLetterSwitch.MIN_MS], and the words its hold
     * switches to at [firstLetterSwitch] (its own, or an earlier prefix's).
     */
    private val firstLetter = FirstLetterHold<SuggestionEngine.Answer>()

    /** [FirstLetterSwitch.MIN_MS] after the first letter: the strip goes to the best words in hand. */
    private val firstLetterSwitch = Runnable {
        StripTrace.floor()
        if (wordsHeld && firstLetter.active) rebuildStrip(firstLetter.buffered)
    }

    /**
     * Ends a hold for words ([wordsHeld]) and its cap, and a first letter's wait. They run on [mainHandler],
     * not on the strip view, so a strip replaced or detached mid-hold ([onCreateInputView]) never strands them.
     */
    private fun endWordsHold() {
        wordsHeld = false
        mainHandler.removeCallbacks(wordsCap)
        firstLetter.end()
        mainHandler.removeCallbacks(firstLetterSwitch)
    }

    /** The words did not come within [StripModeRules.SETTLE_MS]: the new state shows without them; they follow. */
    private val wordsCap = Runnable {
        if (!wordsHeld) return@Runnable
        StripTrace.holdCap()
        wordsGaveUp = true
        try {
            refreshStripNow()
        } finally {
            wordsGaveUp = false
            // Also when that rebuild found the strip frozen by a drag (the drag's own rebuild follows): the
            // first letter's wait ends with the hold, so the next word's first letter starts its own clock.
            endWordsHold()
        }
    }

    /**
     * Words for the strip came in: shown now, or, when the strip kept another state for them (a first
     * letter over a chip or the toolbar, a cursor drag), they finish the rebuild that kept it.
     */
    private fun onStripAnswer(answer: SuggestionEngine.Answer) {
        if (strip?.hold == StripHold.SETTLING || wordsHeld) rebuildStrip(answer) else showAnswer(answer)
    }

    /** The strip's new content is applied: a cursor drag's hold ends in this same frame. */
    private fun settleStrip(s: Strip) {
        if (s.hold != StripHold.SETTLING) return
        s.removeCallbacks(stripSettle)
        s.settleCursorDrag()
    }

    /**
     * The chip on offer now: a recent clip, a paste's Undo or the text a swipe across Delete took
     * ([ClipChipState.chip]); while a finger swipes across Delete, the idle strip's clip.
     */
    private fun stripChip(password: Boolean = field == FieldKind.PASSWORD): Strip.Chip? {
        // While a swipe across Delete selects its words, the selection is the swipe's own.
        val swiping = swipeDeleteAnchorEnd >= 0
        return clipChip.chip(
            SystemClock.elapsedRealtime(),
            password = password,
            selStart = if (swiping) DeleteUndo.UNCHECKED else selStart,
            selEnd = if (swiping) DeleteUndo.UNCHECKED else selEnd,
            deleteSwiping = deleteSwiping,
        )
    }

    /**
     * The bar's own state: pinned tools for this field, the Mac button's tone, the number row of a
     * password field, the [chip] (a recent clip, a paste's Undo or a swipe's deleted text) and whether a
     * swipe across Delete keeps it idle, woken again when the chip changes by itself.
     */
    private fun refreshToolbar(s: Strip, chip: Strip.Chip?) {
        s.tools = toolbarConfig.visibleIn(field)
        s.linkTone = linkTone()
        s.passwordField = stripField.password
        s.deleteSwiping = deleteSwiping
        s.chip = chip
        autofill?.setLeadingChip(StripModeRules.autofillLead(chip, s.autofillShowing), s)
        s.removeCallbacks(chipTimer)
        clipChip.msUntilChange(SystemClock.elapsedRealtime())?.let { s.postDelayed(chipTimer, it) }
    }

    /** Green while the paired Mac is connected, amber while Frog is looking for it. */
    private fun linkTone(): Strip.Tone {
        val link = demoLink ?: status
        return when {
            !link.paired -> Strip.Tone.OFF
            link.link == Link.WIFI || link.link == Link.BLUETOOTH -> Strip.Tone.GOOD
            link.link == Link.SEARCHING -> Strip.Tone.WAITING
            else -> Strip.Tone.OFF
        }
    }

    private fun onLocalCopy(copy: ClipSync.Copy) {
        val text = copy.text
        val historyOn = toolbarPrefs.clipboardHistory
        if (!text.isNullOrBlank() && historyOn) localClips.record(text)
        // The clipboard's stamp for this copy, read with its text ([ClipSync]), so a field opening later
        // knows it ([offerSystemClip]). A Mac clip or the Undo chip keeps waiting in the bar, also with
        // clipboard history off.
        clipChip.onLocalCopy(text, historyOn, SystemClock.elapsedRealtime(), copy.stamp, System.currentTimeMillis())
        // A clip the app marked sensitive comes without its text: offered masked, as when a field opens.
        if (text == null && !copy.image) offerSystemClip()
        refreshStrip()
        if (strip?.activePanel == Strip.ActivePanel.CLIPBOARD) refreshClipPanel()
    }

    private fun clipboardManager(): android.content.ClipboardManager? = getSystemService(android.content.ClipboardManager::class.java)

    /**
     * Offers the clip already on the system clipboard, as Gboard offers a copy made while another
     * keyboard was in use ([ClipChipState.onSystemClip]): young enough, not offered before, masked when
     * the app marked it sensitive. The keyboard in use may read the clipboard. Only the description is
     * read for a clip Frog already knows or will not offer; the clip itself when it may be offered.
     */
    private fun offerSystemClip() {
        if (!toolbarPrefs.clipboardHistory) return
        val cm = clipboardManager() ?: return
        val read = runCatching { cm.primaryClipDescription }
        val desc = read.getOrNull()
        if (desc == null) {
            clipChip.log?.invoke("clipboard empty read=${read.isSuccess}")
            // Read, and empty: an app cleared the clipboard, so the phone's copy on offer is gone from it.
            if (read.isSuccess) clipChip.onClipboardEmpty()
            return
        }
        // Frog put a clip from the Mac there itself: it is offered as the Mac's.
        val label = desc.label?.toString()
        if (label == ClipSync.FROM_MAC_LABEL || label == ClipSync.FROM_MAC_IMAGE_LABEL || !desc.hasMimeType("text/*")) return
        val stamp = desc.timestamp
        val now = SystemClock.elapsedRealtime()
        val wallNow = System.currentTimeMillis()
        val age = ClipChipState.ageOf(stamp, wallNow, now)
        // Too old, or already read: the clip itself is not read.
        if (!clipChip.young(age) || clipChip.knows(stamp)) {
            clipChip.log?.invoke("system clip $stamp age=$age: not read (young=${clipChip.young(age)})")
            return
        }
        // A text clip without text (a URI or an intent) is still passed to onSystemClip: it marks the copy
        // as read, so the next field opening does not read the whole clip again for nothing.
        val text = runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull()
        // As ClipSync: one-time codes stay readable, anything else marked sensitive is masked.
        val sensitive = text != null && desc.extras?.getBoolean(ClipSync.EXTRA_IS_SENSITIVE, false) == true && !ClipRules.isOneTimeCode(text)
        clipChip.onSystemClip(text, stamp, age, sensitive, historyOn = true, now = now, wallNow = wallNow)
    }

    private fun clipRetention() = ClipRetention(ClipRetention.GBOARD_MAX_AGE_MS, toolbarPrefs.clipsClearedAt)

    private fun refreshClipPanel(resetManage: Boolean = false) {
        val now = System.currentTimeMillis()
        localClips.expire(now, ClipRetention.GBOARD_MAX_AGE_MS)
        clipPanel?.show(
            localClips.history.mergedWith(history, now, clipRetention()),
            status.macName,
            resetManage = resetManage,
            enabled = toolbarPrefs.clipboardHistory,
            paired = status.paired,
        )
        syncClipHeader()
    }

    private fun syncClipHeader() {
        val s = strip ?: return
        s.clipboardEnabled = toolbarPrefs.clipboardHistory
        s.clipEditing = clipPanel?.editing == true
    }

    override fun onChip() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.elapsedRealtime()
        val tap = clipChip.tap(now, selStart, selEnd)
        if (tap == null) {
            // A delete's Undo whose cursor moved away was dropped instead: show what is left.
            refreshStrip()
            return
        }
        when (tap) {
            is ClipChipState.Tap.Undo -> {
                // Gboard's Undo chip: take the paste back if it is still right before the cursor.
                val n = ClipChipState.undoLength(tap.text, ic.getTextBeforeCursor(tap.text.length, 0))
                if (n > 0) ic.deleteSurroundingText(n, 0)
                beforeCursor.clear()
            }
            is ClipChipState.Tap.Paste -> {
                // A glided word stays as glided (no autocorrection) before the paste.
                endGlidedWord()
                if (composing.isNotEmpty()) finishWord(autocorrect = false, separator = "")
                ic.commitText(tap.text, 1)
                beforeCursor.committed(tap.text)
            }
            is ClipChipState.Tap.Restore -> {
                // The text a swipe across Delete took, tapped on the strip: it comes back at the cursor.
                ic.beginBatchEdit()
                if (composing.isNotEmpty()) {
                    ic.finishComposingText()
                    composing.clear()
                }
                ic.commitText(tap.text, 1)
                ic.endBatchEdit()
                // The restored text is not the mirror's to follow (it may hold several words).
                beforeCursor.clear()
            }
        }
        lastCommittedWord = null
        updateAutoShift()
        refreshStrip()
    }

    /** A digit of a password field's number row: typed like its key. */
    override fun onStripText(text: String) = onText(text)

    override fun onSettings() = openApp(settings = true)

    override fun onBackFromPanel() {
        if (strip?.activePanel == Strip.ActivePanel.CLIPBOARD && clipPanel?.editing == true) {
            // Back leaves the clipboard's edit mode first, as Gboard's header does.
            clipPanel?.setEditing(false)
            syncClipHeader()
            return
        }
        closePanel(animate = true)
        updateAutoShift()
        refreshStrip()
    }

    override fun onMenuButton() {
        // Gboard's ⊞ opens the expanded features menu, also while typing.
        if (strip?.activePanel == Strip.ActivePanel.MENU) onBackFromPanel() else openMenu()
    }

    override fun onTool(tool: ToolbarTool) = runTool(tool)

    override fun onMenuTool(tool: ToolbarTool) = runTool(tool)

    override fun onMacButton() {
        if (strip?.activePanel == Strip.ActivePanel.MAC) onBackFromPanel() else openQuickPanel(QuickPanel.Mode.MAC)
    }

    override fun onToolbarChanged(config: ToolbarConfig) {
        toolbarConfig = config
        toolbarPrefs.toolbar = config
        strip?.tools = config.visibleIn(field)
        // Customised: the "Drag here to replace" tip has done its job.
        if (!toolbarPrefs.toolbarCustomized) toolbarPrefs.toolbarCustomized = true
        if (!toolbarPrefs.menuTipShown) toolbarPrefs.menuTipShown = true
        featuresMenu?.tipEnabled = false
    }

    private fun runTool(tool: ToolbarTool) {
        when (tool) {
            ToolbarTool.ONE_HANDED -> {
                setOneHanded(if (toolbarPrefs.oneHanded == OneHandedSide.OFF) toolbarPrefs.oneHandedLastSide else OneHandedSide.OFF)
                if (strip?.activePanel == Strip.ActivePanel.MENU) onBackFromPanel()
            }
            ToolbarTool.TEXT_EDITING -> openTextEdit()
            ToolbarTool.FLOATING -> setFloating(!floating.enabled)
            ToolbarTool.RESIZE -> openResize()
            ToolbarTool.EMOJI -> openEmoji()
            ToolbarTool.UNDO -> {
                if (strip?.activePanel != Strip.ActivePanel.NONE) onBackFromPanel()
                sendUndo()
            }
            ToolbarTool.LANGUAGES -> openQuickPanel(QuickPanel.Mode.LANGUAGE)
            ToolbarTool.MAC -> openQuickPanel(QuickPanel.Mode.MAC)
            ToolbarTool.CLIPBOARD -> openClipPanel()
            ToolbarTool.SETTINGS -> openApp(settings = true)
            ToolbarTool.THEME -> openThemePage()
        }
    }

    /** Undo through the editor's own history (Ctrl+Z), which EditText and web editors honour. */
    private fun sendUndo() {
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            ic.finishComposingText()
            composing.clear()
        }
        // The editor's own undo changes text and cursor the mirror cannot follow.
        beforeCursor.clear()
        sendKey(ic, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
        lastCommittedWord = null
        correction = null
        refreshStrip()
    }

    /**
     * Sends [code] down and up as a soft-keyboard key. FLAG_KEEP_TOUCH_MODE matters: without it the
     * app's ViewRootImpl treats arrows/Home/End/Ctrl+Z as leaving touch mode, swallows the first
     * press and starts drawing focus highlights (sendDownUpKeyEvents sets the same flags). With
     * [shift], a real left Shift is held around the key so plain EditTexts extend the selection.
     */
    private fun sendKey(ic: InputConnection, code: Int, meta: Int = 0, shift: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (shift) ic.sendKeyEvent(softKeyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, TextEditState.SHIFT_META))
        val m = if (shift) meta or TextEditState.SHIFT_META else meta
        ic.sendKeyEvent(softKeyEvent(now, KeyEvent.ACTION_DOWN, code, m))
        ic.sendKeyEvent(softKeyEvent(now, KeyEvent.ACTION_UP, code, m))
        if (shift) ic.sendKeyEvent(softKeyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, meta))
    }

    private fun softKeyEvent(time: Long, action: Int, code: Int, meta: Int) = KeyEvent(
        time, time, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
        KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
    )

    // One-handed mode -------------------------------------------------------------------------------

    private fun setOneHanded(side: OneHandedSide) {
        val mode = KeyboardMode(floating.enabled, toolbarPrefs.oneHanded).withOneHanded(side)
        toolbarPrefs.oneHanded = side
        toolbarPrefs.oneHandedLastSide = side
        // One-handed docks a floating keyboard; the rebuild picks up the side.
        if (floating.enabled && !mode.floating) {
            setFloating(false)
        } else if (appearanceKey() != appliedAppearanceKey) {
            // On or off: the keyboard is laid out for another width, so it is rebuilt (in one frame).
            if (strip?.activePanel != Strip.ActivePanel.NONE) closePanel(animate = false)
            rebuildInputView()
        } else {
            oneHandedFrame?.side = side
        }
    }

    /** One-handed mode is on (it never combines with the floating keyboard). */
    private fun oneHandedLayout(): Boolean = toolbarPrefs.oneHanded != OneHandedSide.OFF && !floatingPrefs.enabled()

    override fun onOneHandedExpand() = setOneHanded(OneHandedSide.OFF)

    override fun onOneHandedSwitchSide() = setOneHanded(toolbarPrefs.oneHanded.other)

    override fun onOneHandedResize() = openResize()

    // Floating keyboard ------------------------------------------------------------------------------

    private val floatingPrefs by lazy { FloatingPrefs(this) }

    /** The floating keyboard's state for the current orientation, loaded by [onCreateInputView]. */
    private var floating = FloatingState()
    private val floatingInsets = FloatingInsets()
    private val floatingBox = IntArray(4)

    private val floatingCallbacks = object : KeyboardFrame.FloatingListener {
        override fun onFloatingMoved() = saveFloating()

        override fun onFloatingDock() {
            // Gboard docks a card dropped on the bottom edge; floating again starts from the default spot.
            floating.y = FloatingState.UNSET
            setFloating(false)
        }

        /** The card's ⌄ hides the keyboard, as Gboard's does. */
        override fun onFloatingHide() = requestHideSelf(0)
    }

    private fun landscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun systemDark() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun saveFloating() = floatingPrefs.save(floating, landscape())

    /** Turns the floating keyboard on or off (which turns one-handed off), rebuilding the keyboard. */
    private fun setFloating(on: Boolean) {
        val mode = KeyboardMode(floating.enabled, toolbarPrefs.oneHanded).withFloating(on)
        if (mode.oneHanded != toolbarPrefs.oneHanded) toolbarPrefs.oneHanded = mode.oneHanded
        if (mode.floating == floating.enabled) return
        floating.enabled = mode.floating
        saveFloating()
        if (strip?.activePanel != Strip.ActivePanel.NONE) closePanel(animate = false)
        rebuildInputView()
    }

    /** Sizes the IME window for the current mode: the whole screen while floating. */
    private fun applyFloatingWindow() {
        val w = window?.window ?: return
        val height = if (floating.enabled && !isFullscreenMode) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        if (w.attributes.height != height) w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
        applyImeNavButtons()
    }

    /** The IME navigation buttons this service hid itself, to show again when docking ([applyImeNavButtons]). */
    private var hiddenImeNav: View? = null
    private var imeCaptionHidden = false

    /**
     * Floating, Gboard draws no IME back and switcher buttons under the app (they would sit on the app,
     * far from the card). From API 36 the system reports that bar as the IME window's caption bar,
     * which the window's insets controller hides; on every level its button view, when found, is hidden
     * as well. Only what this service hid is shown again.
     */
    @SuppressLint("DiscouragedApi")
    private fun applyImeNavButtons() {
        val w = window?.window ?: return
        val hide = floating.enabled && !isFullscreenMode
        if (Build.VERSION.SDK_INT >= 36) {
            w.insetsController?.let { c ->
                val caption = android.view.WindowInsets.Type.captionBar()
                if (hide) c.hide(caption) else if (imeCaptionHidden) c.show(caption)
                imeCaptionHidden = hide
            }
        }
        // On every API level too, in case the caption bar's hide leaves the buttons drawn (unverified on
        // a device): the framework's button view, where there is one, is hidden directly.
        if (hide) {
            if (hiddenImeNav != null) return
            val id = resources.getIdentifier("input_method_nav_buttons", "id", "android")
            val v = if (id != 0) w.decorView.findViewById<View>(id) else null
            if (v != null && v.visibility == View.VISIBLE) {
                v.visibility = View.GONE
                hiddenImeNav = v
            }
        } else {
            hiddenImeNav?.visibility = View.VISIBLE
            hiddenImeNav = null
        }
    }

    // Features menu, Text editing and Resize ----------------------------------------------------------

    private fun finishComposingForPanel() {
        if (composing.isNotEmpty()) {
            currentInputConnection?.finishComposingText()
            beforeCursor.committed(composing)
            composing.clear()
        }
    }

    /** [reopen]: the same open, rebuilt (resize, theme, configuration); the tip stays as it was. */
    private fun openMenu(animate: Boolean = true, reopen: Boolean = false) {
        val k = keys ?: return
        val m = featuresMenu ?: return
        hideSubPanels()
        finishComposingForPanel()
        val stripH = stripBoxRef?.height?.takeIf { it > 0 } ?: theme.stripHeight.toInt()
        // Like Gboard, the menu takes the bar's row too: its top row is the bar in edit form.
        stripBoxRef?.visibility = View.GONE
        m.fixedHeight = k.height + stripH
        m.config = toolbarConfig
        m.field = field
        m.linkTone = linkTone()
        m.floatingOn = floating.enabled
        // Gboard's "Drag here to replace" tip greets the first open only (drags still show it).
        val shownBefore = toolbarPrefs.menuTipShown
        val tip = FeaturesMenuLayout.tipOnOpen(shownBefore, reopen, menuTipThisOpen)
        m.tipEnabled = tip.enabled
        menuTipThisOpen = tip.enabled
        if (tip.shown != shownBefore) toolbarPrefs.menuTipShown = tip.shown
        m.reset()
        k.visibility = View.INVISIBLE
        showPanelAnimated(m, animate)
        strip?.activePanel = Strip.ActivePanel.MENU
        syncAutofillVisibility()
    }

    private fun openTextEdit(animate: Boolean = true) {
        val k = keys ?: return
        val p = textEditPanel ?: return
        hideSubPanels()
        stripBoxRef?.visibility = View.VISIBLE
        finishComposingForPanel()
        textEditState.reset()
        p.selecting = false
        p.fixedHeight = k.height
        syncTextEdit()
        k.visibility = View.INVISIBLE
        showPanelAnimated(p, animate)
        strip?.activePanel = Strip.ActivePanel.TEXT_EDIT
        refreshStrip()
        syncAutofillVisibility()
    }

    /**
     * Greys out what the field can't do, as Gboard does: an empty field leaves only Paste (the panel
     * watches the clipboard itself), Copy needs a selection. Runs only while the panel is shown; the
     * text-after-cursor read happens only with the cursor at the very start.
     */
    private fun syncTextEdit() {
        val p = textEditPanel ?: return
        val hasSelection = selStart >= 0 && selEnd != selStart
        val hasText = hasSelection || selStart > 0 || selEnd > 0 || run {
            val ic = currentInputConnection ?: return@run false
            (selStart < 0 && !ic.getTextBeforeCursor(1, 0).isNullOrEmpty()) || !ic.getTextAfterCursor(1, 0).isNullOrEmpty()
        }
        textEditState.fieldChanged(hasText)
        p.selecting = textEditState.selecting
        p.setField(hasText, hasSelection)
    }

    override fun onTextEdit(action: TextEditAction) {
        val ic = currentInputConnection ?: return
        clipChip.endDeleteRun()
        finishComposingForPanel()
        // Cursor keys, selections, cut and paste: the mirror does not follow them.
        beforeCursor.clear()
        correction = null
        doubleSpaceUndo = false
        autoSpace = false
        lastCommittedWord = null
        when (val step = textEditState.apply(action, hasSelection = selEnd != selStart, multiLine = multiLine)) {
            is TextEditState.Step.Key -> sendKey(ic, step.keyCode, shift = step.extend)
            is TextEditState.Step.Menu -> ic.performContextMenuAction(
                when (step.action) {
                    TextEditState.MenuAction.SELECT_ALL -> android.R.id.selectAll
                    TextEditState.MenuAction.COPY -> android.R.id.copy
                    TextEditState.MenuAction.PASTE -> android.R.id.paste
                },
            )
            TextEditState.Step.Delete -> if (selEnd != selStart) {
                ic.commitText("", 1)
            } else if (!ic.deleteSurroundingTextInCodePoints(1, 0)) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            TextEditState.Step.None -> Unit
        }
        textEditPanel?.selecting = textEditState.selecting
    }

    /**
     * Gboard's Resize: an overlay over the live bar and keys ([ResizePanel], held by [KeyboardFrame]),
     * whose drags resize the keyboard under it as they go. An open panel closes first; the keys stay
     * shown but take no touches. [animate] is kept for callers: Gboard shows the overlay at once.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun openResize(animate: Boolean = true) {
        val k = keys ?: return
        val p = resizePanel ?: return
        val frame = keyboardFrame ?: return
        if (strip?.activePanel != Strip.ActivePanel.NONE) closePanel(animate = false)
        finishComposingForPanel()
        k.cancelAll()
        p.start(
            ResizeState(
                floating.enabled, toolbarPrefs.scale(floating.enabled), toolbarPrefs.resizeLiftDp, theme.density,
                if (floating.enabled) floating.widthFraction else Float.NaN,
            ),
            frame.width,
        )
        p.visibility = View.VISIBLE
    }

    override fun onResizeChange(scale: Float, liftDp: Float, settled: Boolean) {
        // Live: the theme's metrics change in place and the keyboard lays out again (once per frame,
        // as the overlay throttles its calls); the lift pads the keyboard above its navigation band.
        if (theme.applyResize(scale, liftDp)) {
            keys?.requestLayout()
            keyboardFrame?.requestApplyInsets()
        }
        if (settled) resizePanel?.state?.save(toolbarPrefs)
    }

    override fun resizeRowsPx(): Int = keys?.height ?: 0

    override fun onResizeDone() = endResize()

    /**
     * Leaves Resize keeping its changes (Done, hiding the keyboard). The keyboard was resized live, but
     * views sized once at build time (bar, panels) are rebuilt when the saved size differs from theirs.
     */
    private fun endResize() {
        val p = resizePanel ?: return
        if (p.visibility == View.GONE) return
        p.state?.save(toolbarPrefs)
        if (floating.enabled) saveFloating()
        p.visibility = View.GONE
        if (appearanceKey() != appliedAppearanceKey) rebuildInputView()
    }

    override fun onResizeWidth(fraction: Float, settled: Boolean) {
        val frame = keyboardFrame ?: return
        if (!floating.enabled) return
        floating.resize(fraction, frame.width)
        frame.requestLayout()
        if (settled) saveFloating()
    }

    override fun onResizeFloatingReset() {
        val frame = keyboardFrame ?: return
        if (!floating.enabled) return
        floating.resetPlacement()
        frame.requestLayout()
        saveFloating()
    }

    // Language switcher (long-press space) ----------------------------------------------------------

    /**
     * A row of the "Change keyboard" dialog: one of Frog's languages becomes the primary one, on its
     * layout, through [applyLanguages] (keys, lexicons and the system's subtype follow); another
     * keyboard's row switches to it, on that subtype.
     */
    override fun onChangeKeyboard(target: ChangeKeyboardModel.Target) {
        when (target) {
            is ChangeKeyboardModel.Target.Language -> {
                val layoutChanged = prefs.layoutFor(target.language) != target.layout
                if (layoutChanged) prefs.setLayoutFor(target.language, target.layout)
                val next = ChangeKeyboardModel.languagesAfter(suggestionLanguages, target)
                if (next != null || layoutChanged) applyLanguages(next ?: suggestionLanguages)
            }
            is ChangeKeyboardModel.Target.OtherKeyboard -> switchToOtherKeyboard(target)
        }
    }

    /** Switches to another enabled keyboard on the subtype picked, or to the system's picker if that fails. */
    private fun switchToOtherKeyboard(target: ChangeKeyboardModel.Target.OtherKeyboard) {
        val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        val subtype = target.subtypeId?.let { id ->
            runCatching {
                val imi = imm?.enabledInputMethodList?.firstOrNull { it.id == target.imeId }
                imi?.let { imm.getEnabledInputMethodSubtypeList(it, true).firstOrNull { s -> s.hashCode() == id } }
            }.getOrNull()
        }
        val switched = runCatching {
            if (subtype != null) switchInputMethod(target.imeId, subtype) else switchInputMethod(target.imeId)
        }.isSuccess
        if (!switched) FrogKeyboard.showPicker(this)
    }

    override fun onPopupLanguageSettings() {
        openQuickPanel(QuickPanel.Mode.LANGUAGE)
    }

    // Password-manager chips never cover an open panel; they come back when it closes.
    private fun syncAutofillVisibility() {
        // Nor emoji search: a chip there would fill the host field, not the query.
        val show = autofillCount > 0 && strip?.activePanel == Strip.ActivePanel.NONE && !emojiSearchActive
        // Kept off the strip, the logins stay laid out off the window, so they come back in one frame.
        autofill?.onStrip = show
        strip?.autofillShowing = show
        // The logins come after the chip on offer, which they never take the place of (extras_autofill).
        strip?.let { autofill?.setLeadingChip(StripModeRules.autofillLead(stripChip(), show), it) }
    }

    override fun onClipboardButton() {
        if (strip?.activePanel == Strip.ActivePanel.CLIPBOARD) onBackFromPanel() else openClipPanel()
    }

    override fun onEmojiButton() {
        if (strip?.activePanel == Strip.ActivePanel.EMOJI) onBackFromPanel() else openEmoji()
    }

    override fun onLanguageButton() {
        if (strip?.activePanel == Strip.ActivePanel.LANGUAGE) onBackFromPanel() else openQuickPanel(QuickPanel.Mode.LANGUAGE)
    }

    override fun onAppearanceButton() = openThemePage()

    /** Gboard's palette opens its full-screen Theme page and the keyboard steps aside; so does Frog's. */
    private fun openThemePage() {
        if (strip?.activePanel != Strip.ActivePanel.NONE) closePanel(animate = false)
        openApp(theme = true)
    }

    /** Shows [target] in one frame: Gboard swaps panels without any fade, whatever [animate] asks. */
    @Suppress("UNUSED_PARAMETER")
    private fun showPanelAnimated(target: View, animate: Boolean) {
        target.alpha = 1f
        target.visibility = View.VISIBLE
    }

    private fun openClipPanel(animate: Boolean = true) {
        val k = keys ?: return
        val p = clipPanel ?: return
        hideSubPanels()
        stripBoxRef?.visibility = View.VISIBLE
        if (composing.isNotEmpty()) {
            currentInputConnection?.finishComposingText()
            beforeCursor.committed(composing)
            composing.clear()
        }
        p.fixedHeight = k.height
        strip?.activePanel = Strip.ActivePanel.CLIPBOARD
        refreshClipPanel(resetManage = true)
        k.visibility = View.INVISIBLE
        showPanelAnimated(p, animate)
        refreshStripNow()
        syncAutofillVisibility()
    }

    private fun openQuickPanel(mode: QuickPanel.Mode, animate: Boolean = true) {
        val k = keys ?: return
        val q = quickPanel ?: return
        hideSubPanels()
        stripBoxRef?.visibility = View.VISIBLE
        if (composing.isNotEmpty()) {
            currentInputConnection?.finishComposingText()
            beforeCursor.committed(composing)
            composing.clear()
        }
        q.fixedHeight = k.height
        when (mode) {
            QuickPanel.Mode.LANGUAGE -> q.showLanguage(keyLayout, suggestionLanguages)
            QuickPanel.Mode.MAC -> showMacPage(resetScroll = true)
        }
        k.visibility = View.INVISIBLE
        showPanelAnimated(q, animate)
        strip?.activePanel = when (mode) {
            QuickPanel.Mode.LANGUAGE -> Strip.ActivePanel.LANGUAGE
            QuickPanel.Mode.MAC -> Strip.ActivePanel.MAC
        }
        refreshStrip()
        syncAutofillVisibility()
    }

    /**
     * What the Mac page shows ([MacPageModel]): the link, the header switch, what "Send to Mac" would
     * send now and the clips the Mac sent (the clipboard's list, the Mac's clips only).
     */
    private fun macState(): MacPageModel.Page {
        val link = demoLink ?: status
        val paired = link.paired
        val clips = if (paired) {
            val now = System.currentTimeMillis()
            val mac = MacPageModel.macClips(localClips.history.mergedWith(history, now, clipRetention()))
            MacDemoClip.merged(mac, demoMacClip.takeIf { demoLink != null }, now)
        } else {
            emptyList()
        }
        return MacPageModel.Page(
            paired = paired,
            name = link.macName,
            connected = linkTone() == Strip.Tone.GOOD,
            sendCopies = prefs.sendCopies,
            clip = if (paired) clipPreview() else null,
            macClips = clips,
        )
    }

    /**
     * The Mac page's send tile: the clipboard's text (masked when the app marked it sensitive, unless it
     * is a one-time code, as [offerSystemClip] does), "Image" or "File" for a clip without text, or null
     * when there is nothing to send. Reads the clip's description and first item, never a stream.
     */
    private fun clipPreview(): String? {
        val cm = clipboardManager() ?: return null
        val desc = runCatching { cm.primaryClipDescription }.getOrNull()
        // The clip itself is read only when it changed ([MacPageModel.PreviewCache]).
        return macPreview.get(desc?.timestamp) { desc?.let { readClipPreview(cm, it) } }
    }

    private fun readClipPreview(cm: android.content.ClipboardManager, desc: android.content.ClipDescription): String? {
        val item = runCatching { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0) }.getOrNull() ?: return null
        val text = item.text?.let { it.subSequence(0, minOf(it.length, MacPageModel.PREVIEW_CHARS * 2)) }
            ?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        if (text != null) {
            val sensitive = desc.extras?.getBoolean(ClipSync.EXTRA_IS_SENSITIVE, false) == true && !ClipRules.isOneTimeCode(text)
            return if (sensitive) MacPageModel.MASKED else text.take(MacPageModel.PREVIEW_CHARS)
        }
        return when {
            item.uri == null -> null
            desc.hasMimeType("image/*") -> "Image"
            else -> "File"
        }
    }

    /** The send tile's preview, kept until the clipboard changes. */
    private val macPreview = MacPageModel.PreviewCache()

    /**
     * Any clipboard change (also a clip ClipSync skips: Frog's own Mac clip, a sensitive or unreadable
     * one) refreshes an open Mac page, so its send tile shows, and sends, what is on the clipboard now.
     */
    private val macClipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        if (strip?.activePanel == Strip.ActivePanel.MAC) showMacPage()
    }

    /** The Mac page and its header (title, send-copies switch), from the current link. */
    private fun showMacPage(resetScroll: Boolean = false) {
        val page = macState()
        quickPanel?.showMac(page, resetScroll)
        strip?.macPaired = page.paired
        strip?.macSendCopies = page.sendCopies
        strip?.macTitle = MacPageModel.title(page)
    }

    override fun onSendClipboardToMac() {
        // The whole read runs on IO: a URI clip means a ContentResolver binder call and maybe a
        // stream read (coerceToText). The focused IME may read the clipboard from any thread.
        sendToMac {
            ContentReader.primaryClip(this)?.let { ContentReader.fromSnapshot(this, it) }
        }
    }

    override fun onSendClipToMac(entry: ClipEntry) {
        val text = entry.text ?: return
        sendToMac { OutgoingItem.text(text) }
    }

    /** Reads the item on IO ([read] returns null for an empty clipboard), sends it and says how it went. */
    private fun sendToMac(read: () -> OutgoingItem?) {
        val controller = CompanionApp.controller(this)
        scope.launch {
            val item = runCatching { withContext(Dispatchers.IO) { read() } }
            if (item.isSuccess && item.getOrNull() == null) {
                Toast.makeText(this@FrogKeyboardService, "The clipboard is empty", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val result = item.getOrNull()?.let { runCatching { controller.send(it) }.getOrNull() }
            val message = when (result) {
                SendResult.Sending, SendResult.AlreadyOnMac -> "Sent to your Mac"
                SendResult.Queued -> "Will send when your Mac is back"
                SendResult.WaitingForWifi -> "Will send over Wi-Fi"
                SendResult.TooLarge -> "Too large to send"
                SendResult.NotPaired -> "Pair a Mac in the Frog app first"
                SendResult.Empty, null -> "Nothing to send"
            }
            Toast.makeText(this@FrogKeyboardService, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onToggleSendCopies() {
        prefs.sendCopies = !prefs.sendCopies
        showMacPage()
    }

    override fun onOpenFrog() {
        closePanel(animate = false)
        openApp(settings = false)
    }

    /** The quick panel's layout chips: the primary language's own layout. */
    override fun onPickKeyLayout(layout: KeyLayout) {
        prefs.setLayoutFor(primaryLanguage, layout)
        keyLayout = layout
        syncLexicons()
        updateGlide()
        keys?.apply {
            if (this.layout.name == "letters") {
                this.layout = lettersPage()
            }
        }
        syncSubtypes(makeCurrent = true)
        quickPanel?.showLanguage(keyLayout, suggestionLanguages)
    }

    override fun onToggleSuggestionLanguage(language: SuggestionLanguage) {
        val next = if (language in suggestionLanguages) {
            if (suggestionLanguages.size <= 1) suggestionLanguages else suggestionLanguages - language
        } else {
            suggestionLanguages + language
        }
        suggestionLanguages = next
        prefs.suggestionLanguages = next
        // Turning the primary language off hands over to the next one, with its own layout.
        keyLayout = prefs.layoutFor(primaryLanguage)
        syncLexicons()
        updateGlide()
        keys?.apply {
            // Gboard builds another keyboard view for a new language, and that view draws ?123 at its
            // later size, not the process's first-view one (FirstInputView, C141c).
            setFirstInputView(false)
            locale = primaryLanguage.locale
            spaceLabel = SuggestionLanguage.spaceLabel(suggestionLanguages)
            if (layout.name == "letters") {
                layout = lettersPage()
            }
        }
        syncSubtypes(makeCurrent = true)
        quickPanel?.showLanguage(keyLayout, suggestionLanguages)
        refreshStrip()
    }

    override fun onSwitchSystemKeyboard() {
        changeKeyboard?.dismiss()
        FrogKeyboard.showPicker(this)
    }

    override fun onCloseQuickPanel() = onBackFromPanel()

    override fun onPickClip(entry: ClipEntry) {
        val ic = currentInputConnection ?: return
        clipChip.endDeleteRun()
        when {
            !entry.isImage && entry.text != null -> {
                ic.commitText(entry.text, 1)
                beforeCursor.committed(entry.text)
            }
            entry.isImage && entry.imageUri != null -> {
                beforeCursor.clear()
                val uri = Uri.parse(entry.imageUri)
                val mime = entry.imageMime ?: "image/*"
                val mimes = currentInputEditorInfo?.contentMimeTypes.orEmpty()
                val accepted = mimes.any { ClipDescription.compareMimeTypes(mime, it) }
                if (!accepted || !commitImage(ic, uri, mime, entry.imageName ?: "Image")) {
                    Toast.makeText(this, "This field doesn't take images. It's on your clipboard, paste it from the app's menu.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        lastCommittedWord = null
        // Gboard keeps the clipboard open after a paste, so several clips can go in one after another.
        refreshStrip()
    }

    override fun onTogglePin(entry: ClipEntry) {
        localClips.togglePin(entry)
        refreshClipPanel()
    }

    override fun onDeleteClip(entry: ClipEntry) {
        deleteClip(entry)
        refreshClipPanel()
        refreshStrip()
    }

    private fun deleteClip(entry: ClipEntry) {
        localClips.delete(entry)
        CompanionApp.controller(this).history.remove(entry.id)
        clipChip.onDeleted(entry.text)
    }

    override fun onCloseClipPanel() = onBackFromPanel()

    override fun onClipboardHeader(action: Strip.ClipHeaderAction) {
        val p = clipPanel ?: return
        when (action) {
            Strip.ClipHeaderAction.TOGGLE -> {
                toolbarPrefs.clipboardHistory = !toolbarPrefs.clipboardHistory
                p.setEditing(false)
                refreshClipPanel()
                if (!toolbarPrefs.clipboardHistory) {
                    // History off: the copy on offer goes too, as a new copy would not be offered.
                    clipChip.onHistoryOff()
                    refreshStrip()
                }
            }
            Strip.ClipHeaderAction.EDIT -> {
                p.setEditing(!p.editing)
                syncClipHeader()
            }
            Strip.ClipHeaderAction.PIN -> {
                val chosen = p.selectedEntries().filter { !it.isImage }
                localClips.setPinned(chosen, pinned = !chosen.all { it.pinned })
                p.setEditing(false)
                refreshClipPanel()
            }
            Strip.ClipHeaderAction.DELETE -> {
                p.selectedEntries().forEach(::deleteClip)
                p.setEditing(false)
                refreshClipPanel()
                refreshStrip()
            }
        }
    }

    override fun onEnableClipboard() {
        toolbarPrefs.clipboardHistory = true
        refreshClipPanel()
    }

    override fun onClipSelectionChanged(count: Int) {
        strip?.clipSelectedCount = count
        strip?.clipEditing = clipPanel?.editing == true
    }

    private fun hideSubPanels() {
        // Opening a panel from the strip (menu, clipboard, Mac) ends an emoji search.
        if (emojiSearchActive) exitEmojiSearch(restoreEmojiPanel = false)
        clipPanel?.visibility = View.GONE
        quickPanel?.visibility = View.GONE
        emoji?.visibility = View.GONE
        keyboardFrame?.emojiShadow = false
        featuresMenu?.visibility = View.GONE
        textEditPanel?.visibility = View.GONE
        resizePanel?.visibility = View.GONE
    }

    /** Back to the keys in one frame, as Gboard does ([animate] is kept for callers, no fade runs). */
    @Suppress("UNUSED_PARAMETER")
    private fun closePanel(animate: Boolean = true) {
        hideSubPanels()
        keys?.apply {
            alpha = 1f
            visibility = View.VISIBLE
        }
        strip?.activePanel = Strip.ActivePanel.NONE
        strip?.toolbarForced = false
        if (clipPanel?.editing == true) clipPanel?.setEditing(false)
        strip?.clipEditing = false
        if (!emojiSearchActive) stripBoxRef?.visibility = View.VISIBLE
        syncAutofillVisibility()
    }

    private fun openEmoji(animate: Boolean = true) {
        if (emojiSearchActive) {
            // The emoji key on the search keyboard goes back to the panel, like Gboard; this hides the
            // search bar and shows the strip again before reopening the panel.
            exitEmojiSearch(restoreEmojiPanel = true)
            return
        }
        val k = keys ?: return
        val e = emoji ?: return
        hideSubPanels()
        endGlidedWord()
        if (composing.isNotEmpty()) finishWord(autocorrect = true, separator = "")
        val stripH = stripBoxRef?.height?.takeIf { it > 0 } ?: theme.stripHeight.toInt()
        stripBoxRef?.visibility = View.GONE
        // Like Gboard's, the panel rises above the keyboard (5.5 emoji rows); closing it hides it again.
        val m = theme.metrics
        val base = k.height + stripH
        e.fixedHeight = base + EmojiPanelLayout.extraHeight(
            m.density, m.rowScale, base, m.maxBodyPx / m.maxBodyFraction, m.landscape,
        )
        e.keepRecents = keepsEmojiRecents()
        e.open()
        keyboardFrame?.emojiShadow = true
        k.visibility = View.INVISIBLE
        showPanelAnimated(e, animate)
        strip?.activePanel = Strip.ActivePanel.EMOJI
    }

    override fun onEmoji(emoji: String) {
        val ic = currentInputConnection ?: return
        clipChip.endDeleteRun()
        correction = null
        doubleSpaceUndo = false
        autoSpace = false
        lastCommittedWord = null
        ic.commitText(emoji, 1)
        beforeCursor.committed(emoji)
    }

    override fun onEmojiClose() = onBackFromPanel()

    /**
     * Gboard's emoji search: the header and results card over the keyboard's top edge, the app dimmed
     * above, and under it the strip (completing the query's words) and the letters, without the emoji
     * key and with Enter as the search key.
     */
    override fun onEmojiSearchStart() {
        closePanel(animate = false)
        emojiQuery.clear()
        emojiSearchUsage = prefs.loadEmojiUsage()
        emojiSearchCounts = emojiSearchUsage.countsByBase()
        emojiSearchChoices = prefs.loadEmojiChoices()
        emojiSearchTone = prefs.emojiSkinTone
        // The search field is a plain text field of its own: its strip offers words even where the
        // host field turns suggestions off, so the dictionaries load if that field skipped them.
        if (suggestionsOff) suggestionEngine.prepare(suggestionLanguages.map { it.id }, keyLayout)
        val searchKey = EmojiSearchBar.searchKeyColors(this, theme)
        keys?.apply {
            enterLook = emojiSearch.start(enterLook)
            actionEnter = searchKey
            layout = lettersPage()
            shift = ShiftState.OFF
        }
        symbolReturn.onLeaveSymbols()
        stripBoxRef?.visibility = View.VISIBLE
        emojiSearchBar?.visibility = View.VISIBLE
        syncAutofillVisibility()
        applyEmojiSearchWindow()
        refreshEmojiSearch()
        // The search field has the input now: the host field hides its cursor under the scrim.
        imeConsumesInput.start()
    }

    override fun onPickSearchEmoji(emoji: String) {
        searchRecents.keep = keepsEmojiRecents()
        searchRecents.emoji(emoji)?.let { emojiSearchUsage = it }
        onEmoji(emoji)
    }

    /** Where search picks are recorded, as the panel's are. */
    private val searchRecents by lazy { EmojiRecents(prefs) }

    /** Emoji and emoticon picks leave no Recently used trace in incognito and password fields. */
    private fun keepsEmojiRecents(): Boolean = EmojiUsage.keepsRecents(field == FieldKind.PASSWORD, noLearning)

    override fun onClearEmojiSearch() {
        emojiQuery.clear()
        refreshEmojiSearch()
    }

    override fun onCloseEmojiSearch() = exitEmojiSearch(restoreEmojiPanel = true)

    private fun exitEmojiSearch(restoreEmojiPanel: Boolean) {
        if (!emojiSearchActive && emojiSearchBar?.visibility != View.VISIBLE) return
        val restoreEnter = emojiSearch.end()
        imeConsumesInput.end()
        emojiQuery.clear()
        emojiSearchBar?.visibility = View.GONE
        stripBoxRef?.visibility = View.VISIBLE
        if (restoreEnter != null) {
            keys?.apply {
                // The field's own keys again: its letters (emoji key, globe) or symbol page, and Enter.
                when (layout.name) {
                    "letters" -> layout = lettersPage()
                    "symbols" -> layout = Layouts.symbols(field, showLanguageKey)
                    "more" -> layout = Layouts.moreSymbols(field, showLanguageKey)
                }
                enterLook = restoreEnter
                actionEnter = null
            }
        }
        syncAutofillVisibility()
        applyEmojiSearchWindow()
        if (restoreEmojiPanel) openEmoji(animate = true) else refreshStrip()
    }

    /** The strip while searching: completions of the query's last word, as Gboard's. */
    private fun showEmojiSearchSuggestions() {
        val word = TextRules.wordBefore(emojiQuery)
        val query = if (word.isEmpty()) {
            null
        } else {
            SuggestionEngine.Query(word, TypingContext.NONE, suggestionLanguages.map { it.id }, keyLayout, autoCorrect = false)
        }
        stripQuery = query
        if (query == null) {
            showSlots(TextRules.StripSlots.EMPTY)
            return
        }
        val ready = suggestionEngine.latest(query)
        if (ready != null) showAnswer(ready) else suggestionEngine.request(query) { if (it.query == stripQuery) showAnswer(it) }
    }

    /** A word picked from the strip while searching replaces the query's last word. */
    private fun pickEmojiSearchWord(word: String) {
        var start = emojiQuery.length
        while (start > 0 && TextRules.isWordChar(emojiQuery[start - 1])) start--
        emojiQuery.setLength(start)
        emojiQuery.append(word).append(' ')
        refreshEmojiSearch()
    }

    private fun refreshEmojiSearch() {
        // The strip follows the query too (coalesced to one rebuild per frame).
        refreshStrip()
        val q = emojiQuery.toString()
        val catalog = EmojiData.catalogOrNull()
        val index = EmojiData.searchOrNull(suggestionLanguages)
        if (catalog == null || index == null) {
            emojiSearchBar?.update(q, emptyList())
            EmojiData.prepare(this, suggestionLanguages) { if (emojiSearchActive) refreshEmojiSearch() }
            return
        }
        val matches = if (q.isBlank()) {
            emojiSearchUsage.recent(EMOJI_SEARCH_RESULTS).filter { catalog.cellOf(it) != null }
        } else {
            index.search(q, limit = EMOJI_SEARCH_RESULTS) { emojiSearchCounts[it] ?: 0 }.map { e ->
                val cell = catalog.cellOf(e)
                if (cell == null) e else emojiSearchChoices.displayForm(cell, e, emojiSearchTone)
            }
        }
        emojiSearchBar?.update(q, matches)
    }

    // Glide typing ---------------------------------------------------------------------------------

    /** Glide works on letters in every field but passwords, number pads and phone pads, as on Gboard. */
    private fun glideAllowed(): Boolean =
        prefs.glideTyping && field != FieldKind.PASSWORD && field != FieldKind.NUMBER && field != FieldKind.PHONE

    /** Switches glide on or off for this field and readies the words for the current layout and languages. */
    private fun updateGlide() {
        val k = keys ?: return
        val engine = glideEngine
        k.glide.showTrail = prefs.glideTrail
        if (!glideAllowed() || engine == null) {
            k.glide.enabled = false
            return
        }
        k.glide.enabled = engine.ready
        val letters = keyLayout.row1 + keyLayout.row2 + keyLayout.row3
        val languages = suggestionLanguages.map { it.id }
        // The words come from the dictionaries the suggestion worker loads (glide waits for them; German's for
        // Schweizerdeutsch) and from the words the person typed often enough (in Schweizerdeutsch, once).
        // Prepared already, a field start with the same languages, layout and learned words asks for
        // nothing: the worker is free for the first letter.
        suggestionEngine.glideWords(languages, keyLayout, GLIDE_LEARNED_MIN, unlessUnchanged = engine.ready) { lexicons, learned ->
            val current = glideEngine ?: return@glideWords
            current.prepare(letters, SuggestionLanguage.dictionariesFor(languages), { lexicons[it] }, learned) {
                keys?.glide?.enabled = glideAllowed() && glideEngine?.ready == true
            }
        }
    }

    /** A touch is a glide; it shows at once ([onGlideShown]). */
    override fun onGlideStart() {
        glideLive = emptyList()
        // Gboard's cadence for the live word, but with Schweizerdeutsch among the languages (as before).
        glideLiveGuess.reset(suggestionLanguages, glideHides)
        keys?.glide?.liveCadence = SuggestionLanguage.GSW !in suggestionLanguages
        mainHandler.removeCallbacks(glideLiveDue)
        Choreographer.getInstance().removeFrameCallback(glideLiveDrawn)
        // The strip keeps what it shows until the first live word ([glideOnset]).
        endGlideLoneWord(refresh = false)
        glideEngine?.cancelLive()
        glideOnset.end()
        requestGlideContext()
    }

    /**
     * The glide's trail starts: the strip keeps what it shows (a clip chip, a forced toolbar, the last
     * glide's alternatives) through the frame its ribbon first draws in; its first live word shows in the
     * frame after ([glideOnset], [onGlideTrailFirstFrame]).
     */
    override fun onGlideShown() {
        glideOnsetLog { "shown" }
        glideOnset.shown(SystemClock.uptimeMillis())
    }

    /** Called from the trail's draw (at the show with the trail off): the first live word shows from the next frame. */
    override fun onGlideTrailFirstFrame() {
        glideOnsetLog { "trailFirstFrame" }
        glideOnset.trailFirstFrame()
        // The context's editor read, if the touch-down left one, once this frame is drawn.
        if (glideContextLateSeq == glideContextSeq && glideContextLateSeq != 0) mainHandler.post(glideContextLate)
    }

    override fun onGlideUpdate(stroke: GlideStroke) {
        val engine = glideEngine ?: return
        val locale = primaryLanguage.locale
        engine.decodeLive(stroke, glideContext) { decoded ->
            if (keys?.glide?.isGliding != true) return@decodeLive
            // One centred guess; a rare word half the path happens to fit keeps the last guess instead.
            glideLiveShift = stroke.shift
            val guess = glideLiveGuess.next(decoded, SystemClock.uptimeMillis())
            scheduleGlideLiveDue()
            glideOnsetLog { "decode ${stroke.size} -> $guess" }
            if (guess == null) return@decodeLive
            glideOnset.word(GlideRules.applyShift(guess, stroke.shift, locale))
        }
    }

    /**
     * The first live word is due in the frame being started and the worker's decode of the stroke so far
     * has not come back (its post can sit behind the frame): decodes the newest stroke sent here, as
     * [onGlideUpdate]'s callback would ([GlideEngine.takePendingLive] drops the worker's results for it).
     * Null when every stroke sent has come back already (and gave no word) or there is nothing to decode with.
     */
    private fun glideLiveWordNow(): String? {
        val engine = glideEngine ?: return null
        if (keys?.glide?.isGliding != true) return null
        // Every stroke's decode is back: the word decided last, if its turn on the strip has come in this
        // frame ([GlideLiveGuess.due]; its glideLiveDue message may run only after the frame).
        val stroke = engine.takePendingLive() ?: return glideLiveGuess.due(SystemClock.uptimeMillis()).also {
            scheduleGlideLiveDue()
        }?.let { GlideRules.applyShift(it, glideLiveShift, primaryLanguage.locale) }
        val started = System.nanoTime()
        val decoded = engine.decodeLiveNow(stroke, glideContext) ?: return null
        glideLiveShift = stroke.shift
        val guess = glideLiveGuess.next(decoded, SystemClock.uptimeMillis())
        scheduleGlideLiveDue()
        glideOnsetLog { "decodeNow ${stroke.size} -> $guess in ${(System.nanoTime() - started) / 1000} us" }
        return guess?.let { GlideRules.applyShift(it, stroke.shift, primaryLanguage.locale) }
    }

    /**
     * Debug builds only, and off unless enabled (adb shell setprop log.tag.FrogGlideOnset DEBUG): the
     * onset's events in uptime ms, to tell which case holds the old strip for a second frame.
     */
    private inline fun glideOnsetLog(event: () -> String) {
        if (!xyz.beffa.frog.companion.BuildConfig.DEBUG || !android.util.Log.isLoggable("FrogGlideOnset", android.util.Log.DEBUG)) return
        android.util.Log.d("FrogGlideOnset", "${SystemClock.uptimeMillis()} ${glideOnset.phase} ${event()}")
    }

    /** Asks for [glideLiveDue] when [glideLiveGuess] keeps a word waiting for the strip's clock, else for none. */
    private fun scheduleGlideLiveDue() {
        mainHandler.removeCallbacks(glideLiveDue)
        val at = glideLiveGuess.dueAt
        if (at != GlideLiveGuess.NO_TIME) mainHandler.postAtTime(glideLiveDue, at)
    }

    /**
     * The strip no longer shows a glided word alone ([glideLoneWord]); [refresh] gives it the word's
     * alternatives now. [reason] is for the trace: a key down refreshes; a new glide (gliding by then) and
     * the field closing do not.
     */
    private fun endGlideLoneWord(
        refresh: Boolean = true,
        reason: GlideLoneWord.Reason = when {
            refresh -> GlideLoneWord.Reason.KEY
            keys?.glide?.isGliding == true -> GlideLoneWord.Reason.GLIDE
            else -> GlideLoneWord.Reason.FIELD
        },
    ) {
        if (!glideLoneWord.end(reason)) return
        Choreographer.getInstance().removeFrameCallback(glideLoneFrame)
        if (refresh) refreshStrip()
    }

    /**
     * onUpdateSelection's stamp for [StripTrace.glideSel]: with the trace on, while a glided word is the
     * session's or within [StripTrace.GLIDE_SEL_MS] after a lift; else 0 (not traced).
     */
    private fun glideSelStamp(): Long =
        if (StripTrace.on && (glideSession.word != null || glideLoneWord.msSinceLift(SystemClock.uptimeMillis()) < StripTrace.GLIDE_SEL_MS)) StripTrace.stamp() else 0L

    /**
     * [word] is the live word now ([glideOnset] decides when). The stroke's first makes the glide input:
     * the toolbar and an Undo chip give way to it. [thisFrame]: the strip is rebuilt now, in the frame
     * after the ribbon's first.
     */
    private fun showGlideLive(word: String, thisFrame: Boolean) {
        if (glideLive.singleOrNull() == word) return
        if (glideLive.isEmpty()) glideIsInput()
        glideLive = listOf(word)
        // The live word's turns count from when it reaches the strip ([glideOnset] may have held it).
        glideLiveGuess.reachedStrip(SystemClock.uptimeMillis())
        scheduleGlideLiveDue()
        if (thisFrame) refreshStripNow() else {
            refreshStrip()
            // Posted after the rebuild's frame callback, so it runs in the frame that draws the word.
            Choreographer.getInstance().removeFrameCallback(glideLiveDrawn)
            Choreographer.getInstance().postFrameCallback(glideLiveDrawn)
        }
    }

    /** The frame that draws the live word [showGlideLive] handed to the strip's rebuild: its turns may count from it ([GlideLiveGuess.drawn]). */
    private val glideLiveDrawn = Choreographer.FrameCallback {
        if (keys?.glide?.isGliding != true) return@FrameCallback
        glideLiveGuess.drawn(SystemClock.uptimeMillis())
        scheduleGlideLiveDue()
    }

    /** The glide is input: the toolbar and an Undo chip give way to its words. */
    private fun glideIsInput() {
        strip?.toolbarForced = false
        clipChip.onInput()
    }

    override fun onGlideCancel() {
        glideOnset.end()
        mainHandler.removeCallbacks(glideLiveDue)
        endGlideLoneWord(reason = GlideLoneWord.Reason.CANCEL)
        glideEngine?.cancelLive()
        glideContext = null
        glideContextSeq++
        if (glideLive.isNotEmpty()) {
            glideLive = emptyList()
            refreshStrip()
        }
    }

    override fun onGlideEnd(stroke: GlideStroke): Boolean {
        // The lift is handled now, before the final decode and the commit (GlideRules.LONE_LATE_MS counts from here).
        val handledAt = SystemClock.uptimeMillis()
        val ts = stroke.ts
        val traceAt = StripTrace.glideUp(if (ts == null || ts.isEmpty()) StripTrace.NO_MS else ts[ts.size - 1], handledAt)
        val traceCpu = StripTrace.cpuStamp()
        val typed = typeGlide(stroke, handledAt)
        StripTrace.glideEnd(traceAt, traceCpu)
        return typed
    }

    /** [onGlideEnd]'s work for the lift handled at [handledAt]: true when it typed the glided word. */
    private fun typeGlide(stroke: GlideStroke, handledAt: Long): Boolean {
        glideOnset.end()
        mainHandler.removeCallbacks(glideLiveDue)
        val engine = glideEngine ?: return false
        engine.cancelLive()
        glideLive = emptyList()
        val locale = primaryLanguage.locale
        val decodeAt = StripTrace.stamp()
        val decodeCpu = StripTrace.cpuStamp()
        val candidates = engine.decode(stroke, glideContext)
            .map { GlideRules.applyShift(it.word, stroke.shift, locale) }
            .distinct()
        StripTrace.glideDecode(decodeAt, decodeCpu, candidates.size)
        glideContext = null
        glideContextSeq++
        val word = candidates.firstOrNull()
        if (word == null) {
            // No word: the view types the key under the finger instead (a short slide) or nothing.
            refreshStrip()
            return false
        }
        if (emojiSearchActive) {
            if (emojiQuery.isNotEmpty() && !emojiQuery.endsWith(' ')) emojiQuery.append(' ')
            emojiQuery.append(word.lowercase(locale))
            refreshEmojiSearch()
            return true
        }
        val ic = currentInputConnection ?: return false
        // The glide is input (its first live word did this already, unless none showed before the lift).
        glideIsInput()
        // What precedes the glided word once the word before it is finished (a composing word ends in a
        // letter), and the words before it for the suggestion history: the mirror's while it follows the
        // cursor, so the lift's commit and frames wait for no editor read.
        val readAt = StripTrace.stamp()
        val raw = GlideContextRead.atLift(beforeCursor, ic, composing, CONTEXT_CHARS) ?: ""
        StripTrace.glideRead(GlideContextRead.liftPath.trace, readAt)
        val before: CharSequence = if (composing.isNotEmpty()) composing.toString() else raw
        val space = GlideRules.needsLeadingSpace(before)
        ic.beginBatchEdit()
        if (composing.isNotEmpty()) finishWord(autocorrect = true, separator = "")
        glideSession.clear()
        glideWordContext = TextRules.typingContext(if (space) "$raw " else raw)
        if (space) {
            ic.commitText(" ", 1)
            beforeCursor.committed(" ")
        }
        // Finished text, as Gboard types it (no underline); the session still knows it, so a strip pick
        // swaps it and one backspace takes it. Its alternatives always follow it on the strip, around its
        // emoji, however often the person wrote it there.
        glideSession.commit(glideEditor(ic), word, candidates)
        // Learned now, as a word committed with Space is (taken back if one backspace deletes it, swapped
        // for a strip pick), so the last word glided in a field counts too; in Schweizerdeutsch not when it
        // is glued to the text before it (after "@"), as a typed word.
        glideWordLearned = learning() && CommitRules.learnsCommitted(primaryLanguage, glued = !space && TextRules.inhibitsAutocorrect(before))
        if (glideWordLearned) learn(word, glideWordContext)
        ic.endBatchEdit()
        correction = null
        doubleSpaceUndo = false
        autoSpace = false
        lastCommittedWord = null
        composingContext = glideWordContext
        if (!shiftHeld && keys?.shift == ShiftState.ON) keys?.shift = ShiftState.OFF
        // The typed word alone on the strip in the frame of its first rebuild, its alternatives in the frame
        // after (glideLoneFrame), or at once when that rebuild comes GlideRules.LONE_LATE_MS late.
        glideLoneWord.lifted(word, handledAt)
        refreshStrip()
        // After the strip's frame request: in a frame both run in, the strip's rebuild goes first.
        val choreographer = Choreographer.getInstance()
        choreographer.removeFrameCallback(glideLoneFrame)
        choreographer.postFrameCallback(glideLoneFrame)
        return true
    }

    /**
     * Next-word knowledge for the decoder: the words the suggestion engine predicts after the word
     * before the cursor (the word being typed, when there is one). The strip usually has them already;
     * otherwise they are asked for in the background and used once they come, for this glide only.
     */
    private fun requestGlideContext() {
        val seq = ++glideContextSeq
        glideContext = null
        glideContextLateSeq = 0
        if (suggestionsOff) return
        val context = if (composing.isNotEmpty()) {
            (composingContext ?: TypingContext.NONE).then(composing.toString())
        } else {
            // The mirror's text while it follows the cursor: the touch-down asks the editor nothing. Not
            // known: the editor is read after the ribbon's first frame ([glideContextLate]); the live
            // decode starts without context until then.
            lastCommittedWord ?: TextRules.typingContext(
                GlideContextRead.atStart(beforeCursor) ?: run {
                    glideContextLateSeq = seq
                    return
                },
            )
        }
        askGlideContext(context, seq)
    }

    /** [context]'s predictions as the glide's next-word context, if this glide ([seq]) is still the one asking. */
    private fun askGlideContext(context: TypingContext, seq: Int) {
        if (context.previous == null) return
        val query = SuggestionEngine.Query("", context, suggestionLanguages.map { it.id }, keyLayout, autoCorrect = false)
        val ready = suggestionEngine.latest(query)
        if (ready != null) {
            glideContext = glideContextOf(ready.predictions)
        } else {
            suggestionEngine.request(query) { if (seq == glideContextSeq) glideContext = glideContextOf(it.predictions) }
        }
    }

    private fun glideContextOf(predictions: List<String>): GestureDecoder.Context? = GlideRules.contextOf(predictions)

    /** The glide ([glideContextSeq]) whose context waits for an editor read ([glideContextLate]), 0 for none. */
    private var glideContextLateSeq = 0

    /**
     * After the ribbon's first frame: the editor read [requestGlideContext] left out at the touch-down,
     * handed to the mirror too ([GlideContextRead.late]) so the next glide finds it warm.
     */
    private val glideContextLate = Runnable {
        val seq = glideContextLateSeq
        glideContextLateSeq = 0
        if (seq == 0 || seq != glideContextSeq || keys?.glide?.isGliding != true) return@Runnable
        val read = GlideContextRead.late(beforeCursor, currentInputConnection, CONTEXT_CHARS) ?: return@Runnable
        askGlideContext(TextRules.typingContext(read), seq)
    }

    /** The editor as [GlideSession] sees it. */
    private fun glideEditor(ic: InputConnection): GlideEditor = object : GlideEditor {
        override fun textBeforeCursor(n: Int): CharSequence? = ic.getTextBeforeCursor(n, 0)
        override fun commit(text: String) {
            ic.commitText(text, 1)
            beforeCursor.committed(text)
        }
        override fun deleteBeforeCursor(n: Int) {
            ic.deleteSurroundingText(n, 0)
            // The session checked these n chars are the glided word right before the cursor.
            beforeCursor.committed("", deletedBefore = n)
        }
    }

    /**
     * Ends the glided word before [next] is typed (null: Space, Enter, or anything else that just
     * finishes it), putting the pending space in first when [next] is a letter or an opening bracket;
     * punctuation such as "," keeps the space pending for the word after it. The glided word itself is
     * kept as glided. Returns true when it opened a batch edit, which the caller closes after its own
     * edits so the editor reports one selection change for all of them.
     */
    private fun settleGlide(next: String?, emoji: Boolean = false, endsOffer: Boolean = true): Boolean {
        if (!glideSession.active) return false
        val word = glideSession.word
        val tail = glideSession.tail
        val space = if (emoji) glideSession.beforeEmoji() else glideSession.beforeTyping(next.orEmpty())
        val ic = currentInputConnection
        // The text may have changed under us (a cursor move, the app editing it): then nothing is owed.
        if (ic == null || ic.getTextBeforeCursor(tail.length, 0)?.toString() != tail) {
            glideSession.clear()
            return false
        }
        ic.beginBatchEdit()
        if (word != null && endsOffer) clipChip.onWordCommitted()
        if (space) {
            ic.commitText(" ", 1)
            beforeCursor.committed(" ")
        }
        // The next word follows the glided one (punctuation in between leaves no word context).
        lastCommittedWord = if (word != null && space) glideWordContext.then(word) else null
        return true
    }

    /**
     * Finishes a glided word exactly as glided before something other than typing (emoji panel, a pasted
     * chip). No separator follows it, so the clip on offer stays (and a chip paste keeps its Undo).
     */
    private fun endGlidedWord() {
        if (settleGlide(null, endsOffer = false)) currentInputConnection?.endBatchEdit()
    }

    /**
     * Space, punctuation or Enter right after a word in a field that does not compose words (a password
     * field, a field without suggestions) commits that word, as [finishWord] does a composed one: the clip
     * on offer ends. One character is read only while a clip is on offer in this field and the mirror
     * does not know it; [before] is the text before the cursor when the caller already has it. Called
     * before the separator goes in; with [readAfter] a key that must not wait has it read after its
     * commit instead ([CommitFirst.unread]).
     */
    private fun separatorAfterUncomposedWord(ic: InputConnection, before: CharSequence? = null, readAfter: Boolean = false) {
        // Only a clip still offered in this field can end: once a word hid it, nothing is read.
        if (composing.isNotEmpty() || !separatorEndsOffer()) return
        val last = before ?: beforeCursor.known()
        if (last == null && readAfter && commitFirst.unread()) {
            postReadAfterCommit()
            return
        }
        if (ClipChipState.separatorCommitsWord(last ?: ic.getTextBeforeCursor(1, 0))) clipChip.onWordCommitted()
    }

    /** A separator after a word ends the clip on offer here: one is offered in this field, which composes no words. */
    private fun separatorEndsOffer(): Boolean {
        if (clipChip.recent == null || clipChip.endedInField) return false
        val uncomposed = suggestionsOff || field == FieldKind.PASSWORD
        return uncomposed && field != FieldKind.NUMBER && field != FieldKind.PHONE
    }

    /** Space and marks commit first ([CommitFirst]); what they followed is read here, after the commit. */
    private val commitFirst = CommitFirst(beforeCursor, CONTEXT_CHARS)

    /** Space's latency mark, right after its commit ([CommitFirst.spaceKey]). */
    private val spaceCommitted: () -> Unit = KeyLatencyTrace::committed

    /** [CommitFirst]'s editor calls, on the current field's InputConnection; no allocation per key. */
    private val commitFirstEditor = object : CommitFirst.Editor {
        override fun beginBatchEdit() {
            currentInputConnection?.beginBatchEdit()
        }

        override fun endBatchEdit() {
            currentInputConnection?.endBatchEdit()
        }

        override fun commitText(text: CharSequence) {
            currentInputConnection?.commitText(text, 1)
        }

        override fun deleteSurroundingText(beforeLength: Int) {
            currentInputConnection?.deleteSurroundingText(beforeLength, 0)
        }

        override fun textBeforeCursor(length: Int): CharSequence? = currentInputConnection?.getTextBeforeCursor(length, 0)
    }

    private var readAfterCommitPosted = false

    /** The read after an unread separator's commit, posted so it runs once the key's handling is done. */
    private val readAfterCommit = Runnable {
        readAfterCommitPosted = false
        if (readAfterCommitNow()) refreshStrip()
    }

    private fun postReadAfterCommit() {
        if (!readAfterCommitPosted) readAfterCommitPosted = mainHandler.post(readAfterCommit)
    }

    /**
     * Reads what unread separators followed ([CommitFirst.read]): a word before one ends the clip on offer
     * in a field that composes no words, and the context after an unread Space is where the next word is
     * predicted. True when the strip changes.
     */
    private fun readAfterCommitNow(): Boolean {
        if (!commitFirst.pending) return false
        val found = commitFirst.read(commitFirstEditor, composing.isNotEmpty()) ?: return false
        var changed = false
        if (found.wordEnded && separatorEndsOffer()) {
            clipChip.onWordCommitted()
            changed = true
        }
        val next = found.nextWord
        if (next != null && lastCommittedWord == null) {
            lastCommittedWord = next
            changed = true
        }
        return changed
    }

    /**
     * A new field: its text before the cursor is read once, posted after the field opens, so the first
     * Space, Delete or word finds the mirror warm without a read on its key. Separators of the last field
     * no longer wait for a read. Password fields are not read ahead.
     */
    private fun warmBeforeCursor() {
        commitFirst.clear()
        mainHandler.removeCallbacks(mirrorWarmUp)
        if (field != FieldKind.PASSWORD) mainHandler.post(mirrorWarmUp)
    }

    private val mirrorWarmUp = Runnable {
        if (composing.isNotEmpty() || !beforeCursor.tracking || beforeCursor.known() != null) return@Runnable
        val cursor = beforeCursor.expectedStart
        if (cursor != beforeCursor.expectedEnd) return@Runnable
        val read = currentInputConnection?.getTextBeforeCursor(CONTEXT_CHARS, 0) ?: return@Runnable
        beforeCursor.remember(read, CONTEXT_CHARS, cursor)
    }

    /** The first backspace right after a glide removes the whole glided word (its leading space stays). */
    private fun deleteGlidedWord(repeat: Int): Boolean {
        if (!glideSession.active) return false
        val ic = currentInputConnection
        if (ic == null || composing.isNotEmpty()) {
            glideSession.clear()
            return false
        }
        val word = glideSession.word
        if (!glideSession.deleteWord(glideEditor(ic), repeat)) return false
        // It was learned as it was typed: deleted at once, it was a wrong guess.
        if (word != null && glideWordLearned && learning()) suggestionEngine.unlearn(word, glideWordContext)
        correction = null
        autoSpace = false
        lastCommittedWord = null
        updateAutoShift()
        refreshStrip()
        return true
    }

    /**
     * A strip pick right after a glide swaps the glided word in place and keeps the pending space. When
     * the word is no longer right before the cursor the pick does nothing but put the strip right.
     */
    private fun pickGlideAlternative(word: String): Boolean {
        // The strip shows the live guess during a glide; a tap on it with another finger means nothing yet.
        if (glideLive.isNotEmpty() || keys?.glide?.isGliding == true) return true
        if (glideSession.word == null || composing.isNotEmpty()) return false
        val ic = currentInputConnection ?: return false
        val glided = glideSession.word
        ic.beginBatchEdit()
        val swapped = glideSession.pick(glideEditor(ic), word)
        ic.endBatchEdit()
        // The glided word was learned as it was typed: the pick is what the person meant.
        if (swapped && glided != null && glided != word && glideWordLearned && learning()) {
            suggestionEngine.unlearn(glided, glideWordContext)
            learn(word, glideWordContext)
        }
        refreshStrip()
        return true
    }

    /**
     * Strip slots while gliding (the live guess) or right after (the alternatives either side of the
     * word's emoji, or of the word itself); null otherwise.
     */
    private fun glideStripSlots(): TextRules.StripSlots? {
        glideLive.firstOrNull()?.let { return GlideRules.liveSlots(it).also { slots -> StripTrace.slots(StripTrace.SLOTS_LIVE, slots) } }
        val word = glideSession.word ?: return null
        if (suggestionsOff || composing.isNotEmpty()) return null
        // Right after the lift the word alone, through the frame that draws it (glideLoneFrame ends it in the
        // next); not once the session's word is another. Its emoji and alternatives are looked up only for
        // the strip that shows them.
        if (glideLoneWord.showsAlone(word, SystemClock.uptimeMillis())) {
            return GlideRules.afterLiftSlots(word, emptyList(), null, alone = true).also { slots -> StripTrace.slots(StripTrace.SLOTS_ALONE, slots) }
        }
        val emoji = glideEngine?.let { stripEmojiFor(word, it.emojiFor(word)) }
        // The word's key spelling first ("helo" after "hello"), never with Schweizerdeutsch among the languages,
        // nor when the blocklist flags it or the person removed it from the strip.
        val alternatives = GlideRules.withKeySpelling(word, glideSession.alternatives, suggestionLanguages, glideHides)
        return GlideRules.afterLiftSlots(word, alternatives, emoji, alone = false).also { slots -> StripTrace.slots(StripTrace.SLOTS_ALTS, slots) }
    }

    // Password managers ----------------------------------------------------------------------------

    /** Moves a field's logins to a rebuilt input view's row (R24-06). */
    private val autofillCarry = AutofillCarry()

    /** The chip look the last login request asked for (its chips are drawn in it); null when it failed. */
    private var autofillRequestLook: AutofillLayout.ChipStyle? = null

    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest? {
        if (Build.VERSION.SDK_INT < 30) return null
        // The request is made as a field starts: the trace follows the tag from here.
        AutofillTrace.startField()
        var type = 0
        var known = false
        var width = 0
        var lead = 0
        val request = runCatching {
            // Sized for the field input is starting in (or has just started in), which the strip may
            // not be set up for yet; a request that cannot tell its field (one run under a field that
            // only shares its view id, a late or second one) is sized for a password field.
            val info = currentInputEditorInfo
            type = info?.inputType ?: 0
            val timing = autofillRequestField.onRequest(info, info?.inputType, SystemClock.uptimeMillis())
            known = timing.known
            val sizing = AutofillLayout.requestSizing(timing.known, info?.inputType, stripField, field == FieldKind.PASSWORD)
            // Styled for the look the field will show: a dark-mode or theme change not yet applied (the
            // input view is rebuilt for it as the field starts, after this request) is applied to the
            // chips already, so they are not drawn in the old theme's colours.
            val look = if (appearanceKey() != appliedAppearanceKey) buildTheme() else theme
            // The logins follow the chip on offer ([AutofillRow.setLeadingChip]): sized to fit beside it.
            lead = strip?.let { s -> stripChip(password = sizing.masked)?.let { s.chipFaceWidth(it).toInt() } } ?: 0
            width = AutofillLayout.requestWidth(strip?.width ?: 0, resources.displayMetrics.widthPixels, look.floating)
            AutofillRow.request(this, look, width, sizing.passwordField, lead).also {
                autofillRequestLook = AutofillRow.chipLook(look)
            }
        }
        if (request.isFailure) autofillRequestLook = null
        // A request that cannot be built never takes the keyboard down: the field gets no logins, and
        // the trace says why.
        AutofillTrace.request(type, known, width, lead, request.exceptionOrNull())
        return request.getOrNull()
    }

    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val generation = ++autofillGeneration
        val suggestions = response.inlineSuggestions
        AutofillTrace.response(suggestions.size, generation)
        autofillCarry.onResponse(autofillField(), autofillRequestLook)
        AutofillRow.inflate(this, suggestions) { views ->
            AutofillTrace.inflated(views.size, generation, autofillGeneration)
            if (generation == autofillGeneration) showAutofill(views, generation)
        }
        return true
    }

    /** The field input is in, as [AutofillCarry] tells fields apart; null with none. */
    private fun autofillField(): AutofillCarry.Field? =
        currentInputEditorInfo?.let { AutofillCarry.Field(it.packageName, it.fieldId, it.inputType) }

    /**
     * The input view is rebuilt ([onCreateInputView]) while [autofill] is the old one's row: the logins it
     * holds (still being revealed, else shown) are taken off it for the new row ([restageAutofill]) while
     * nothing came since their response, in their field, and the new view ([theme], already rebuilt)
     * would ask for the look they were drawn in ([AutofillCarry]); null when none move. The old row's
     * reveal ends either way: its late surface and frame events change nothing.
     */
    private fun takeAutofillForRebuild(): List<View>? {
        val old = autofill ?: return null
        AutofillTrace.rebuild(old.stagedLogins, old.shownLogins, autofillGeneration)
        val carry = autofillCarry.rebuild(
            autofillReveal, autofillGeneration, old.stagedLogins, old.shownLogins,
            fieldUnchanged = autofillCarry.fieldUnchanged(autofillField()),
            lookUnchanged = autofillCarry.lookUnchanged(AutofillRow.chipLook(theme)),
        )
        AutofillTrace.carry(carry)
        if (!carry.carries) return null
        return old.takeLogins(staged = carry.takesStaged).takeIf { it.isNotEmpty() }
    }

    /**
     * Shows logins moved from a rebuilt input view's row ([takeAutofillForRebuild]) on the new one, as a
     * new response's: a generation of their own (a late inflate of an older one is dropped) and the same
     * reveal, once the new view is in the window and the field set up for it. A newer response or the
     * field's end before then drops them.
     */
    private fun restageAutofill(views: List<View>) {
        val generation = ++autofillGeneration
        mainHandler.post { if (generation == autofillGeneration) showAutofill(views, generation) }
    }

    /**
     * A response's logins ([views]; none take the row away at once). They are laid out off the strip
     * until their surfaces exist, then come on with the lead chip and the strip's AUTOFILL mode in one
     * frame ([AutofillReveal]); until then the strip keeps what it shows and [autofillCount] its count.
     */
    private fun showAutofill(views: List<View>, generation: Int = autofillGeneration) {
        val row = autofill
        // A password field has no side buttons: the row reaches closer to the edges ([AutofillLayout.side]).
        row?.passwordField = AutofillLayout.requestField(currentInputEditorInfo?.inputType, stripField).password
        val step = autofillReveal.onLogins(generation, views.size, SystemClock.uptimeMillis())
        AutofillTrace.logins(step, generation)
        if (row == null || step != AutofillReveal.Step.HOLD) {
            autofillReveal.cancel()
            autofillCarry.onCleared()
            row?.clear()
            autofillCount = 0
            syncAutofillVisibility()
            updatePadStrip()
            return
        }
        // Laid out behind the chip they will show with (StripModeRules.autofillLead once they show).
        val s = strip
        AutofillTrace.stage(views.size)
        row.stage(views, s?.let { StripModeRules.autofillLead(stripChip(), autofillShowing = true) }, s) { i ->
            AutofillTrace.surface(i)
            stepAutofill(autofillReveal.onSurfaceCreated(generation, i), generation)
        }
        mainHandler.postDelayed({ autofillTimeout(generation) }, AutofillReveal.TIMEOUT_MS)
    }

    private fun autofillTimeout(generation: Int) {
        val shown = autofill?.isShown == true
        stepAutofill(autofillReveal.onTimeout(generation, SystemClock.uptimeMillis(), shown), generation)
    }

    /** Does what [AutofillReveal] answered for the logins of [generation]. */
    private fun stepAutofill(step: AutofillReveal.Step, generation: Int) {
        if (step != AutofillReveal.Step.NONE) AutofillTrace.logins(step, generation)
        when (step) {
            AutofillReveal.Step.HOLD -> mainHandler.postDelayed({ autofillTimeout(generation) }, AutofillReveal.TIMEOUT_MS)
            AutofillReveal.Step.AWAIT_FRAME -> Choreographer.getInstance().postFrameCallback {
                stepAutofill(autofillReveal.onFrame(generation), generation)
            }
            AutofillReveal.Step.SYNC -> awaitAutofillFrames(generation)
            AutofillReveal.Step.REVEAL -> {
                // One frame: the logins in place (already drawn off the window, where that can be told),
                // the lead chip, and the strip's AUTOFILL mode.
                autofillCount = autofill?.reveal() ?: 0
                autofillCarry.onRevealed(generation, autofillCount)
                AutofillTrace.reveal(autofillCount)
                syncAutofillVisibility()
                updatePadStrip()
            }
            AutofillReveal.Step.NONE, AutofillReveal.Step.HIDE -> Unit
        }
    }

    /** Waits for the staged logins' next frames to be drawn, off the window ([AutofillRow.awaitFrames]). */
    private fun awaitAutofillFrames(generation: Int) {
        val contents = autofill?.stagedContents()
        if (Build.VERSION.SDK_INT < 36 || contents == null) {
            // Nothing to wait for (or no way to tell): the surfaces being made decides.
            stepAutofill(autofillReveal.onSynced(generation), generation)
            return
        }
        if (contents.isEmpty()) {
            // A login's content is still on its way to it: look again next frame (the timeout still holds).
            Choreographer.getInstance().postFrameCallback { if (autofillReveal.holds(generation)) awaitAutofillFrames(generation) }
            return
        }
        AutofillRow.awaitFrames(contents, mainHandler) { stepAutofill(autofillReveal.onSynced(generation), generation) }
    }

    private fun commitImage(ic: InputConnection, uri: Uri, mime: String, label: String): Boolean {
        val info = InputContentInfo(uri, ClipDescription(label, arrayOf(mime)), null)
        return runCatching { ic.commitContent(info, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null) }.getOrDefault(false)
    }

    /** Opens the app: its Settings, the keyboard's Theme page alone (no animation, like Gboard's), or Home. */
    private fun openApp(settings: Boolean = false, theme: Boolean = false) {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(MainRoute.launchFlags(theme))
            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, settings)
            .putExtra(MainActivity.EXTRA_OPEN_THEME, theme)
        startActivity(intent)
    }

    // endregion

    // region shortcuts

    /** A choice from the comma key's long-press panel: the same actions as the emoji key and the toolbar. */
    override fun onShortcut(kind: ShortcutKind) =
        Choice.dispatch(kind, emoji = { onEmojiButton() }, tool = { onTool(it) }, settings = { onSettings() })

    // endregion

    // region long-press panel close

    /**
     * Holds the strip while a typed long-press choice's panel lingers, so the strip shows the typed
     * text's words from the panel's last frame on, never in the lift's own, as Gboard's does
     * ([ChoiceCloseGate], [rebuildStrip]).
     */
    private val choiceClose = ChoiceCloseGate()

    /**
     * Opens [choiceClose] should the panel's own close never come ([ChoiceCloseGate.CAP_MS]); a strip no
     * longer on screen (the service going away) is not rebuilt.
     */
    private val choiceCloseCap = Runnable { if (choiceClose.release() && strip?.isAttachedToWindow == true) refreshStripNow() }

    override fun onChoicesClosing() {
        choiceClose.closing(SystemClock.uptimeMillis())
        mainHandler.removeCallbacks(choiceCloseCap)
        mainHandler.postDelayed(choiceCloseCap, ChoiceCloseGate.CAP_MS)
    }

    /**
     * The lingering panel's last frame is about to be drawn (its frame callback): the gate opens and the
     * strip is rebuilt now, so the typed text's words show under the panel for that one frame and the
     * panel goes over them in the next, as Gboard's does (15 of 20 runs r07c-r15c). Words not yet in:
     * the strip's own hold keeps what it shows until they come. [onChoicesClosed] then finds the gate open
     * and rebuilds nothing more.
     */
    override fun onChoicesLastFrame() = onChoicesClosed()

    /**
     * The panel is gone (in the frame callback that removed it) or was dropped (hidden, replaced, the
     * keyboard reset for a new or finished field): the strip is rebuilt now, so it changes in this frame,
     * unless [onChoicesLastFrame] already did. The typed text's words are normally in hand (asked for at
     * the commit); if not, the strip's own hold for words keeps what it shows until they come.
     */
    override fun onChoicesClosed() {
        mainHandler.removeCallbacks(choiceCloseCap)
        if (choiceClose.release() && strip?.isAttachedToWindow == true) refreshStripNow()
    }

    /**
     * Opens [choiceClose] without a rebuild: the field is going or a new one starts (which rebuilds the
     * strip itself), or the service is going away; a panel dropped after this changes nothing.
     */
    private fun endChoiceClose() {
        mainHandler.removeCallbacks(choiceCloseCap)
        choiceClose.release()
    }

    /**
     * A rebuild held by [choiceClose]: the typed text's words are asked for now, also where [prefetchWord]
     * asks for none (no autocorrection), so they are usually in hand by the panel's last frame and the
     * strip changes in that frame ([onChoicesLastFrame]). Nothing is shown. Not before the word's
     * context is read: that question would be replaced by the one asked with it.
     */
    private fun prefetchHeldWords() {
        if (composing.isEmpty() || emojiSearchActive || composingContext == null) return
        suggestionQuery(composing.toString())?.let(suggestionEngine::prefetch)
    }

    // endregion

    private companion object {
        /** Typed this often before a word the dictionary lacks glides too. */
        const val GLIDE_LEARNED_MIN = 3
        const val EMOJI_SEARCH_RESULTS = 60
        /** Enough text before the cursor to hold the longest emoji sequence (a 16-unit tag flag). */
        const val GRAPHEME_LOOKBACK = 64
        /** Text read once when a swipe-delete starts; enough for every word a swipe across the keyboard can reach. */
        const val SWIPE_DELETE_LOOKBEHIND = 1_000
        const val CURSOR_LOOKAHEAD = 2_000
        /** Text read before a new word for its context; enough for two words. */
        const val CONTEXT_CHARS = 64

        /**
         * Longest Enter waits for a correction not in hand (one frame at 60 Hz): what it sends or breaks the
         * line after cannot be corrected later, as Space's word can ([SpaceCorrector]). Rarely reached: the
         * word was asked for at its last key.
         */
        const val ENTER_WAIT_MS = 16L
    }
}
