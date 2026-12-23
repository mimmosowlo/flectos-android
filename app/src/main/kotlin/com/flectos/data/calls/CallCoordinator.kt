package com.flectos.data.calls

import android.content.Context
import android.media.AudioDeviceInfo
import com.flectos.data.local.ContactDao
import com.flectos.data.local.ProfileDao
import com.flectos.data.notifications.CallNotifier
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.calls.CallManager
import com.flectos.domain.calls.CallSession
import com.flectos.domain.calls.NipAC
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Collega lo stato della chiamata al mondo Android: suoneria, notifiche,
 * servizio in foreground.
 *
 * Vive nell'Application e non in un ViewModel perché una chiamata deve
 * squillare anche con l'app chiusa, quando nessuna schermata è composta. È anche
 * ciò che fa esistere CallManager fin dall'avvio del processo: senza, la
 * sottoscrizione ai segnali nascerebbe solo alla prima apertura della UI, e una
 * chiamata in arrivo prima di allora non arriverebbe da nessuna parte.
 */
@Singleton
class CallCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val calls: CallManager,
    private val ringer: CallRinger,
    private val notifier: CallNotifier,
    private val audioRouter: CallAudioRouter,
    private val deviceLocks: CallDeviceLocks,
    // Lazy come altrove: i provider dei DAO lanciano finché il database non è
    // aperto, e questo oggetto nasce all'avvio del processo.
    private val profileDao: dagger.Lazy<ProfileDao>,
    private val contactDao: dagger.Lazy<ContactDao>,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var avviato = false

    fun start() {
        if (avviato) return
        avviato = true
        notifier.ensureChannel()

        calls.state
            .map { it.status to it.peerPubkey }
            .distinctUntilChanged()
            .onEach { (status, peer) -> onStatus(status, peer) }
            .launchIn(scope)

        calls.events
            .onEach { onEvent(it) }
            .launchIn(scope)

        // Sensore di prossimità: spegne lo schermo all'orecchio SOLO durante una
        // chiamata vocale su auricolare (senza video né vivavoce/cuffie).
        combine(calls.state, audioRouter.selected) { state, selected ->
            val active = state.status == CallSession.State.OFFERING ||
                state.status == CallSession.State.CONNECTING ||
                state.status == CallSession.State.CONNECTED
            val earpiece = selected?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            val noVideo = !state.localVideo && !state.remoteVideo
            active && earpiece && noVideo
        }
            .distinctUntilChanged()
            .onEach { enabled -> deviceLocks.setProximityEnabled(enabled) }
            .launchIn(scope)
    }

    private suspend fun onStatus(status: CallSession.State, peer: String?) {
        when (status) {
            CallSession.State.INCOMING -> {
                val nome = nome(peer)
                // Token nuovo a ogni squillo: è ciò che distingue il "Rispondi"
                // della NOSTRA notifica da un intent mandato da un'altra app.
                notifier.showIncoming(
                    nome,
                    calls.state.value.callType == NipAC.CallType.VIDEO,
                    calls.newAcceptToken(),
                )
                ringer.startIncoming()
            }

            CallSession.State.OFFERING -> {
                ringer.startOutgoing()
                // Il servizio parte già da qui, non all'aggancio: in una chiamata
                // in uscita il microfono è aperto dal primo istante, e se l'utente
                // esce dall'app mentre squilla il processo verrebbe sospeso con il
                // microfono attivo e la chiamata a metà.
                avviaServizio(peer)
            }

            CallSession.State.CONNECTING, CallSession.State.CONNECTED -> {
                // Il silenzio è la conferma che qualcosa è successo: da qui in poi
                // continuare a squillare sarebbe solo rumore.
                ringer.stop()
                notifier.cancelIncoming()
                avviaServizio(peer)
            }

            CallSession.State.IDLE, CallSession.State.ENDED -> {
                ringer.stop()
                notifier.cancelIncoming()
                CallForegroundService.stop(context)
            }
        }
    }

    private suspend fun avviaServizio(peer: String?) {
        CallForegroundService.start(
            context,
            nome(peer),
            calls.state.value.callType == NipAC.CallType.VIDEO,
        )
    }

    private suspend fun onEvent(event: CallManager.Event) {
        if (event !is CallManager.Event.Ended) return
        if (!persa(event)) return
        notifier.showMissed(nome(event.peerPubkey), event.peerPubkey)
    }

    /**
     * Una chiamata è "persa" solo se non ha mai risposto NESSUNO qui.
     *
     * Un rifiuto esplicito non lo è — è stata una nostra decisione. Nemmeno una
     * chiusa da un altro nostro dispositivo: là la chiamata è stata presa, e una
     * notifica di persa mentre si sta parlando dall'altro telefono sarebbe
     * semplicemente falsa.
     */
    private fun persa(e: CallManager.Event.Ended): Boolean {
        if (e.direction != CallSession.Direction.IN || e.info.answered) return false
        return when (e.info.reason) {
            CallSession.EndReason.TIMEOUT,
            CallSession.EndReason.HANGUP_REMOTE,
            CallSession.EndReason.GLARE_LOST -> true
            else -> false
        }
    }

    /** Nome dal database LOCALE. Mai un relay: vedi CallViewModel. */
    private suspend fun nome(pubkey: String?): String {
        if (pubkey == null) return ""
        val nickname = runCatching { contactDao.get().getContactOnce(pubkey)?.nickname }.getOrNull()
        val profile = runCatching { profileDao.get().getProfileOnce(pubkey) }.getOrNull()
        return DisplayNameResolver.resolve(nickname, profile, pubkey)
    }
}
