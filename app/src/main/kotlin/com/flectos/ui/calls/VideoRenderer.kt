package com.flectos.ui.calls

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Disegna una traccia video WebRTC dentro Compose.
 *
 * Due simmetrie che vanno rispettate, o si perdono risorse native che il
 * garbage collector non recupera:
 *
 * - `init` una volta sola, `release` esattamente una volta. Un renderer
 *   inizializzato due volte lancia; uno mai rilasciato tiene occupata una
 *   superficie GL, e dopo qualche videochiamata l'app smette di mostrare
 *   immagini senza dire perché.
 * - il sink va tolto dalla traccia PRIMA di rilasciare il renderer. Se la
 *   traccia continua a spingere frame verso una superficie distrutta si va in
 *   crash nativo, fuori dalla portata di qualunque try/catch Kotlin.
 *
 * Il contesto EGL deve essere lo STESSO della PeerConnectionFactory, o le
 * tracce non si disegnano affatto: per questo arriva dall'esterno invece di
 * essere creato qui.
 */
@Composable
fun VideoRenderer(
    track: VideoTrack,
    eglContext: EglBase.Context,
    mirror: Boolean,
    modifier: Modifier = Modifier,
    /** Vero per l'anteprima locale in sovrimpressione sopra il video remoto. */
    zOrderMediaOverlay: Boolean = false,
    /** Vero per mostrare l'intero frame senza tagliare/zoomare (es. PC 16:9 su telefono verticale). */
    fit: Boolean = false,
) {
    // Ricorda a quale traccia il renderer è attualmente agganciato. Serve perché
    // `update` gira a ogni ricomposizione, e ri-aggiungere lo stesso sink a ogni
    // giro moltiplicherebbe le consegne di frame sulla stessa superficie.
    val attached = remember { arrayOfNulls<VideoTrack>(1) }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            SurfaceViewRenderer(context).apply {
                init(eglContext, null)
                setScalingType(
                    if (fit) RendererCommon.ScalingType.SCALE_ASPECT_FIT
                    else RendererCommon.ScalingType.SCALE_ASPECT_FILL
                )
                // Lo scaler hardware evita di ridimensionare i frame in software:
                // su un video a 720p è la differenza fra una chiamata fluida e un
                // telefono che scotta.
                setEnableHardwareScaler(true)
                if (zOrderMediaOverlay) setZOrderMediaOverlay(true)
            }
        },
        // L'aggancio si fa QUI e non in un DisposableEffect: la View nasce nella
        // factory, che gira dopo la composizione, quindi un effetto avviato prima
        // troverebbe un renderer che non esiste ancora e il video resterebbe nero.
        update = { view ->
            view.setMirror(mirror)
            if (attached[0] !== track) {
                attached[0]?.removeSink(view)
                track.addSink(view)
                attached[0] = track
            }
        },
        onRelease = { view ->
            attached[0]?.removeSink(view)
            attached[0] = null
            view.release()
        },
    )
}
