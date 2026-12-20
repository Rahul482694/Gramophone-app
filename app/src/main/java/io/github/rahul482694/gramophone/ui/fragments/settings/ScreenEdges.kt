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
package io.github.rahul482694.gramophone.ui.fragments.settings

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Keeps a screen's own scroll view clear of the navigation bar.
 *
 * The app draws edge to edge, so a screen made of a plain scroll view puts its last row under the
 * bar: the settings screens get this from the preference list, and a screen built by hand has to ask
 * for it. The scroll view keeps the bar's height as bottom padding, so the last row can always be
 * scrolled clear of it.
 */
fun View.keepClearOfSystemBars(extraBottomDp: Int = 16) {
    val density = resources.displayMetrics.density
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        view.setPadding(
            view.paddingLeft,
            view.paddingTop,
            view.paddingRight,
            bars.bottom + (extraBottomDp * density).toInt()
        )
        insets
    }
}
