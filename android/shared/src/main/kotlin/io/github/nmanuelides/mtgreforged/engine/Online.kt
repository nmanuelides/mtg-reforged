package io.github.nmanuelides.mtgreforged.engine

import forge.deck.Deck
import forge.game.GameType
import forge.gamemodes.match.GameLobby
import forge.gamemodes.match.LobbySlotType
import forge.gamemodes.net.ChatMessage
import forge.gamemodes.net.IOnlineChatInterface
import forge.gamemodes.net.IOnlineLobby
import forge.gamemodes.net.IRemote
import forge.gamemodes.net.NetConnectUtil
import forge.gamemodes.net.client.FGameClient
import forge.gamemodes.net.event.UpdateLobbyPlayerEvent
import forge.gamemodes.net.server.FServerManager
import forge.gui.interfaces.ILobbyView
import forge.interfaces.IPlayerChangeListener
import forge.localinstance.properties.ForgeConstants
import forge.localinstance.properties.ForgeNetPreferences
import forge.model.FModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import io.github.nmanuelides.mtgreforged.platform.Log
import io.github.nmanuelides.mtgreforged.platform.MainThread

/**
 * Play with friends on top of Forge's own server / client (Netty, port 36743): one device
 * hosts a lobby, friends join with a room code over the internet ([Relay]) or with its address
 * on the same Wi-Fi, everyone picks a deck and readies up, and the host starts. The match itself then runs through the usual
 * [io.github.nmanuelides.mtgreforged.match.ComposeGuiGame] on every device.
 */
object Online {
    private const val TAG = "Online"

    enum class Role { Host, Guest }

    data class Seat(
        val index: Int,
        val name: String,
        val kind: LobbySlotType,
        val ready: Boolean,
        val deck: String?,
        val mine: Boolean,
    )

    data class Lobby(
        val role: Role,
        val format: Engine.Format,
        val seats: List<Seat> = emptyList(),
        /** Addresses friends on the same Wi-Fi can type to join (host only). */
        val addresses: List<String> = emptyList(),
        /** Code friends anywhere can type to join (host only, with an activated device). */
        val room: String? = null,
        val messages: List<String> = emptyList(),
        val error: String? = null,
    )

    private val _lobby = MutableStateFlow<Lobby?>(null)
    val lobby: StateFlow<Lobby?> = _lobby.asStateFlow()

    private var gameLobby: GameLobby? = null
    private var changes: IPlayerChangeListener? = null
    private var client: FGameClient? = null

    private val view = object : ILobbyView {
        override fun setPlayerChangeListener(listener: IPlayerChangeListener) { changes = listener }
        override fun update(fullUpdate: Boolean) = publish()
        override fun update(slot: Int, type: LobbySlotType) = publish()
    }

    private val onlineLobby = object : IOnlineLobby {
        override fun setLobby(lobby: GameLobby): ILobbyView { gameLobby = lobby; return view }
        override fun setClient(client: FGameClient) { this@Online.client = client }
        override fun closeConn(msg: String) {
            _lobby.value = _lobby.value?.copy(error = msg)
        }
    }

    private val chat = object : IOnlineChatInterface {
        override fun setGameClient(iRemote: IRemote) {}
        override fun addMessage(message: ChatMessage) {
            val text = listOfNotNull(message.source, message.message).joinToString(": ")
            _lobby.value = _lobby.value?.let { it.copy(messages = (it.messages + text).takeLast(30)) }
        }
    }

    val port: Int get() = FModel.getNetPreferences().getPrefInt(ForgeNetPreferences.FNetPref.NET_PORT)

