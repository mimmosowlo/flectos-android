package com.flectos.domain.crypto

import org.bouncycastle.asn1.x9.ECNamedCurveTable
import org.bouncycastle.crypto.params.ECDomainParameters

/** Parametri della curva secp256k1 condivisi nell'app. */
object NostrCurveParams {
    private val spec = ECNamedCurveTable.getByName("secp256k1")
    val DOMAIN = ECDomainParameters(spec.curve, spec.g, spec.n, spec.h)
}
