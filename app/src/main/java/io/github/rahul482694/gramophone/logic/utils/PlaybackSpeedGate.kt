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
 * Whether a player is allowed to run at a speed other than 1.0.
 *
 * The audio chain this app builds answers every speed request with "normal speed", which is why a
 * song has always played at its own tempo no matter what the player asked for. Matching the tempo
 * of two songs during a mix is the one case where the speed has to be honoured, so the chain asks
 * this before it throws the request away.
 */
object PlaybackSpeedGate {
    @Volatile
    var enabled: Boolean = false
}
