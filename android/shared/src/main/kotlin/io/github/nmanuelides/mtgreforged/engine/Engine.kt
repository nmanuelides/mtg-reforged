package io.github.nmanuelides.mtgreforged.engine

import forge.deck.Deck
import forge.deck.DeckSection
import forge.deck.io.DeckSerializer
import forge.game.GameRules
import forge.game.GameState
import forge.game.GameType
import forge.game.player.RegisteredPlayer
import forge.gui.GuiBase
import forge.gui.interfaces.IProgressBar
import forge.localinstance.properties.ForgeConstants
import forge.localinstance.properties.ForgePreferences.FPref
import forge.model.FModel
import forge.player.GamePlayerUtil
import forge.sound.SoundEffectType
import forge.sound.SoundSystem
import forge.util.ThreadUtil
import io.github.nmanuelides.mtgreforged.match.ComposeGuiGame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import io.github.nmanuelides.mtgreforged.platform.prefs
import io.github.nmanuelides.mtgreforged.platform.AppContext
import io.github.nmanuelides.mtgreforged.platform.Log
import io.github.nmanuelides.mtgreforged.platform.uptimeMillis
import io.github.nmanuelides.mtgreforged.platform.publicDir

/** Boots the Forge engine once per process and starts matches. */
object Engine {

    sealed interface Status {
        data object NotStarted : Status
        data class InstallingData(val progress: Float) : Status
        data class Loading(val step: String, val progress: Float) : Status
        data object Ready : Status
        data class Failed(val message: String) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.NotStarted)
    val status: StateFlow<Status> = _status.asStateFlow()

    /**
     * Progress updates arrive from several threads (and Forge queues some onto the UI
     * thread), so a late one could land after Ready and leave the boot screen up forever
     * on slower devices. Once Ready, progress updates are ignored.
     */
    private fun reportProgress(status: Status) {
        // Once ready or failed, late progress ticks must not cover that up.
        _status.update { current -> if (current == Status.Ready || current is Status.Failed) current else status }
    }

    private lateinit var gui: ReforgedGui

    private val _match = MutableStateFlow<ComposeGuiGame?>(null)
    val match: StateFlow<ComposeGuiGame?> = _match.asStateFlow()

    @Synchronized
    fun start(context: AppContext) {
        if (_status.value != Status.NotStarted && _status.value !is Status.Failed) return
        _status.value = Status.Loading("Preparing…", 0f)
        val app = context.applicationContext
        Thread({
            runCatching { boot(app) }.onFailure {
                Log.e("Engine", "Boot failed", it)
                // Damaged card data (a crash or power cut while it was written) fails start-up the
                // same way every time: have the next start extract it again.
                runCatching { EngineDataInstaller(app, File(app.filesDir, "forge")).invalidate() }
                _status.value = Status.Failed(
                    "MTG Reforged couldn't start (${it.message ?: it.javaClass.simpleName}). Close it and open it again: " +
                        "the card data will be reinstalled.",
                )
            }
        }, "Game Boot").start()
    }

    /**
     * Boot progress, always moving forward. Installing the card data has real byte counts;
     * Forge's own start-up only reports detail for part of its work, so in between the bar
     * follows how long the previous boot took (capped below 100% until it really is ready).
     */
    private object BootProgress {
        private const val PREFS = "boot"
        private const val KEY_ENGINE_MS = "engineMs"
        @Volatile var overall = 0f
            private set
        @Volatile var engineStart = 0f
        @Volatile var forgeFraction = 0f
        @Volatile var step = "Preparing…"

        fun advance(value: Float) {
            overall = maxOf(overall, value.coerceIn(0f, 1f))
        }

        fun expectedEngineMs(context: AppContext) =
            context.prefs(PREFS).getLong(KEY_ENGINE_MS, 15_000L).coerceAtLeast(3_000L)

        fun remember(context: AppContext, engineMs: Long) {
            context.prefs(PREFS).edit().putLong(KEY_ENGINE_MS, engineMs).apply()
        }
    }

    private val _allCardsLoaded = MutableStateFlow(false)
    /** False while the rest of the card database is still loading in the background after start-up. */
    val allCardsLoaded: StateFlow<Boolean> = _allCardsLoaded.asStateFlow()

    private fun loadRestOfCards() {
        Thread({
            awaitAllCards()
            bootMark("all cards loaded")
        }, "All cards").apply { start() }
    }

