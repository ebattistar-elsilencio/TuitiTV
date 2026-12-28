package com.tuiti.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimeShiftTest {
    private val shift = TimeShift(60_000).apply { reset(100_000) }

    @Test fun `retrocede dentro de lo guardado en memoria`() {
        // La ventana del servidor ya no llega tan atrás, pero la memoria sí.
        assertEquals(140_000L, shift.target(150_000, -10_000, 145_000, 170_000))
    }

    @Test fun `no pasa del primer momento visto`() {
        assertEquals(100_000L, shift.target(105_000, -10_000, 103_000, 120_000))
        assertEquals(100_000L, shift.target(100_000, -10_000, 103_000, 120_000))
    }

    @Test fun `la memoria guarda solo el ultimo minuto`() {
        assertEquals(240_000L, shift.target(300_000, -90_000, 290_000, 310_000))
    }

    @Test fun `usa la ventana del servidor si llega mas atras`() {
        assertEquals(90_000L, shift.target(100_000, -10_000, 0, 120_000))
        assertEquals(5_000L, shift.target(10_000, -10_000, 0, 120_000))
    }

    @Test fun `al alcanzar el vivo vuelve al vivo`() {
        assertEquals(110_000L, shift.target(100_000, 10_000, 0, 120_000))
        assertNull(shift.target(115_000, 10_000, 0, 120_000))
    }
}
