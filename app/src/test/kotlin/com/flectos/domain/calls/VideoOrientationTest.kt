package com.flectos.domain.calls

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoOrientationTest {

    @Test
    fun `auto-rotate acceso non modifica la rotazione gia calcolata da Camera2Session`() {
        for (isFront in listOf(true, false)) {
            // Upright: physical=0 -> display=0
            assertEquals(270, WebRtcFactory.computeVideoRotationCorrection(270, isFront, displayRotationDeg = 0, physicalClockwiseDeg = 0))
            // Landscape top-left: physical=270 -> display=90
            assertEquals(0, WebRtcFactory.computeVideoRotationCorrection(0, isFront, displayRotationDeg = 90, physicalClockwiseDeg = 270))
            // Landscape top-right: physical=90 -> display=270
            assertEquals(180, WebRtcFactory.computeVideoRotationCorrection(180, isFront, displayRotationDeg = 270, physicalClockwiseDeg = 90))
        }
    }

    @Test
    fun `camera frontale con blocco rotazione in portrait produce il frame dritto in landscape`() {
        // Sensore frontale tipico = 270°; con display bloccato a 0° Camera2Session emette 270°.
        // Telefono girato a sinistra (top a sinistra, physical=270°): frame deve uscire a 0° (landscape dritto).
        assertEquals(0, WebRtcFactory.computeVideoRotationCorrection(270, isFrontCamera = true, displayRotationDeg = 0, physicalClockwiseDeg = 270))
        // Telefono girato a destra (top a destra, physical=90°): frame deve uscire a 180°.
        assertEquals(180, WebRtcFactory.computeVideoRotationCorrection(270, isFrontCamera = true, displayRotationDeg = 0, physicalClockwiseDeg = 90))
        // Telefono dritto (physical=0°): resta 270° (portrait).
        assertEquals(270, WebRtcFactory.computeVideoRotationCorrection(270, isFrontCamera = true, displayRotationDeg = 0, physicalClockwiseDeg = 0))
    }

    @Test
    fun `camera posteriore con blocco rotazione in portrait produce il frame dritto in landscape`() {
        // Sensore posteriore tipico = 90°; con display bloccato a 0° Camera2Session emette 90°.
        // Telefono girato a sinistra (physical=270°): frame deve uscire a 0°.
        assertEquals(0, WebRtcFactory.computeVideoRotationCorrection(90, isFrontCamera = false, displayRotationDeg = 0, physicalClockwiseDeg = 270))
        // Telefono girato a destra (physical=90°): frame deve uscire a 180°.
        assertEquals(180, WebRtcFactory.computeVideoRotationCorrection(90, isFrontCamera = false, displayRotationDeg = 0, physicalClockwiseDeg = 90))
        // Telefono dritto (physical=0°): resta 90° (portrait).
        assertEquals(90, WebRtcFactory.computeVideoRotationCorrection(90, isFrontCamera = false, displayRotationDeg = 0, physicalClockwiseDeg = 0))
    }

    @Test
    fun `snapPhysicalOrientationDeg applica isteresi nelle zone morte`() {
        assertEquals(0, WebRtcFactory.snapPhysicalOrientationDeg(5))
        assertEquals(0, WebRtcFactory.snapPhysicalOrientationDeg(350))
        assertEquals(90, WebRtcFactory.snapPhysicalOrientationDeg(85))
        assertEquals(180, WebRtcFactory.snapPhysicalOrientationDeg(180))
        assertEquals(270, WebRtcFactory.snapPhysicalOrientationDeg(275))
        // Zone intermedie (es. 45°) restituiscono -1 per evitare sfarfallii.
        assertEquals(-1, WebRtcFactory.snapPhysicalOrientationDeg(45))
        assertEquals(-1, WebRtcFactory.snapPhysicalOrientationDeg(-1))
    }
}
