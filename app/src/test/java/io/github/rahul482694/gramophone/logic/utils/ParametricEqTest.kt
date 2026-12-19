/*
 *     Copyright (C) 2026 Rahul Bishnoi
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.rahul482694.gramophone.logic.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixture is a real published profile, copied from AutoEQ's results for the Sennheiser HD 650,
 * so the parser is checked against what the collection actually contains rather than against what
 * this build hopes it contains.
 */
class ParametricEqTest {

    private val hd650 = """
        Preamp: -6.1 dB
        Filter 1: ON LSC Fc 105 Hz Gain 6.4 dB Q 0.70
        Filter 2: ON PK Fc 8800 Hz Gain 5.1 dB Q 1.42
        Filter 3: ON PK Fc 118 Hz Gain -3.1 dB Q 0.50
        Filter 4: ON PK Fc 37 Hz Gain 0.7 dB Q 3.96
        Filter 5: ON PK Fc 3169 Hz Gain -1.7 dB Q 3.89
        Filter 6: ON HSC Fc 10000 Hz Gain -2.1 dB Q 0.70
        Filter 7: ON PK Fc 1227 Hz Gain -1.2 dB Q 2.53
        Filter 8: ON PK Fc 2055 Hz Gain 1.2 dB Q 3.23
        Filter 9: ON PK Fc 587 Hz Gain 0.4 dB Q 1.19
        Filter 10: ON PK Fc 5332 Hz Gain -1.1 dB Q 5.75
    """.trimIndent()

    @Test
    fun aPublishedProfileReadsBackExactly() {
        val eq = ParametricEq.parse(hd650)
        assertNotNull(eq)
        eq!!
        assertEquals(-6.1f, eq.preampDb, 0.001f)
        assertEquals(10, eq.filters.size)
        assertEquals(ParametricEq.Type.LOW_SHELF, eq.filters[0].type)
        assertEquals(105f, eq.filters[0].frequencyHz, 0.001f)
        assertEquals(6.4f, eq.filters[0].gainDb, 0.001f)
        assertEquals(0.70f, eq.filters[0].q, 0.001f)
        assertEquals(ParametricEq.Type.HIGH_SHELF, eq.filters[5].type)
        assertEquals(10000f, eq.filters[5].frequencyHz, 0.001f)
        assertEquals(-2.1f, eq.filters[5].gainDb, 0.001f)
        assertEquals(-1.1f, eq.filters[9].gainDb, 0.001f)
        assertTrue(eq.filters.all { it.type == ParametricEq.Type.PEAKING || it.q > 0f })
    }

    @Test
    fun aFilterSwitchedOffIsNotApplied() {
        val text = """
            Preamp: -3.0 dB
            Filter 1: OFF PK Fc 1000 Hz Gain 5.0 dB Q 1.00
            Filter 2: ON PK Fc 2000 Hz Gain -4.0 dB Q 2.00
        """.trimIndent()
        val eq = ParametricEq.parse(text)!!
        assertEquals(1, eq.filters.size)
        assertEquals(2000f, eq.filters[0].frequencyHz, 0.001f)
    }

    @Test
    fun aFilterTypeThisBuildCannotApplyIsSkipped() {
        val text = """
            Preamp: 0.0 dB
            Filter 1: ON LPQ Fc 100 Hz Gain 0.0 dB Q 0.70
            Filter 2: ON PK Fc 3000 Hz Gain 2.0 dB Q 1.00
        """.trimIndent()
        val eq = ParametricEq.parse(text)!!
        assertEquals(1, eq.filters.size)
        assertEquals(ParametricEq.Type.PEAKING, eq.filters[0].type)
    }

    @Test
    fun textWithNoProfileInItIsNotAProfile() {
        assertNull(ParametricEq.parse("nothing here"))
        assertNull(ParametricEq.parse(""))
    }
}