    /**
     * Blocks until every card is in the database (at once if it already is). Call it off the main
     * thread before going through all cards: the card search, card name lists, downloads of every image.
     */
    fun awaitAllCards() {
        if (_allCardsLoaded.value) return
        runCatching { FModel.getMagicDb().ensureAllCardsLoaded() }.onFailure { Log.w("Boot", "loading all cards failed", it) }
        _allCardsLoaded.value = true
    }

    /** Boot timeline in the log ("Boot" tag): where start-up time goes. */
    private var bootStartedAt = 0L
    private fun bootMark(step: String) = Log.i("Boot", "${uptimeMillis() - bootStartedAt} ms  $step")

    private fun boot(context: AppContext) {
        bootStartedAt = uptimeMillis()
        bootMark("start")
        SavedGames.debugDir = context.publicDir()
        val forgeDir = File(context.filesDir, "forge").apply { mkdirs() }
        val installer = EngineDataInstaller(context, forgeDir)
        if (!installer.isUpToDate()) {
            // Unpacking the data is the first ~40% of a fresh boot.
            installer.install {
                BootProgress.advance(it * 0.4f)
                reportProgress(Status.InstallingData(BootProgress.overall))
            }
            BootProgress.engineStart = 0.4f
        }

        bootMark("engine data checked")
        GuiBase.setIsAndroid(true)
        GuiBase.setUsingAppDirectory(true)
        gui = ReforgedGui(context, forgeDir.path + File.separator)
        GuiBase.setInterface(gui)

        BootProgress.step = "Loading cards…"
        // Cards load lazily: only the ones something asks for get parsed at start (Forge keeps a
        // saved name index, see CardStorageReader), the rest follow in the background (loadRestOfCards).
        // Forge only allows lazy loading off mobile; that's the one place it checks, so say so meanwhile.
        GuiBase.setIsAndroid(false)
        val engineStartedAt = uptimeMillis()
        val expected = BootProgress.expectedEngineMs(context)
        val ticker = Thread({
            while (!Thread.currentThread().isInterrupted) {
                val byTime = (uptimeMillis() - engineStartedAt).toFloat() / expected
                val engine = minOf(0.95f, maxOf(byTime, BootProgress.forgeFraction * 0.6f))
                BootProgress.advance(BootProgress.engineStart + (1f - BootProgress.engineStart) * engine)
                reportProgress(Status.Loading(BootProgress.step, BootProgress.overall))
                try { Thread.sleep(100) } catch (e: InterruptedException) { break }
            }
        }, "Boot progress").apply { isDaemon = true; start() }

        FModel.initialize(ProgressBridge) { prefs ->
            // The whole app is in English, Forge's own texts (prompts, card names) too.
            prefs.setPref(FPref.UI_LANGUAGE, "en-US")
            prefs.setPref(FPref.UI_ENABLE_ONLINE_IMAGE_FETCHER, true)
            // Forge otherwise interrupts the first match to ask for a name.
            val name = prefs.getPref(FPref.PLAYER_NAME)
            if (name.isNullOrBlank() || name == "Jugador") prefs.setPref(FPref.PLAYER_NAME, "Player")
            // We draw our own UI; Forge's own deck-generation matrix only slows boot down.
            prefs.setPref(FPref.DECKGEN_CARDBASED, false)
            // Sound effects play through the platform's audio clips; there is no music player (yet).
            prefs.setPref(FPref.UI_ENABLE_SOUNDS, true)
            prefs.setPref(FPref.UI_ENABLE_MUSIC, false)
            // Seconds the AI may spend choosing one play before it settles for what it has
            // (Forge's default 5 piles up into minutes on big multiplayer boards).
            prefs.setPref(FPref.MATCH_AI_TIMEOUT, "3")
            prefs.setPref(FPref.LOAD_CARD_SCRIPTS_LAZILY, true)
            null
        }
        GuiBase.setIsAndroid(true)
        bootMark("FModel.initialize done")
        // The player's own decks and collection first, so the home screen and deck sheets have
        // their cards before the background load takes Forge's card lock for a few seconds.
        BootProgress.step = "Loading your decks…"
        runCatching { Format.entries.forEach { f -> UserDecks.list(f).forEach { runCatching { loadDeck(it) } } } }
        runCatching { CardCollection.cards() }
        bootMark("decks and collection loaded")
        ticker.interrupt()
        ticker.join(1_000)
        BootProgress.remember(context, uptimeMillis() - engineStartedAt)
        BootProgress.advance(1f)
        // Warm up every sound effect so the first play of each isn't lost to async loading.
        Thread({ SoundEffectType.entries.forEach { runCatching { SoundSystem.instance.hasResource(it) } } }, "Sounds").start()
        SavedGames.importPending()
        bootMark("ready")
        _status.value = Status.Ready
        loadRestOfCards()
    }

