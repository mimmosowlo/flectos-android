package com.flectos.ui.calls

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.local.CallHistoryDao
import com.flectos.data.local.CallSettings
import com.flectos.data.local.CallSettingsRepository
import com.flectos.data.local.MessageDao
import com.flectos.data.local.ReadStatusRepository
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.repository.BlockRepository
import com.flectos.data.repository.ContactRepository
import com.flectos.data.repository.ProfileRepository
import com.flectos.data.repository.SavedContactRepository
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.calls.CallConversationPolicy
import com.flectos.domain.crypto.Bech32
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CallableContactRow(
    val pubkey: String,
    val displayName: String,
    val pictureUrl: String?,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CallsViewModel @Inject constructor(
    private val callHistoryDao: CallHistoryDao,
    private val messageDao: MessageDao,
    private val readStatusRepository: ReadStatusRepository,
    private val blockRepository: BlockRepository,
    private val profileRepository: ProfileRepository,
    private val contactRepository: ContactRepository,
    private val savedContactRepository: SavedContactRepository,
    private val relayRepository: RelayRepository,
    private val keyManager: KeyManager,
    private val callSettingsRepository: CallSettingsRepository,
) : ViewModel() {

    private val hex64 = Regex("^[0-9a-fA-F]{64}$")

    val myPubkey: String? get() = keyManager.getPublicKeyHex()

    private val blockedPubkeys: Flow<Set<String>> = blockRepository.blockedPubkeys()
        .map { set -> set.map { it.lowercase() }.toSet() }

    val calls: StateFlow<List<CallRecordEntity>> = combine(
        callHistoryDao.observeAll(),
        blockedPubkeys,
    ) { allCalls, blocked ->
        allCalls.filter { it.peerPubkey.lowercase() !in blocked }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val unreadMissedCount: StateFlow<Int> = combine(
        callHistoryDao.observeAll(),
        readStatusRepository.observeCallsTabSeenAt(),
        readStatusRepository.getAllLastRead(),
        messageDao.getLatestMessagePerConversation(),
        blockedPubkeys,
    ) { allCalls, seenAt, lastRead, _, blocked ->
        val lastSent = messageDao.getLastSentTimestamps().associate { it.conversationId to it.lastSent }
        CallConversationPolicy.countUnreadCallsTab(
            calls = allCalls,
            callsTabSeenAt = seenAt,
            lastReadByPeer = lastRead,
            lastOwnMessageAtByPeer = lastSent,
            blocked = blocked,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val nicknames: StateFlow<Map<String, String>> = contactRepository.getAllNicknames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val allKnownPeerPubkeys: StateFlow<Set<String>> = combine(
        calls,
        savedContactRepository.contactPubkeys(),
        messageDao.getLatestMessagePerConversation(),
        blockedPubkeys,
    ) { callRows, saved, latestMessages, blocked ->
        val me = keyManager.getPublicKeyHex()?.lowercase()
        val set = LinkedHashSet<String>()
        callRows.forEach { set.add(it.peerPubkey.lowercase()) }
        saved.forEach { set.add(it.lowercase()) }
        latestMessages.forEach { set.add(it.conversationId.lowercase()) }
        set.removeAll { !hex64.matches(it) || it in blocked || (me != null && it == me) }
        set
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val profiles: StateFlow<Map<String, ProfileEntity>> = allKnownPeerPubkeys
        .map { it.toList() }
        .distinctUntilChanged()
        .flatMapLatest { pubkeys ->
            if (pubkeys.isEmpty()) flowOf(emptyMap())
            else profileRepository.getProfiles(pubkeys).map { list -> list.associateBy { it.pubkey } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val callableContacts: StateFlow<List<CallableContactRow>> = combine(
        allKnownPeerPubkeys,
        profiles,
        nicknames,
    ) { pubkeys, profileMap, nicknameMap ->
        pubkeys.map { pk ->
            CallableContactRow(
                pubkey = pk,
                displayName = DisplayNameResolver.resolve(nicknameMap[pk], profileMap[pk], pk),
                pictureUrl = profileMap[pk]?.picture,
            )
        }.sortedBy { it.displayName.lowercase() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val showExternalAvatars: StateFlow<Boolean> = relayRepository.showExternalAvatars
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val callSettings: StateFlow<CallSettings> = callSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CallSettings())

    init {
        allKnownPeerPubkeys
            .onEach { peers ->
                if (peers.isNotEmpty()) {
                    profileRepository.setTrackedContacts(peers, keyManager.getPublicKeyHex())
                }
            }
            .launchIn(viewModelScope)
    }

    fun markCallsTabSeen() {
        val nowSec = System.currentTimeMillis() / 1000L
        val maxCallAt = calls.value.maxOfOrNull { it.startedAt } ?: 0L
        val target = maxOf(nowSec, maxCallAt)
        viewModelScope.launch {
            readStatusRepository.markCallsTabSeen(target)
        }
    }

    fun resolveDirectTarget(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val decoded = when {
            hex64.matches(trimmed) -> trimmed.lowercase()
            trimmed.startsWith("npub1", ignoreCase = true) ->
                runCatching { Bech32.decode(trimmed).takeIf { it.length == 64 }?.lowercase() }.getOrNull()
            else -> null
        } ?: return null
        val me = keyManager.getPublicKeyHex()?.lowercase()
        if (me != null && decoded == me) return null
        return decoded
    }
}
