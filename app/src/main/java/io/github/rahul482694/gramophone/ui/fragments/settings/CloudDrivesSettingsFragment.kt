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

import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.GramophoneApplication
import io.github.rahul482694.gramophone.logic.dpToPx
import io.github.rahul482694.gramophone.logic.utils.cloud.CloudAccounts
import io.github.rahul482694.gramophone.logic.utils.cloud.CloudDriveFormat
import io.github.rahul482694.gramophone.logic.utils.cloud.CloudProvider
import io.github.rahul482694.gramophone.logic.utils.cloud.DriveAccount
import io.github.rahul482694.gramophone.BuildConfig
import io.github.rahul482694.gramophone.logic.utils.cloud.DriveSignIn
import io.github.rahul482694.gramophone.logic.utils.cloud.DriveSession
import io.github.rahul482694.gramophone.logic.utils.cloud.MegaClient
import io.github.rahul482694.gramophone.logic.utils.cloud.MegaProblem
import io.github.rahul482694.gramophone.logic.utils.cloud.MegaShare
import io.github.rahul482694.gramophone.logic.utils.cloud.MegaLink
import io.github.rahul482694.gramophone.logic.utils.cloud.DriveTokenExpired
import io.github.rahul482694.gramophone.logic.utils.cloud.GoFileClient
import io.github.rahul482694.gramophone.logic.utils.cloud.GoogleDriveClient
import io.github.rahul482694.gramophone.logic.utils.cloud.GoFilePremiumRequired
import io.github.rahul482694.gramophone.logic.utils.cloud.PixeldrainClient
import io.github.rahul482694.gramophone.logic.utils.cloud.SafDrive
import io.github.rahul482694.gramophone.ui.fragments.BasePreferenceFragment
import io.github.rahul482694.gramophone.ui.fragments.BaseSettingsActivity

class CloudDrivesSettingsActivity : BaseSettingsActivity(
    R.string.settings_cloud_drives,
    { CloudDrivesSettingsFragment() }
)

/**
 * The drives, as a list of accounts he owns rather than one fixed slot per provider.
 *
 * Every account has its own name, its own credentials and its own row here, and they all feed the
 * same song list. Adding one asks for the provider first, then for a name and the provider's own
 * credentials; the credential fields are masked and can be shown with the eye in the field. There is
 * no browse entry any more: the music is in the library, so there is nothing to browse.
 */
