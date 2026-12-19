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

/**
 * A headphone correction curve in the form AutoEQ publishes it.
 *
 * The text is a preamp line and up to ten filters, which is what every profile in that collection
 * looks like:
 *
 *     Preamp: -6.1 dB
 *     Filter 1: ON LSC Fc 105 Hz Gain 6.4 dB Q 0.70
 *     Filter 2: ON PK Fc 8800 Hz Gain 5.1 dB Q 1.42
 *
 * `LSC` is a low shelf, `PK` a peaking filter, `HSC` a high shelf. The numbers are read from the
 * file rather than remembered, because a profile that is a few hertz or a few tenths of a dB off is
 * a correction that does not match the headphone it names.
 */
data class ParametricEq(
    val preampDb: Float,
    val filters: List<Filter>
) {

    /** One biquad of the correction. */
    data class Filter(
        val type: Type,
        val frequencyHz: Float,
        val gainDb: Float,
        val q: Float
    )

    enum class Type {
        LOW_SHELF, PEAKING, HIGH_SHELF;

        companion object {
            /** AutoEQ writes LSC, PK and HSC; anything else is a filter this build cannot apply. */
            fun of(token: String): Type? = when (token.uppercase()) {
                "LSC", "LS", "LOWSHELF" -> LOW_SHELF
                "PK", "PEAK", "PEAKING" -> PEAKING
                "HSC", "HS", "HIGHSHELF" -> HIGH_SHELF
                else -> null
            }
        }
    }

    companion object {

        private val PREAMP = Regex("""^\s*Preamp\s*:\s*(-?[\d.]+)\s*dB""", RegexOption.IGNORE_CASE)
        private val FILTER = Regex(
            """^\s*Filter\s+\d+\s*:\s*(ON|OFF)\s+([A-Za-z]+)\s+Fc\s+([\d.]+)\s*Hz""" +
                    """\s+Gain\s+(-?[\d.]+)\s*dB\s+Q\s+([\d.]+)""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Reads one profile. A filter switched off in the file is left out, and a line this build
         * cannot read is skipped rather than guessed at, so a profile with a filter type that does
         * not exist here still applies the filters it can.
         */
        fun parse(text: String): ParametricEq? {
            var preamp = 0f
            var sawPreamp = false
            val filters = mutableListOf<Filter>()
            for (line in text.lineSequence()) {
                PREAMP.find(line)?.let {
                    preamp = it.groupValues[1].toFloatOrNull() ?: return@let
                    sawPreamp = true
                    return@let
                }
                val match = FILTER.find(line) ?: continue
                if (!match.groupValues[1].equals("ON", true)) continue
                val type = Type.of(match.groupValues[2]) ?: continue
                val frequency = match.groupValues[3].toFloatOrNull() ?: continue
                val gain = match.groupValues[4].toFloatOrNull() ?: continue
                val q = match.groupValues[5].toFloatOrNull() ?: continue
                if (frequency <= 0f || q <= 0f) continue
                filters += Filter(type, frequency, gain, q)
            }
            if (!sawPreamp && filters.isEmpty()) return null
            return ParametricEq(preamp, filters)
        }
    }
}
