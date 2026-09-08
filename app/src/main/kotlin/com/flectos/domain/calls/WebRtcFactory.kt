package com.flectos.domain.calls

import android.annotation.SuppressLint
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Proprietario del `PeerConnectionFactory` e del contesto EGL condiviso.
 *
 * Sono risorse native che vanno create UNA volta per processo: due
 * inizializzazioni di libwebrtc nello stesso processo portano a crash difficili
 * da attribuire, e un EglBase per chiamata esaurisce le risorse grafiche dopo
 * qualche videochiamata. Per questo è @Singleton e la creazione è pigra.
 *
 * Non conosce NIP-AC né la macchina a stati: costruisce oggetti WebRTC e basta.
 */
@Singleton
class WebRtcFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /** Contesto EGL condiviso fra encoder, decoder e rendering. */
    val eglBase: EglBase by lazy { EglBase.create() }

    private val factory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .createInitializationOptions()
        )
        PeerConnectionFactory.builder()
            .setAudioDeviceModule(
                JavaAudioDeviceModule.builder(context)
                    // Cancellazione d'eco e soppressione del rumore hardware,
                    // quando il device le offre: senza, in vivavoce si sente
                    // l'eco della propria voce.
                    .setUseHardwareAcousticEchoCanceler(true)
                    .setUseHardwareNoiseSuppressor(true)
                    .createAudioDeviceModule()
            )
            .setVideoEncoderFactory(
                // `true` sul primo parametro: preferisce l'encoder hardware
                // quando c'è. Su un telefono, codificare video in software
                // scalda e consuma batteria in modo evidente.
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun createPeerConnection(
        config: PeerConnection.RTCConfiguration,
        observer: PeerConnection.Observer,
    ): PeerConnection? = factory.createPeerConnection(config, observer)

    // ── Audio ────────────────────────────────────────────────────────────────

    fun createAudioTrack(): Pair<AudioSource, AudioTrack> {
        val source = factory.createAudioSource(MediaConstraints())
        return source to factory.createAudioTrack(AUDIO_TRACK_ID, source)
    }

    // ── Video ────────────────────────────────────────────────────────────────

    /**
     * Apre la fotocamera frontale, o la prima disponibile.
     *
     * Ritorna null se non c'è nessuna fotocamera utilizzabile: succede sugli
     * emulatori e su device senza camera, e deve degradare a chiamata vocale
     * invece di far fallire tutto.
     */
    // CAMERA è un permesso runtime: richiesto prima di avviare una videochiamata
    // (MainActivity/CallActions/CallOverlay). createCapturer è annotato
    // @RequiresPermission(CAMERA) dalla lib WebRTC → lint lo flagga qui, ma al
    // punto d'uso il permesso è già stato concesso; senza camera si degrada a
    // null (vocale). Sopprimiamo il falso positivo statico.
    @SuppressLint("MissingPermission")
    fun createVideoCapturer(): VideoCapturer? {
        val enumerator = Camera2Enumerator(context)
        val nomi = enumerator.deviceNames
        val frontale = nomi.firstOrNull { enumerator.isFrontFacing(it) }
        val scelta = frontale ?: nomi.firstOrNull() ?: return null
        return enumerator.createCapturer(scelta, null)
    }

    /**
     * Collega un capturer a una traccia video.
     *
     * Il [SurfaceTextureHelper] va rilasciato insieme alla traccia: è un thread
     * con la sua superficie, e lasciarlo aperto tiene occupata la fotocamera
     * anche a chiamata finita.
     */
    fun createVideoTrack(capturer: VideoCapturer): VideoBundle {
        val helper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
        val source = factory.createVideoSource(capturer.isScreencast)
        capturer.initialize(helper, context, source.capturerObserver)
        capturer.startCapture(WIDTH, HEIGHT, FPS)
        return VideoBundle(
            capturer = capturer,
            helper = helper,
            source = source,
            track = factory.createVideoTrack(VIDEO_TRACK_ID, source),
        )
    }

    /** Le quattro risorse video vivono e muoiono insieme: tenerle unite evita di dimenticarne una. */
    data class VideoBundle(
        val capturer: VideoCapturer,
        val helper: SurfaceTextureHelper,
        val source: VideoSource,
        val track: VideoTrack,
    ) {
        fun release() {
            // Ordine: prima si ferma la sorgente dei frame, poi si dismettono
            // gli oggetti che li ricevono. Al contrario, il capturer
            // continuerebbe a spingere frame verso una sorgente già liberata.
            runCatching { capturer.stopCapture() }
            runCatching { capturer.dispose() }
            // La TRACCIA va dismessa, e prima non lo era: ogni videochiamata
            // lasciava un oggetto nativo vivo per sempre. Non lo vede nessun
            // profiler Kotlin, perché la memoria è fuori dallo heap gestito.
            runCatching { track.dispose() }
            runCatching { source.dispose() }
            runCatching { helper.dispose() }
        }
    }

    companion object {
        const val AUDIO_TRACK_ID = "flectos-audio"
        const val VIDEO_TRACK_ID = "flectos-video"
        const val STREAM_ID = "flectos-stream"

        // 720p a 30fps: il punto in cui la qualità è buona e la banda resta
        // ragionevole anche quando la chiamata passa da un relay a pagamento.
        private const val WIDTH = 1280
        private const val HEIGHT = 720
        private const val FPS = 30
    }
}