class CloudDrivesSettingsFragment : BasePreferenceFragment() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /** Google's consent page, when it has to be shown, comes back through this. */
    private val driveSignInLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode != android.app.Activity.RESULT_OK || data == null) {
            showDriveSignInFailed()
            return@registerForActivityResult
        }
        // Google hands the answer back through the same client that asked for it.
        val authorization = com.google.android.gms.auth.api.identity.Identity
            .getAuthorizationClient(requireContext())
            .getAuthorizationResultFromIntent(data)
        finishDriveSignIn(authorization.accessToken, DriveSignIn.grantedDriveScope(authorization))
    }
    /** Android's own folder picker: the grant that comes back is the account. */
    private val folderPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) finishFolderPick(uri)
    }

    /** Set when Google answered that the token can only be renewed by him looking at its page. */
    @Volatile
    private var needsReconnect = false

    private lateinit var accounts: CloudAccounts

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        accounts = CloudAccounts(PreferenceManager.getDefaultSharedPreferences(requireContext()))
        buildScreen()
    }

    override fun onResume() {
        super.onResume()
        buildScreen()
    }

    /** The whole screen is built from the accounts, so adding or removing one just rebuilds it. */
    private fun buildScreen() {
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        val add = Preference(requireContext()).apply {
            key = "cloud_add_account"
            title = getString(R.string.settings_cloud_add_account)
            summary = getString(R.string.settings_cloud_add_account_summary)
            icon = ContextCompat.getDrawable(requireContext(), R.drawable.outline_add_24)
            setOnPreferenceClickListener {
                chooseProvider()
                true
            }
        }
        screen.addPreference(add)

        // A Mega account (email and password) cannot sign in yet: Mega refuses the sign-in request.
        // The screen does not offer a form that cannot work, so a Mega account that was saved before
        // is not shown either. Mega appears as its share-link option only.
        val all = accounts.all().filter { it.provider != CloudProvider.MEGA }
        if (all.isEmpty()) {
            val empty = Preference(requireContext()).apply {
                key = "cloud_no_accounts"
                title = getString(R.string.settings_cloud_no_accounts)
                isSelectable = false
            }
            screen.addPreference(empty)
        }
        for (account in all) {
            val category = PreferenceCategory(requireContext()).apply { title = account.label }
            screen.addPreference(category)
            category.addPreference(namePreference(account))
            for ((field, titleRes) in credentialFields(account.provider)) {
                category.addPreference(credentialPreference(account, field, getString(titleRes)))
            }
            if (account.provider == CloudProvider.DRIVE_FOLDER) {
                category.addPreference(limitsPreference(account))
            }
            category.addPreference(statusPreference(account))
            category.addPreference(removePreference(account))
        }
        preferenceScreen = screen
    }

    /** Which fields a provider's account carries, in the order they are shown. */
    private fun credentialFields(provider: CloudProvider): List<Pair<String, Int>> = when (provider) {
        CloudProvider.PIXELDRAIN -> listOf(
            DriveAccount.KEY_API_KEY to R.string.settings_pixeldrain_key
        )
        CloudProvider.GOFILE -> listOf(
            DriveAccount.KEY_ACCOUNT_ID to R.string.settings_gofile_account_id,
            DriveAccount.KEY_TOKEN to R.string.settings_gofile_token
        )
        // A Drive account has no key to type: it is a Google account, signed in with Google's own
        // sign-in, and the tokens that produces are what the account keeps.
        CloudProvider.GOOGLE_DRIVE -> emptyList()
        // A picked folder has nothing to type either: the grant is the credential.
        CloudProvider.DRIVE_FOLDER -> emptyList()
        CloudProvider.MEGA -> listOf(
            DriveAccount.KEY_EMAIL to R.string.settings_mega_email,
            DriveAccount.KEY_PASSWORD to R.string.settings_mega_password
        )
        // A share link needs nothing but itself: the key travels in the link.
        CloudProvider.MEGA_LINK -> listOf(
            DriveAccount.KEY_LINK to R.string.settings_mega_link
        )
    }

    private fun providerName(provider: CloudProvider): String = when (provider) {
        CloudProvider.PIXELDRAIN -> "Pixeldrain"
        CloudProvider.GOFILE -> "GoFile"
        CloudProvider.GOOGLE_DRIVE -> "Google Drive"
        CloudProvider.DRIVE_FOLDER -> "Google Drive folder"
        CloudProvider.MEGA -> "Mega"
        CloudProvider.MEGA_LINK -> "Mega link"
    }

    private fun chooseProvider() {
        val providers = CloudProvider.entries.filter { it != CloudProvider.MEGA }
        val names = providers.map { providerName(it) }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.settings_cloud_choose_provider)
            .setItems(names) { _, which -> askForAccount(providers[which]) }
            .show()
    }

    /** The name and the credentials, in one dialog, with the credentials masked but revealable. */
    private fun askForAccount(provider: CloudProvider) {
        // A Drive account has nothing to type: it is a Google account, and Google's own page is where
        // he says yes. The tokens that come back are what the account keeps.
        if (provider == CloudProvider.GOOGLE_DRIVE) {
            signInToDrive()
            return
        }
        // A picked folder is added by picking it, not by typing anything into a form.
        if (provider == CloudProvider.DRIVE_FOLDER) {
            folderPicker.launch(null)
            return
        }
        val context = requireContext()
        val padding = 24.dpToPx(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, 0)
        }

        val nameLayout = TextInputLayout(context).apply {
            hint = getString(R.string.settings_cloud_account_name)
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        val nameField = TextInputEditText(nameLayout.context).apply {
            setText(providerName(provider))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        nameLayout.addView(nameField)
        container.addView(
            nameLayout,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val fields = LinkedHashMap<String, EditText>()
        for ((field, titleRes) in credentialFields(provider)) {
            val layout = TextInputLayout(context).apply {
                hint = getString(titleRes)
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            }
            val input = TextInputEditText(layout.context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            layout.addView(input)
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            params.topMargin = 12.dpToPx(context)
            container.addView(layout, params)
            fields[field] = input
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings_cloud_add_account)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val credentials = LinkedHashMap<String, String>()
                for ((field, input) in fields) {
                    val value = input.text?.toString()?.trim().orEmpty()
                    if (value.isNotEmpty()) credentials[field] = value
                }
                val account = accounts.add(
                    provider = provider,
                    label = nameField.text?.toString()?.trim().orEmpty(),
                    credentials = credentials
                )
                buildScreen()
                check(account.id)
                refreshLibrary()
            }
            .show()
    }

    /**
     * Asks Google for permission to read the account's Drive, through Google's own sign-in.
     *
     * The first time he will see Google's account picker and consent page; after that the same call
     * answers without showing anything, which is also how an expired token is renewed.
     */
    private fun signInToDrive() {
        val context = requireContext()
        val progress = android.app.ProgressDialog(context).apply {
            setMessage(getString(R.string.settings_cloud_drive_signing_in))
            setCancelable(false)
            show()
        }
        DriveSignIn.authorize(context)
            .addOnSuccessListener { result ->
                progress.dismiss()
                if (result.hasResolution()) {
                    result.pendingIntent?.let { pending ->
                        try {
                            driveSignInLauncher.launch(
                                androidx.activity.result.IntentSenderRequest.Builder(pending.intentSender).build()
                            )
                        } catch (e: Exception) {
                            android.util.Log.w("DriveSignIn", "could not open Google's page", e)
                            showDriveSignInFailed()
                        }
                    } ?: showDriveSignInFailed()
                } else {
                    finishDriveSignIn(result.accessToken, DriveSignIn.grantedDriveScope(result))
                }
            }
            .addOnFailureListener { e ->
                progress.dismiss()
                android.util.Log.w("DriveSignIn", "Google did not answer", e)
                showDriveSignInFailed()
            }
    }

    /** Google's page came back: keep the token, or say it did not work. */
    private fun finishDriveSignIn(accessToken: String?, driveGranted: Boolean) {
        if (accessToken.isNullOrEmpty() || !driveGranted) {
            showDriveSignInFailed()
            return
        }
        val credentials = LinkedHashMap<String, String>()
        credentials[DriveAccount.KEY_ACCESS_TOKEN] = accessToken
        val account = accounts.add(
            provider = CloudProvider.GOOGLE_DRIVE,
            label = providerName(CloudProvider.GOOGLE_DRIVE),
            credentials = credentials
        )
        buildScreen()
        check(account.id)
        refreshLibrary()
    }

    /**
     * A folder came back from Android's picker: keep the grant, and make the folder an account.
     *
     * The grant is what makes this durable: taken here, it survives restarts and app updates until
     * he revokes it, so this account needs no token and cannot expire.
     */
    private fun finishFolderPick(uri: android.net.Uri) {
        val context = requireContext()
        if (!SafDrive.takePermission(context, uri)) {
            android.widget.Toast.makeText(
                context,
                getString(R.string.settings_cloud_folder_no_permission),
                android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        val name = SafDrive.folderName(context, uri)
            .ifEmpty { providerName(CloudProvider.DRIVE_FOLDER) }
        val credentials = LinkedHashMap<String, String>()
        credentials[DriveAccount.KEY_TREE_URI] = uri.toString()
        val account = accounts.add(
            provider = CloudProvider.DRIVE_FOLDER,
            label = name,
            credentials = credentials
        )
        buildScreen()
        check(account.id)
        refreshLibrary()
    }

    private fun showDriveSignInFailed() {
        android.widget.Toast.makeText(
            requireContext(),
            getString(R.string.settings_cloud_drive_sign_in_failed),
            android.widget.Toast.LENGTH_LONG
        ).show()
    }

    private fun namePreference(account: DriveAccount): EditTextPreference =
        EditTextPreference(requireContext()).apply {
            key = "cloud_name_${account.id}"
            title = getString(R.string.settings_cloud_account_name)
            summary = account.label
            setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT }
            setOnPreferenceChangeListener { _, newValue ->
                val name = newValue?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    false
                } else {
                    accounts.update(account.id, label = name)
                    buildScreen()
                    true
                }
            }
        }

    private fun credentialPreference(
        account: DriveAccount,
        field: String,
        title: String
    ): EditTextPreference = EditTextPreference(requireContext()).apply {
        key = "cloud_${account.id}_$field"
        this.title = title
        summary = if (account.credentials[field].isNullOrEmpty()) {
            getString(R.string.settings_cloud_not_set)
        } else {
            getString(R.string.settings_cloud_set)
        }
        setOnBindEditTextListener {
            it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        setOnPreferenceChangeListener { _, newValue ->
            val value = newValue?.toString()?.trim().orEmpty()
            val credentials = LinkedHashMap(account.credentials)
            if (value.isEmpty()) credentials.remove(field) else credentials[field] = value
            accounts.update(account.id, credentials = credentials)
            buildScreen()
            check(account.id)
            true
        }
    }

    private fun statusPreference(account: DriveAccount): Preference =
        Preference(requireContext()).apply {
            key = "cloud_status_${account.id}"
            title = getString(R.string.settings_cloud_check)
            summary = account.describe()
            setOnPreferenceClickListener {
                check(account.id)
                true
            }
        }

    /**
     * What a picked folder cannot do, said on the row itself.
     *
     * It is a different way in from the signed-in account, and the difference is not a detail: the
     * songs play through the Drive app's own file provider, so a seek on a long track is at the
     * provider's mercy, and there is no search or quota figure at all.
     */
    private fun limitsPreference(account: DriveAccount): Preference =
        Preference(requireContext()).apply {
            key = "cloud_limits_${account.id}"
            title = getString(R.string.settings_cloud_folder_limits_title)
            summary = getString(R.string.settings_cloud_folder_limits)
            isSelectable = false
        }

    private fun removePreference(account: DriveAccount): Preference =
        Preference(requireContext()).apply {
            key = "cloud_remove_${account.id}"
            title = getString(R.string.settings_cloud_remove)
            summary = getString(R.string.settings_cloud_remove_summary)
            icon = ContextCompat.getDrawable(requireContext(), R.drawable.outline_close_24)
            setOnPreferenceClickListener {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.settings_cloud_remove)
                    .setMessage(getString(R.string.settings_cloud_remove_question, account.label))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.settings_cloud_remove) { _, _ ->
                        accounts.remove(account.id)
                        buildScreen()
                        refreshLibrary()
                    }
                    .show()
                true
            }
        }

    /** Asks the provider who this account belongs to, off the main thread, and says so. */
    private fun check(accountId: String) {
        val account = accounts.all().firstOrNull { it.id == accountId } ?: return
        val preference = findPreference<Preference>("cloud_status_$accountId") ?: return
        preference.summary = getString(R.string.settings_cloud_checking)
        val context = requireContext().applicationContext
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    when (account.provider) {
                        CloudProvider.PIXELDRAIN -> {
                            val key = account.apiKey.orEmpty()
                            if (key.isEmpty()) {
                                getString(R.string.settings_pixeldrain_no_key)
                            } else {
                                val result = PixeldrainClient(key).account()
                                if (result == null) {
                                    getString(R.string.settings_pixeldrain_bad_key)
                                } else {
                                    getString(
                                        R.string.settings_pixeldrain_account_summary,
                                        result.username,
                                        result.plan,
                                        result.fileCount,
                                        CloudDriveFormat.readable(result.storageUsed)
                                    )
                                }
                            }
                        }
                        CloudProvider.GOOGLE_DRIVE -> {
                            val token = account.accessToken.orEmpty()
                            if (token.isEmpty()) {
                                getString(R.string.settings_cloud_drive_not_signed_in)
                            } else {
                                // Google's token lasts about an hour. Asking again here is the same
                                // call that signed in, and it answers silently once he has agreed,
                                // so the row keeps telling the truth instead of going stale.
                                val count = try {
                                    GoogleDriveClient(token).audioFiles().size
                                } catch (expired: DriveTokenExpired) {
                                    when (val renewal = DriveSession.renew(context, account.id)) {
                                        is DriveSession.Renewal.Ok ->
                                            GoogleDriveClient(renewal.credential.secret)
                                                .audioFiles().size
                                        DriveSession.Renewal.NeedsReconnect -> {
                                            needsReconnect = true
                                            -2
                                        }
                                        DriveSession.Renewal.Failed -> -1
                                    }
                                }
                                when {
                                    // Google will hand over a token only after he has looked at
                                    // its page, so the row offers that one tap instead of saying
                                    // the account is signed out.
                                    count == -2 -> getString(R.string.settings_cloud_drive_reconnect)
                                    count < 0 -> getString(R.string.settings_cloud_drive_token_expired)
                                    else -> getString(R.string.settings_cloud_drive_summary, count)
                                }
                            }
                        }
                        CloudProvider.MEGA_LINK -> {
                            val parsed = MegaShare.parse(account.link.orEmpty())
                            if (parsed == null) {
                                when (MegaShare.problem(account.link.orEmpty())) {
                                    MegaProblem.NO_KEY -> getString(R.string.settings_mega_link_no_key)
                                    MegaProblem.BAD_KEY -> getString(R.string.settings_mega_link_bad_key)
                                    else -> getString(R.string.settings_mega_link_bad)
                                }
                            } else {
                                try {
                                    val files = when (parsed.kind) {
                                        MegaLink.Kind.FILE -> listOf(MegaShare.fileEntry(parsed))
                                        MegaLink.Kind.FOLDER -> MegaShare.folderEntries(parsed)
                                    }
                                    getString(
                                        R.string.settings_cloud_drive_summary,
                                        files.count { !it.isFolder && PixeldrainClient.isAudio(it.name, "") }
                                    )
                                } catch (e: Exception) {
                                    e.message ?: e.javaClass.simpleName
                                }
                            }
                        }
                        CloudProvider.MEGA -> {
                            val email = account.email.orEmpty()
                            val password = account.password.orEmpty()
                            if (email.isEmpty() || password.isEmpty()) {
                                getString(R.string.settings_gofile_no_credentials)
                            } else {
                                try {
                                    val count = MegaClient(email, password).audioFiles().size
                                    getString(R.string.settings_cloud_drive_summary, count)
                                } catch (e: Exception) {
                                    e.message ?: e.javaClass.simpleName
                                }
                            }
                        }
                        CloudProvider.DRIVE_FOLDER -> {
                            val tree = account.treeUri.orEmpty()
                            if (tree.isEmpty()) {
                                getString(R.string.settings_cloud_folder_not_picked)
                            } else {
                                val uri = android.net.Uri.parse(tree)
                                if (!SafDrive.hasPermission(context, uri)) {
                                    getString(R.string.settings_cloud_folder_gone)
                                } else {
                                    val count = SafDrive.audioFiles(context, uri).size
                                    getString(R.string.settings_cloud_folder_summary, count)
                                }
                            }
                        }
                        CloudProvider.GOFILE -> {
                            val id = account.accountId.orEmpty()
                            val token = account.token.orEmpty()
                            if (id.isEmpty() || token.isEmpty()) {
                                getString(R.string.settings_gofile_no_credentials)
                            } else {
                                val client = GoFileClient(id, token)
                                val result = client.account()
                                if (result == null) {
                                    getString(R.string.settings_gofile_bad_credentials)
                                } else {
                                    try {
                                        getString(
                                            R.string.settings_gofile_account_summary,
                                            result.tier.ifEmpty { "?" },
                                            client.files(result).size
                                        )
                                    } catch (premium: GoFilePremiumRequired) {
                                        getString(R.string.settings_gofile_premium_required)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    getString(
                        R.string.settings_gofile_unreachable,
                        e.message ?: e.javaClass.simpleName
                    )
                }
            }
            findPreference<Preference>("cloud_status_$accountId")?.let { row ->
                row.summary = text
                if (needsReconnect) {
                    needsReconnect = false
                    row.setOnPreferenceClickListener {
                        signInToDrive()
                        true
                    }
                }
            }
        }
    }

    /** The library reads the drives itself, so tell it an account changed. */
    private fun refreshLibrary() {
        (requireActivity().application as? GramophoneApplication)?.refreshCloudSongs()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) = Unit

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
