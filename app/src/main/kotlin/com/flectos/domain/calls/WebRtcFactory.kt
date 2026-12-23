package com.flectos.domain.calls

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import android.view.OrientationEventListener
import android.view.Surface
import dagger.hilt.android.qualifiers.ApplicationContext
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CapturerObserver
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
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
            .setAudioDeviceModule(audioDeviceModule)
            .setVideoEncoderFactory(
                // `true` sul primo parametro: preferisce l'encoder hardware
                // quando c'è. Su un telefono, codificare video in software
                // scalda e consuma batteria in modo evidente.
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    /**
     * Il modulo audio del processo, tenuto in mano per una ragione sola: poterlo
     * RIAVVIARE quando la registrazione cade.
     *
     * Le due callback non sono decorazione. A schermo spento, o quando un'altra
     * app prende il microfono, `AudioRecord` può morire: libwebrtc lo segnala qui
     * e da quel momento il sender spedisce silenzio, senza che nulla nell'app se
     * ne accorga. `onWebRtcAudioRecordStop` è il segnale più importante dei due —
     * è quello che arriva quando la registrazione si ferma, comunque sia andata.
     *
     * Chi ascolta è la sessione in corso ([osservaCadutaMicrofono]): il modulo è
     * uno per processo, la sessione è una per chiamata.
     */
    private val audioDeviceModule: JavaAudioDeviceModule by lazy {
        JavaAudioDeviceModule.builder(context)
            // Cancellazione d'eco e soppressione del rumore hardware, quando il
            // device le offre: senza, in vivavoce si sente l'eco della propria
            // voce.
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(errorMessage: String) =
                    notificaCadutaMicrofono("inizializzazione: $errorMessage")

                override fun onWebRtcAudioRecordStartError(
                    errorCode: JavaAudioDeviceModule.AudioRecordStartErrorCode,
                    errorMessage: String,
                ) = notificaCadutaMicrofono("avvio ($errorCode): $errorMessage")

                override fun onWebRtcAudioRecordError(errorMessage: String) =
                    notificaCadutaMicrofono("in corso: $errorMessage")
            })
            .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                override fun onWebRtcAudioRecordStart() {
                    // Stato normale: la registrazione è partita.
                }

                override fun onWebRtcAudioRecordStop() =
                    notificaCadutaMicrofono("registrazione fermata dal sistema")
            })
            .createAudioDeviceModule()
    }

    // ── Microfono caduto ─────────────────────────────────────────────────────

    /** Chi vuole sapere che la registrazione è caduta. Uno per processo. */
    private val spettatoriMicrofono = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    /**
     * Registra un ascoltatore della caduta del microfono e restituisce la funzione
     * che lo toglie. Va chiamata alla fine della sessione: una sessione chiusa che
     * resta in ascolto riavvierebbe la registrazione di una chiamata che non c'è.
     */
    fun osservaCadutaMicrofono(ascoltatore: (String) -> Unit): () -> Unit {
        spettatoriMicrofono.add(ascoltatore)
        return { spettatoriMicrofono.remove(ascoltatore) }
    }

    /**
     * Riavvio forzato della registrazione.
     *
     * `stop` + `start` è il modo di far ricreare l'oggetto `AudioRecord` a
     * libwebrtc: senza il passaggio da fermo, una sessione di registrazione morta
     * resterebbe morta e ogni tentativo successivo non cambierebbe niente.
     */
    fun riavviaRegistrazione() {
        runCatching {
            audioDeviceModule.requestStopRecording()
            audioDeviceModule.requestStartRecording()
        }.onFailure {
            Log.w(TAG, "riavvio della registrazione non riuscito: ${it.message}")
        }
    }

    private fun notificaCadutaMicrofono(motivo: String) {
        for (a in spettatoriMicrofono) {
            // Una callback che lancia non deve fermare le altre né propagarsi
            // dentro libwebrtc: lì diventerebbe un crash nativo.
            runCatching { a(motivo) }
        }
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

    fun hasMultipleCameras(): Boolean = runCatching {
        Camera2Enumerator(context).deviceNames.size >= 2
    }.getOrDefault(false)

    /**
     * Collega un capturer a una traccia video.
     *
     * Il [SurfaceTextureHelper] va rilasciato insieme alla traccia: è un thread
     * con la sua superficie, e lasciarlo aperto tiene occupata la fotocamera
     * anche a chiamata finita.
     *
     * Avvolge `source.capturerObserver` con un correttore basato su
     * [OrientationEventListener]: `Camera2Session` di libwebrtc legge solo
     * `Display.getRotation()`, che resta bloccato a 0° quando l'utente ha la
     * rotazione automatica spenta. Senza questa correzione, girando il telefono
     * in orizzontale il peer vedeva il video ruotato di 90° di lato.
     */
    fun createVideoTrack(capturer: VideoCapturer, initialFrontCamera: Boolean = true): VideoBundle {
        val helper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
        val source = factory.createVideoSource(capturer.isScreencast)
        val frontRef = java.util.concurrent.atomic.AtomicBoolean(initialFrontCamera)
        val physicalDegRef = java.util.concurrent.atomic.AtomicInteger(-1)
        val displayManager = context.getSystemService(DisplayManager::class.java)

        val orientationListener = runCatching {
            object : OrientationEventListener(context) {
                override fun onOrientationChanged(orientation: Int) {
                    val snapped = snapPhysicalOrientationDeg(orientation)
                    if (snapped >= 0) physicalDegRef.set(snapped)
                }
            }.apply { if (canDetectOrientation()) enable() }
        }.getOrNull()

        val delegate = source.capturerObserver
        val observer = object : CapturerObserver {
            override fun onCapturerStarted(success: Boolean) = delegate.onCapturerStarted(success)
            override fun onCapturerStopped() = delegate.onCapturerStopped()
            override fun onFrameCaptured(frame: VideoFrame) {
                val physical = physicalDegRef.get()
                if (physical < 0) {
                    delegate.onFrameCaptured(frame)
                    return
                }
                val displayDeg = when (displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
                    Surface.ROTATION_90 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_270 -> 270
                    else -> 0
                }
                val corrected = computeVideoRotationCorrection(
                    rawRotation = frame.rotation,
                    isFrontCamera = frontRef.get(),
                    displayRotationDeg = displayDeg,
                    physicalClockwiseDeg = physical,
                )
                if (corrected == frame.rotation) {
                    delegate.onFrameCaptured(frame)
                } else {
                    delegate.onFrameCaptured(VideoFrame(frame.buffer, corrected, frame.timestampNs))
                }
            }
        }

        capturer.initialize(helper, context, observer)
        capturer.startCapture(WIDTH, HEIGHT, FPS)
        return VideoBundle(
            capturer = capturer,
            helper = helper,
            source = source,
            track = factory.createVideoTrack(VIDEO_TRACK_ID, source),
            orientationListener = orientationListener,
            frontCameraFlag = frontRef,
        )
    }

    /** Le risorse video vivono e muoiono insieme: tenerle unite evita di dimenticarne una. */
    data class VideoBundle(
        val capturer: VideoCapturer,
        val helper: SurfaceTextureHelper,
        val source: VideoSource,
        val track: VideoTrack,
        val orientationListener: OrientationEventListener? = null,
        private val frontCameraFlag: java.util.concurrent.atomic.AtomicBoolean =
            java.util.concurrent.atomic.AtomicBoolean(true),
    ) {
        fun setFrontCamera(isFront: Boolean) {
            frontCameraFlag.set(isFront)
        }

        fun release() {
            runCatching { orientationListener?.disable() }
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
        private const val TAG = "WebRtcFactory"

        const val AUDIO_TRACK_ID = "flectos-audio"
        const val VIDEO_TRACK_ID = "flectos-video"
        const val STREAM_ID = "flectos-stream"

        // 720p a 30fps: il punto in cui la qualità è buona e la banda resta
        // ragionevole anche quando la chiamata passa da un relay a pagamento.
        private const val WIDTH = 1280
        private const val HEIGHT = 720
        private const val FPS = 30

        /**
         * Converte l'angolo fisico grezzo di [OrientationEventListener] (0..359° in senso
         * orario, o -1 se il telefono è piatto) nel cardinale più vicino con isteresi ±30°.
         * Ritorna -1 nelle zone morte intermedie per evitare sfarfallii.
         */
        internal fun snapPhysicalOrientationDeg(orientation: Int): Int {
            if (orientation == OrientationEventListener.ORIENTATION_UNKNOWN || orientation < 0) return -1
            val norm = orientation % 360
            return when {
                norm >= 330 || norm < 30 -> 0
                norm in 60..120 -> 90
                norm in 150..210 -> 180
                norm in 240..300 -> 270
                else -> -1
            }
        }

        /**
         * Corregge `VideoFrame.rotation` emesso da `Camera2Session` di libwebrtc quando
         * l'orientamento fisico del telefono diverge da `Display.getRotation()` (caso tipico:
         * blocco rotazione attivo su Android mentre l'utente gira il telefono in orizzontale).
         *
         * Formula verificata contro `Camera2Session.getFrameOrientation()`:
         * - Frontale: `(sensor + deviceDeg) % 360`
         * - Posteriore: `(sensor + 360 - deviceDeg) % 360`
         * dove `deviceDeg = (360 - physicalClockwiseDeg) % 360` coincide con `Surface.ROTATION_*`.
         */
        internal fun computeVideoRotationCorrection(
            rawRotation: Int,
            isFrontCamera: Boolean,
            displayRotationDeg: Int,
            physicalClockwiseDeg: Int,
        ): Int {
            val wantedDeviceDeg = (360 - (physicalClockwiseDeg % 360)) % 360
            val delta = if (isFrontCamera) {
                (wantedDeviceDeg - displayRotationDeg + 360) % 360
            } else {
                (displayRotationDeg - wantedDeviceDeg + 360) % 360
            }
            return (rawRotation + delta) % 360
        }
    }
}