    private object ProgressBridge : IProgressBar {
        private var description = ""
        private var max = 0
        override fun setDescription(s0: String?) {
            description = s0.orEmpty()
            if (description.isNotBlank()) { BootProgress.step = description; bootMark(description) }
        }
        override fun setValue(progress: Int) {
            if (max > 0) BootProgress.forgeFraction = maxOf(BootProgress.forgeFraction, progress.toFloat() / max)
        }
        override fun reset() {}
        override fun setShowETA(b0: Boolean) {}
        override fun setShowCount(b0: Boolean) {}
        override fun setPercentMode(percentMode0: Boolean) {}
        override fun getMaximum() = max
        override fun setMaximum(maximum0: Int) { max = maximum0 }
    }

    // ---- Decks & matches ---------------------------------------------------------

    /** A deck on disk; [custom] marks the player's own (editable) decks. */
    data class DeckEntry(val name: String, val file: File, val custom: Boolean = false)

    enum class Format(val label: String, val maxPlayers: Int) {
        Constructed("Constructed", 4),
        Commander("Commander", 4);

        // GameType's static init needs the engine loaded, so don't touch it eagerly.
        val gameType: GameType
            get() = if (this == Commander) GameType.Commander else GameType.Constructed
    }

    /** The format a Constructed game is limited to; [Any] allows every deck. */
    enum class Legality(val label: String) {
        Any("Any"), Standard("Standard"), Pioneer("Pioneer"), Modern("Modern"),
        Pauper("Pauper"), Legacy("Legacy"), Vintage("Vintage");
    }

    private val legalCache = HashMap<String, Boolean>()

    /**
     * The decks in [decks] that are legal in [legality]. Only the main deck counts (the sideboard
     * holds a deck's Ideas). Slow the first time: it loads every deck, so call it off the main thread.
     */
    fun legalDecks(decks: List<DeckEntry>, legality: Legality): List<DeckEntry> {
        // Before the engine is ready there are no decks, and its formats can't be read yet.
        if (legality == Legality.Any || decks.isEmpty() || status.value != Status.Ready) return decks
        val format = runCatching { FModel.getFormats().getFormat(legality.name) }.getOrNull() ?: return decks
        return decks.filter { entry ->
            val key = "${legality.name}|${entry.file.path}|${entry.file.lastModified()}"
            synchronized(legalCache) { legalCache[key] } ?: runCatching {
                val deck = loadDeck(entry)
                format.isDeckLegal(Deck(deck.name).apply { putSection(DeckSection.Main, deck.main) })
            }.getOrDefault(false).also { synchronized(legalCache) { legalCache[key] = it } }
        }
    }

    private val deckCache = HashMap<Format, List<DeckEntry>>()

    /** The player's own decks first, then the preconstructed ones that ship with Forge. */
    @Synchronized
    fun decks(format: Format): List<DeckEntry> = deckCache.getOrPut(format) { UserDecks.list(format) + precons(format) }

    @Synchronized
    fun invalidateDecks(format: Format) {
        deckCache.remove(format)
        _decksVersion.value++
    }

    private val _decksVersion = MutableStateFlow(0)
    /** Bumps whenever the player's decks change, so lists can reload. */
    val decksVersion: StateFlow<Int> = _decksVersion.asStateFlow()

    private fun precons(format: Format): List<DeckEntry> = run {
        val dir = when (format) {
            Format.Constructed -> ForgeConstants.QUEST_PRECON_DIR
            Format.Commander -> ForgeConstants.COMMANDER_PRECON_DIR
        }
        File(dir).listFiles { f -> f.extension == "dck" }.orEmpty()
            // A few constructed precons are really commander decks; keep each list clean.
            .filter { format == Format.Commander || !it.readText().contains("[Commander]") }
            .map { DeckEntry(it.nameWithoutExtension, it) }
            .sortedBy { it.name.lowercase() }
    }

    fun loadDeck(entry: DeckEntry): Deck = DeckSerializer.fromFile(entry.file)

    /** Starts a free-for-all: the local player against one or more AI opponents. */
    /** How the running match was set up, so it can be saved and rebuilt later. */
    private var currentFormat: Format? = null
    private var currentDecks: List<DeckEntry> = emptyList()

    fun startMatch(format: Format, player: DeckEntry, opponents: List<DeckEntry>) {
        require(opponents.isNotEmpty() && opponents.size < format.maxPlayers)
        launch(format, listOf(player) + opponents, aiNames = null, resume = null)
    }

