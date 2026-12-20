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

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.utils.scrobble.ListenBrainzClient
import io.github.rahul482694.gramophone.logic.utils.scrobble.ListenBrainzStore
import io.github.rahul482694.gramophone.logic.utils.scrobble.TokenCheck
import io.github.rahul482694.gramophone.ui.fragments.BaseSettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ScrobblingActivity : BaseSettingsActivity(
    R.string.settings_scrobbling,
    { ScrobblingFragment() }
)

/**
 * Connecting the app to ListenBrainz, with the person's own token.
 *
 * The app asks for nothing it can hand out: ListenBrainz gives every account a token on its own
 * settings page, and that token is what the listens are sent with. The token is checked the moment
 * it is pasted, so the screen can say whose account it is before any listen leaves the phone, and a
 * wrong token is refused here instead of quietly failing later.
 *
 * Last.fm is named on this screen on purpose: it now asks for a paid Pro subscription before it
 * will issue an API key, so this app does not connect to it, and ListenBrainz does not pass listens
 * on to it. Saying so is kinder than a switch that cannot work.
 */
class ScrobblingFragment : Fragment() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var store: ListenBrainzStore

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_scrobbling, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.keepClearOfSystemBars()
        store = ListenBrainzStore(requireContext())
        val status = view.findViewById<TextView>(R.id.scrobble_status)
        val field = view.findViewById<TextInputEditText>(R.id.scrobble_token)
        val connect = view.findViewById<MaterialButton>(R.id.scrobble_connect)
        val disconnect = view.findViewById<MaterialButton>(R.id.scrobble_disconnect)
        val result = view.findViewById<TextView>(R.id.scrobble_result)

        fun showConnected(name: String?) {
            if (name == null) {
                status.text = getString(R.string.scrobble_not_connected)
                disconnect.visibility = View.GONE
            } else {
                status.text = getString(R.string.scrobble_connected_as, name)
                disconnect.visibility = View.VISIBLE
                field.setText("")
            }
        }

        showConnected(store.userName)
        field.setText(store.token ?: "")

        connect.setOnClickListener {
            val token = field.text?.toString()?.trim().orEmpty()
            if (token.isEmpty()) {
                result.text = getString(R.string.scrobble_need_token)
                return@setOnClickListener
            }
            result.text = getString(R.string.scrobble_checking)
            connect.isEnabled = false
            scope.launch {
                val check = withContext(Dispatchers.IO) { ListenBrainzClient(token).checkToken() }
                connect.isEnabled = true
                when (check) {
                    is TokenCheck.Valid -> {
                        store.token = token
                        store.userName = check.userName
                        store.enabled = true
                        result.text = getString(R.string.scrobble_connected_as, check.userName)
                        showConnected(check.userName)
                    }

                    TokenCheck.Invalid -> {
                        result.text = getString(R.string.scrobble_bad_token)
                    }

                    is TokenCheck.Failed -> {
                        result.text = getString(R.string.scrobble_check_failed, check.reason)
                    }
                }
            }
        }

        disconnect.setOnClickListener {
            store.forget()
            result.text = getString(R.string.scrobble_disconnected)
            showConnected(null)
        }
    }

    override fun onDestroyView() {
        scope.cancel()
        super.onDestroyView()
    }
}
