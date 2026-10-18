package com.flectos.data.remote

import com.flectos.domain.model.NostrEvent

/** Ogni copia di un gruppo Tipo A ha il proprio destinatario e il suo percorso DM. */
internal fun routeGroupGiftWraps(wraps: List<NostrEvent>, deliver: (NostrEvent, String) -> Unit) {
    wraps.forEach { wrap ->
        val recipient = requireNotNull(wrap.tags.firstOrNull { it.firstOrNull() == "p" }?.getOrNull(1))
        deliver(wrap, recipient)
    }
}
