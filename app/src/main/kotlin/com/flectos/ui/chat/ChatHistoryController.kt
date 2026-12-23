package com.flectos.ui.chat

import com.flectos.data.local.MessageCursor
import com.flectos.data.local.MessageDao
import com.flectos.data.local.MessageWindowAnchor
import com.flectos.data.local.messageWindowQuery
import com.flectos.data.local.entities.MessageEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class HistoryLanding { START, END, TARGET, KEEP }

data class ChatHistoryWindow(
    val conversation: String? = null,
    val messages: List<MessageEntity> = emptyList(),
    val loading: Boolean = true,
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    val followingLatest: Boolean = true,
    val lastSent: Long = 0,
    val unreadCount: Int = 0,
    val firstUnreadId: String? = null,
    val generation: Long = 0,
    val landing: HistoryLanding = HistoryLanding.END,
    val targetId: String? = null,
)

/**
 * One SQL window, no accumulating page cache. Historical windows do not follow
 * the live tail. Navigation resolves wire IDs inside the active conversation,
 * preserving DM rumor IDs and group event IDs without loading the whole chat.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ChatHistoryController(private val dao: MessageDao, private val scope: CoroutineScope) {
    private data class Request(val conversation: String, val anchor: MessageWindowAnchor,
        val unreadAfter: Long, val generation: Long, val landing: HistoryLanding, val targetId: String? = null)
    private val request = MutableStateFlow<Request?>(null)
    private var conversation: String? = null
    private var unreadAfter = Long.MAX_VALUE
    private var sequence = 0L
    private var lookup: Job? = null
    private var session = 0L
    private val _missing = MutableStateFlow(false)
    val missing: StateFlow<Boolean> = _missing.asStateFlow()
    fun dismissMissing() { _missing.value = false }

    private var displayed = ChatHistoryWindow()
    val state: StateFlow<ChatHistoryWindow> = request.flatMapLatest { req ->
        if (req == null) flowOf(ChatHistoryWindow())
        else dao.observeMessageWindow(messageWindowQuery(req.conversation, req.anchor)).mapLatest { rows ->
            val first = rows.firstOrNull()
            val last = rows.lastOrNull()
            val meta = if (first != null && last != null) dao.getWindowMetadata(req.conversation,
                first.createdAt, first.id, last.createdAt, last.id, req.unreadAfter) else null
            ChatHistoryWindow(req.conversation, rows, loading = false,
                hasOlder = meta?.hasOlder == true, hasNewer = meta?.hasNewer == true,
                followingLatest = req.anchor == MessageWindowAnchor.Latest,
                lastSent = meta?.lastSent ?: 0, unreadCount = meta?.unreadCount ?: 0, firstUnreadId = meta?.firstUnreadId,
                generation = req.generation, landing = req.landing, targetId = req.targetId)
        }.onStart {
            // Preserve the displayed page during asynchronous navigation.
            val previous = displayed.takeIf { it.conversation == req.conversation } ?: ChatHistoryWindow()
            emit(previous.copy(loading = true))
        }
    }.onEach { displayed = it }.stateIn(scope, SharingStarted.Eagerly, ChatHistoryWindow())

    fun open(id: String, target: String? = null, boundary: Long = Long.MAX_VALUE) {
        lookup?.cancel()
        val expected = ++session
        conversation = id; unreadAfter = boundary
        request.value = null
        _missing.value = false
        lookup = scope.launch {
            val located = when {
                target != null -> dao.findConversationMessage(id, target)
                boundary >= 0 && boundary < Long.MAX_VALUE -> dao.firstUnreadMessage(id, boundary)
                else -> null
            }
            if (session != expected) return@launch
            if (target != null && located == null) _missing.value = true
            if (located == null) navigate(MessageWindowAnchor.Latest, HistoryLanding.END)
            else navigate(MessageWindowAnchor.Around(MessageCursor(located)), HistoryLanding.TARGET, located.id)
        }
    }

    fun close() {
        lookup?.cancel(); session++
        conversation = null; request.value = null; _missing.value = false
    }

    private fun navigate(anchor: MessageWindowAnchor, landing: HistoryLanding, target: String? = null) {
        val id = conversation ?: return
        request.value = Request(id, anchor, unreadAfter, ++sequence, landing, target)
    }

    fun older() {
        val current = state.value
        if (current.loading || !current.hasOlder) return
        lookup?.cancel()
        current.messages.firstOrNull()?.let { navigate(MessageWindowAnchor.Before(MessageCursor(it)), HistoryLanding.END) }
    }
    fun newer() {
        val current = state.value
        if (current.loading || !current.hasNewer) return
        lookup?.cancel()
        current.messages.lastOrNull()?.let { navigate(MessageWindowAnchor.After(MessageCursor(it)), HistoryLanding.START) }
    }
    fun latest() { lookup?.cancel(); navigate(MessageWindowAnchor.Latest, HistoryLanding.END) }

    /**
     * Scorrimento continuo: sposta la finestra di mezza pagina verso un bordo,
     * centrandola sul primo (o ultimo) messaggio caricato. Meta' dei messaggi
     * restano, e la LazyColumn con chiavi stabili tiene fermo il messaggio sullo
     * schermo: nessun atterraggio ([HistoryLanding.KEEP]).
     */
    fun extendOlder() {
        val current = state.value
        if (current.loading || !current.hasOlder) return
        lookup?.cancel()
        current.messages.firstOrNull()?.let { navigate(MessageWindowAnchor.Around(MessageCursor(it)), HistoryLanding.KEEP) }
    }
    fun extendNewer() {
        val current = state.value
        if (current.loading || !current.hasNewer) return
        lookup?.cancel()
        current.messages.lastOrNull()?.let { navigate(MessageWindowAnchor.Around(MessageCursor(it)), HistoryLanding.KEEP) }
    }

    /** Arrivati in fondo all'ultima finestra: si torna a seguire i messaggi nuovi, senza spostare la vista. */
    fun resumeFollowing() {
        val current = state.value
        if (current.loading || current.followingLatest || current.hasNewer) return
        lookup?.cancel()
        navigate(MessageWindowAnchor.Latest, HistoryLanding.KEEP)
    }

    /** Freeze the lower boundary when the user leaves the bottom of a live page. */
    fun pauseFollowing() {
        val current = state.value
        if (current.loading || !current.followingLatest) return
        current.messages.firstOrNull()?.let { navigate(MessageWindowAnchor.From(MessageCursor(it)), HistoryLanding.KEEP) }
    }

    fun jump(wireId: String) {
        val id = conversation ?: return
        val expected = session
        lookup?.cancel()
        lookup = scope.launch {
            try {
                val target = dao.findConversationMessage(id, wireId)
                if (session != expected) return@launch
                if (target == null) _missing.value = true
                else navigate(MessageWindowAnchor.Around(MessageCursor(target)), HistoryLanding.TARGET, target.id)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _missing.value = true }
        }
    }
}