    /** Opens a lobby on this device. Call off the main thread. */
    fun host(format: Engine.Format, playerName: String) {
        leave()
        rename(playerName)
        _lobby.value = Lobby(Role.Host, format)
        // Same Wi-Fi needs no router port mapping (and the room code goes through the relay):
        // don't ask about UPnP every time a game is hosted.
        FModel.getNetPreferences().setPref(ForgeNetPreferences.FNetPref.UPnP, "NEVER")
        NetConnectUtil.host(onlineLobby, chat)
        gameLobby?.let { lobby ->
            if (format == Engine.Format.Commander) lobby.applyVariant(GameType.Commander)
        }
        val addresses = runCatching { FServerManager.getAllLocalAddresses().values }.getOrDefault(emptyList())
            .filter { '.' in it && !it.startsWith("127.") }
            .map { "$it:$port" }
        _lobby.value = _lobby.value?.copy(addresses = addresses)
        // Friends on the same Wi-Fi see this game listed on their join screen.
        LanDiscovery.announce({
            val lobby = gameLobby?.takeIf { _lobby.value?.role == Role.Host } ?: return@announce null
            val open = (0 until lobby.numberOfSlots).count { lobby.getSlot(it).type == LobbySlotType.OPEN }
            Triple(playerName.ifBlank { "Player" }, format.label, open)
        }, port)
        if (Relay.configured && Relay.activated.value) {
            runCatching { Relay.openRoom(port) { lost -> _lobby.value = _lobby.value?.copy(room = null, error = lost) } }
                .onSuccess { room -> _lobby.value = _lobby.value?.copy(room = room) }
                .onFailure { _lobby.value = _lobby.value?.copy(error = "Online room: ${it.message}") }
        }
        publish()
    }

    /** A room code (5 letters / digits) rather than an address. */
    fun isRoomCode(text: String) = Regex("[A-Za-z0-9]{5}").matches(text.trim())

    /** Joins a friend's lobby by room code ("K7QXM") or address ("192.168.1.20[:36743]"). Call off the main thread. */
    fun join(address: String, format: Engine.Format, playerName: String) {
        // Heartbeats every 4 s and give up on silence after 12 s: a dropped connection shows on
        // screen quickly and reconnecting starts at once (Forge's defaults are 15 s and 45 s).
        System.setProperty("forge.net.heartbeatInterval", "4")
        System.setProperty("forge.net.readerIdle", "12")
        leave()
        rename(playerName)
        _lobby.value = Lobby(Role.Guest, format)
        val target = if (isRoomCode(address)) {
            val local = runCatching { Relay.listen(address) }.getOrElse { return fail(it.message ?: "Couldn't join that game.") }
            "127.0.0.1:$local"
        } else address.trim().let { if (':' in it) it else "$it:$port" }
        val result = runCatching { NetConnectUtil.join(target, onlineLobby, chat) }.getOrElse {
            ChatMessage(null, ForgeConstants.CONN_ERROR_PREFIX + (it.message ?: "connection failed"))
        }
        val text = result.message.orEmpty()
        when {
            text == ForgeConstants.INVALID_HOST_COMMAND -> fail("That address doesn't look right.")
            text.startsWith(ForgeConstants.CONN_ERROR_PREFIX) -> fail(text.removePrefix(ForgeConstants.CONN_ERROR_PREFIX))
            else -> publish()
        }
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        client = null
        gameLobby = null
        _lobby.value = _lobby.value?.copy(error = message)
    }

    private fun rename(name: String) {
        if (name.isBlank()) return
        FModel.getPreferences().setPref(forge.localinstance.properties.ForgePreferences.FPref.PLAYER_NAME, name.trim())
    }

    /** My seat: the host is always seat 0; a guest gets whichever seat the host assigned. */
    private fun mySeat(): Int {
        val lobby = gameLobby ?: return -1
        return (0 until lobby.numberOfSlots).firstOrNull { lobby.mayEdit(it) && lobby.getSlot(it).type != LobbySlotType.AI } ?: -1
    }

    /** The deck I picked, shown on my seat right away (a guest's lobby only learns it from the host). */
    @Volatile private var myDeck: String? = null

    fun chooseDeck(deck: Deck) {
        val seat = mySeat().takeIf { it >= 0 } ?: return
        myDeck = deck.name
        changes?.update(seat, UpdateLobbyPlayerEvent.deckUpdate(deck))
        publish()
    }

    fun setReady(ready: Boolean) {
        val seat = mySeat().takeIf { it >= 0 } ?: return
        changes?.update(seat, UpdateLobbyPlayerEvent.isReadyUpdate(ready))
    }

    /** Host: one more seat, open for a friend. */
    fun addSeat() {
        val lobby = gameLobby ?: return
        if (lobby.numberOfSlots < 4) lobby.addSlot()
        publish()
    }