    /** Rebuilds the saved table (same seats, decks and names) and restores its state. */
    fun resume(saved: SavedGame) {
        val decks = saved.seats.map { DeckEntry(it.deckName, File(it.deckPath)) }
        launch(saved.format, decks, aiNames = saved.seats.drop(1).map { it.name }, resume = saved)
    }

    /** True if the match can be saved right now (spells on the stack are saved too, see SavedGames). */
    fun canSave(): Boolean {
        _match.value?.gameView?.game ?: return false
        return currentFormat != null
    }

    fun saveMatch(): Boolean {
        val game = _match.value?.gameView?.game ?: return false
        val format = currentFormat ?: return false
        return runCatching { SavedGames.save(game, format, currentDecks, _match.value?.savedHistory().orEmpty()) }
            .onFailure { Log.e("Engine", "Save failed", it) }
            .isSuccess
    }

    /** Seat 0 is the local player; the rest are AI opponents. */
    private fun launch(format: Format, decks: List<DeckEntry>, aiNames: List<String>?, resume: SavedGame?) {
        currentFormat = format
        currentDecks = decks
        ThreadUtil.invokeInGameThread {
            val variants = if (format == Format.Commander) setOf(GameType.Commander) else emptySet()
            fun register(entry: DeckEntry) = if (variants.isEmpty()) {
                RegisteredPlayer(loadDeck(entry))
            } else {
                RegisteredPlayer.forVariants(decks.size, variants, loadDeck(entry), null, false, null, null)
            }

            val human = register(decks[0]).apply { setPlayer(GamePlayerUtil.getGuiPlayer()) }
            val ais = decks.drop(1).mapIndexed { i, deck ->
                val name = aiNames?.getOrNull(i)
                register(deck).apply {
                    setPlayer(if (name != null) GamePlayerUtil.createAiPlayer(name) else GamePlayerUtil.createAiPlayer())
                }
            }
            val guiGame = gui.newGuiGame as ComposeGuiGame
            val hosted = gui.hostMatch()
            guiGame.hostedMatch = hosted
            if (resume != null) {
                // Breeze through "who starts" and mulligans, then lay the saved state over the new game.
                guiGame.autoStart = true
                guiGame.fromSave = true
                guiGame.resumeHistory = resume.history
                guiGame.resumeLog = resume.log
                guiGame.resumedWithoutHistory = resume.history.isEmpty()
                hosted.setStartGameHook {
                    // Forge's parser chokes on blank lines (state text written on Windows / edited saves).
                    guiGame.layingBoard = true
                    try {
                        GameState().apply { parse(resume.state.lines().map { it.trim() }.filter { it.isNotBlank() }) }.applyToGame(hosted.game)
                    } finally {
                        guiGame.layingBoard = false
                    }
                    SavedGames.applyChoices(resume.choices, hosted.game)
                }
            }
            _match.value = guiGame
            // Fetch every card image in the match up front: ours first, then the opponents'.
            CardImages.prefetch(
                (listOf(human) + ais).flatMap { rp ->
                    val deck = rp.deck
                    (deck.commanders.orEmpty() + deck.main.toFlatList()).map { it.getImageKey(false) }
                },
            )
            hosted.startMatch(matchRules(format.gameType), variants, listOf(human) + ais, human, guiGame)
        }
    }

    /** Mirrors HostedMatch's defaults, including the warning about cards the AI can't play well. */
    private fun matchRules(type: GameType) = GameRules(type).apply {
        val prefs = FModel.getPreferences()
        setManaBurn(prefs.getPrefBoolean(FPref.LEGACY_MANABURN))
        setOrderCombatants(prefs.getPrefBoolean(FPref.LEGACY_ORDER_COMBATANTS))
        setGamesPerMatch(prefs.getPrefInt(FPref.UI_MATCHES_PER_GAME))
        setWarnAboutAICards(true)
    }

    fun leaveMatch() {
        val current = _match.value ?: return
        _match.value = null
        PromptHost.cancelAll()
        ThreadUtil.invokeInGameThread { runCatching { current.hostedMatch?.endCurrentGame() } }
        // A network match also closes the lobby / connection.
        if (Online.lobby.value != null) Thread { Online.leave() }.start()
    }

    /** Network matches are created by Forge's lobby; their GUI announces itself here when it opens. */
    fun showMatch(game: ComposeGuiGame) {
        if (_match.value !== game) _match.value = game
    }
}