    fun removeSeat(index: Int) {
        val lobby = gameLobby ?: return
        if (index > 0 && lobby.mayRemove(index)) lobby.removeSlot(index)
        publish()
    }

    /** Host: turn an open seat into an AI opponent with [deck], or back into an open seat. */
    fun setAi(index: Int, deck: Deck?) {
        val listener = changes ?: return
        if (deck == null) {
            listener.update(index, UpdateLobbyPlayerEvent.create(LobbySlotType.OPEN, "", -1, -1, index, false, false, emptySet(), null))
        } else {
            listener.update(index, UpdateLobbyPlayerEvent.create(LobbySlotType.AI, "AI ${index + 1}", -1, -1, index, false, false, emptySet(), null))
            listener.update(index, UpdateLobbyPlayerEvent.deckUpdate(deck))
            listener.update(index, UpdateLobbyPlayerEvent.isReadyUpdate(true))
        }
        publish()
    }

    /** Host: starts the match once everyone is ready (Forge reports what's missing otherwise). */
    fun start() {
        val lobby = gameLobby ?: return
        Thread {
            val run = runCatching { lobby.startGame() }.onSuccess { if (it != null) LanDiscovery.stopAnnouncing() }.onFailure { Log.w(TAG, "start failed", it) }.getOrNull()
            if (run != null) MainThread.post(run)
        }.start()
    }

    /**
     * Host: asks every friend in the game whether [asker] may undo; true only if they all allow
     * it. Blocks until each one answers (one after another). Call from the game thread.
     */
    fun voteUndo(asker: String): Boolean {
        val lobby = gameLobby ?: return false
        val server = FServerManager.getInstance()
        return (0 until lobby.numberOfSlots).filter { lobby.getSlot(it).type == LobbySlotType.REMOTE }.all { i ->
            runCatching {
                server.getGui(i)?.confirm(null, "$asker wants to undo their last play. Allow it?", true, listOf("Allow", "Don't allow")) == true
            }.onFailure { Log.w(TAG, "undo vote failed for seat $i", it) }.getOrDefault(false)
        }
    }

    /** Host: sends the board as it is now to every friend (after an undo). Call from the game thread. */
    fun refreshGuests() {
        val lobby = gameLobby ?: return
        val server = FServerManager.getInstance()
        (0 until lobby.numberOfSlots).filter { lobby.getSlot(it).type == LobbySlotType.REMOTE }.forEach { i ->
            runCatching { (server.getGui(i) as? forge.gamemodes.net.ProtocolGuiGame)?.updateGameView() }
        }
    }

    fun leave() {
        LanDiscovery.stopAnnouncing()
        runCatching { client?.close() }
        Relay.stop()
        if (_lobby.value?.role == Role.Host) runCatching { FServerManager.getInstance().stopServer() }
        client = null
        gameLobby = null
        changes = null
        myDeck = null
        _lobby.value = null
    }

    private fun publish() {
        val lobby = gameLobby ?: return
        // Host: always keep a free seat (up to 4) so the next friend can join without anyone
        // pressing "Add seat" first; Forge turns a guest away when every seat is taken.
        if (_lobby.value?.role == Role.Host && lobby.numberOfSlots < 4 &&
            (0 until lobby.numberOfSlots).none { lobby.getSlot(it).type == LobbySlotType.OPEN }
        ) {
            val before = lobby.numberOfSlots
            lobby.addSlot()
            if (lobby.numberOfSlots > before) return // the lobby update publishes again
        }
        val me = mySeat()
        val seats = (0 until lobby.numberOfSlots).map { i ->
            val slot = lobby.getSlot(i)
            Seat(
                index = i,
                name = slot.name?.takeIf { it.isNotBlank() } ?: if (slot.type == LobbySlotType.OPEN) "Open seat" else "Player ${i + 1}",
                kind = slot.type,
                ready = slot.isReady,
                deck = slot.deck?.name ?: myDeck?.takeIf { i == me },
                mine = i == me,
            )
        }
        _lobby.value = _lobby.value?.copy(seats = seats)
    }
}
