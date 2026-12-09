package app.keyra.passkeys

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.credentials.*
import androidx.credentials.exceptions.*
import androidx.credentials.provider.PendingIntentHandler
import androidx.lifecycle.lifecycleScope
import app.keyra.*
import app.keyra.R
import app.keyra.databinding.ActivityMainBinding
import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import app.keemobile.kotpass.database.getEntry
import kotlinx.coroutines.*
import org.json.JSONObject
import java.security.SecureRandom
import app.keyra.passkeys.PasskeyDiagnostics.Stage
import app.keyra.passkeys.PasskeyDiagnostics.Operation

@RequiresApi(34)
class PasskeyProviderActivity : AppCompatActivity() {
    private val repo get() = (application as KeyraApp).repository
    private var selection: PasskeySelections.Selection? = null
    private var biometric: BiometricPrompt? = null
    private var password: EditText? = null
    private var completed = false
    private var running = false
    private var hadUnlockedVault = false
    private var creating = false
    private var attempt: Job? = null
    private var requestLabel = ""
    private var target: PasskeyEntryTarget? = null
    private var editorDraft: EntryDraft? = null
    private var userVerified = false
    private var autoQuick = false
    private var authenticating = false
    private var creationNeedsVerification = true
    private var verificationAction: (() -> Unit)? = null
    private var showingProgress = false
    private val diagnostic = PasskeyDiagnostics { event ->
        PasskeyJournal.log(repo.store, event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.trackUserActivity(repo::userInteraction)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setResult(RESULT_CANCELED)
        creating = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) != null
        if (creating) showProgress()
        diagnostic.start(if (creating) Operation.CREATE else Operation.GET)
        diagnostic.number("API", android.os.Build.VERSION.SDK_INT)
        selection = PasskeySelections.take(intent.getStringExtra("selection"))
        if (selection == null) { fail(reason = "SELECTION_EXPIRED"); return }
        if (!creating && selection?.begin == null && PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) == null) { fail(reason = "INVALID_REQUEST"); return }
        if (!creating) PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)?.let { PasskeyEditorRequests.cancel(repo, it.callingAppInfo.packageName) }
        hadUnlockedVault = repo.database.value != null
        lifecycleScope.launch {
            repo.database.collect { db ->
                if (db != null) hadUnlockedVault = true
                else if (hadUnlockedVault && !completed) { fail(reason = "LOCKED"); attempt?.cancel(); biometric?.cancelAuthentication() }
            }
        }
        if (repo.database.value == null) unlockForm() else ready()
    }
    override fun onStart() { super.onStart(); repo.activityStarted(this) }
    override fun onPostResume() { super.onPostResume(); if (autoQuick) { autoQuick = false; quickUnlock() } }
    override fun onStop() {
        super.onStop()
        password?.text?.clear()
        if (running && !completed) { fail(reason = "STOPPED"); attempt?.cancel() }
        biometric?.cancelAuthentication()
        repo.activityStopped(this, isChangingConfigurations)
    }
    override fun onDestroy() { verificationAction = null; target = null; editorDraft = null; password?.text?.clear(); biometric?.cancelAuthentication(); super.onDestroy() }

    private fun form(caption: Int, details: String = ""): LinearLayout {
        showingProgress = false
        val binding = ActivityMainBinding.inflate(layoutInflater)
        binding.root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        binding.root.isSaveFromParentEnabled = false
        EntrySearchView.applyWindowInsets(binding.root)
        binding.navigateBack.visibility = View.VISIBLE
        binding.navigateBack.setOnClickListener { finish() }
        val body = vaultAuthBody(caption)
        if (details.isNotBlank()) {
            body.addView(TextView(this).apply {
                text = details
                gravity = android.view.Gravity.CENTER
                setTextColor(getColor(R.color.settings_secondary))
            })
        }
        binding.content.addVaultAuthBody(body)
        setContentView(binding.root)
        return body
    }

    private fun authenticationForm(caption: Int, details: String = "", authenticate: () -> Unit) {
        form(caption, details).apply {
            addVaultAction(getString(caption)).setOnClickListener { authenticate() }
            addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.passkey_use_password)
                isAllCaps = false
                setTextColor(getColor(R.color.settings_text))
                setOnClickListener { passwordUnlockForm() }
            })
        }
    }

    private fun showProgress() {
        if (showingProgress) return
        showingProgress = true
        val body = FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.settings_background))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false; isSaveFromParentEnabled = false
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            contentDescription = getString(R.string.passkey_create)
        }
        val width = (160 * resources.displayMetrics.density).toInt()
        body.addView(progress, FrameLayout.LayoutParams(width, -2, android.view.Gravity.CENTER))
        setContentView(body)
    }
    private fun unlockForm() {
        diagnostic.stage(Stage.UNLOCK)
        if (repo.secrets.has("quick") && BiometricManager.from(this).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS) {
            authenticationForm(R.string.passkey_unlock, authenticate = ::quickUnlock)
            autoQuick = true
        } else passwordUnlockForm()
    }
    private fun quickUnlock() {
        if (running || authenticating || completed || repo.database.value != null) return
        val cipher = runCatching { repo.secrets.decryptCipher("quick", true) }.getOrElse { passwordUnlockForm(); return }
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                authenticating = false
                diagnostic.number("AUTH_ERROR", errorCode)
                // Keep the explicit password fallback available after cancellation or sensor failure.
            }
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authenticating = false
                val authorized = result.cryptoObject?.cipher ?: return
                if (running || completed) return
                running = true
                attempt = lifecycleScope.launch {
                    try {
                        val bytes = repo.secrets.read("quick", authorized)
                        withContext(Dispatchers.IO) { repo.quickUnlock(bytes) }
                        if (repo.database.value != null) { running = false; userVerified = true; ready() } else passwordUnlockForm()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { diagnostic.failure(error); passwordUnlockForm() }
                    finally { running = false }
                }
            }
        })
        biometric = prompt
        authenticating = true
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.passkey_unlock))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL).build(),
            BiometricPrompt.CryptoObject(cipher))
    }
    private fun passwordUnlockForm() {
        autoQuick = false
        val caption = if (verificationAction == null) R.string.passkey_unlock else R.string.passkey_confirm
        val body = form(caption, requestLabel)
        val input = vaultPasswordInput()
        password = input
        body.addView(input.withPasswordVisibilityToggle(), LinearLayout.LayoutParams(-1, -2))
        val button = body.addVaultAction(getString(caption))
        fun submit() {
            if (running) return
            androidx.core.view.WindowCompat.getInsetsController(window, input)
                .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            input.error = null
            running = true; button.isEnabled = false
            val text = input.text.toString(); input.text.clear()
            lifecycleScope.launch {
                try {
                    val valid = text.isNotEmpty() && withContext(Dispatchers.IO) {
                        if (repo.database.value == null) { repo.unlock(text, null); repo.database.value != null }
                        else repo.verifyPassword(text)
                    }
                    if (completed) return@launch
                    if (!valid) input.error = getString(R.string.passkey_unlock_failed)
                    else {
                        running = false; password = null; userVerified = true
                        if (verificationAction != null) verificationSucceeded() else ready()
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { diagnostic.failure(failure); input.error = getString(R.string.passkey_unlock_failed) }
                finally { running = false; button.isEnabled = true }
            }
        }
        button.setOnClickListener { submit() }
        input.onPasswordSubmit(::submit)
    }
    private fun ready() {
        if (selection?.begin != null) {
            diagnostic.stage(Stage.QUERY)
            attempt = lifecycleScope.launch {
                try {
                    val response = PasskeyProviderService.entries(this@PasskeyProviderActivity, selection!!.begin!!, diagnostic)
                    val result = Intent()
                    PendingIntentHandler.setBeginGetCredentialResponse(result, response)
                    diagnostic.success()
                    completed = true; setResult(RESULT_OK, result); finish()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { fail(error) }
            }
            return
        }
        diagnostic.stage(Stage.REQUEST)
        try {
            if (creating) prepareCreation()
            else {
                val db = requireNotNull(repo.database.value)
                val entry = PasskeyProviderService.liveEntries(db).single { it.uuid == selection?.entry }
                val key = requireNotNull(Passkey.from(entry))
                requestLabel = "${key.rpId}\n${key.username}"
                confirmOperation()
            }
        } catch (error: Exception) {
            fail(error)
        }
    }

    private fun prepareCreation() {
        val provider = requireNotNull(PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent))
        val destination = PasskeyEditorRequests.take(repo, provider.callingAppInfo.packageName)
        val draft = destination?.draft
        editorDraft = draft
        val request = provider.callingRequest as CreatePublicKeyCredentialRequest
        val json = PasskeyRequests.json(request.requestJson)
        val party = json.getJSONObject("rp")
        val rp = PasskeyRequests.rp(party.getString("id"))
        val name = party.optString("name", rp)
        val username = json.getJSONObject("user").getString("name")
        requestLabel = "$rp\n$username".take(2048)
        val requirement = json.optJSONObject("authenticatorSelection")?.optString("userVerification", "preferred") ?: "preferred"
        creationNeedsVerification = PasskeyCreationPolicy.requiresVerification(draft != null, requirement, request.clientDataHash != null)
        diagnostic.number("UV_REQUIRED", if (creationNeedsVerification) 1 else 0)
        if (draft == null) {
            verifyBefore { creationPicker(rp, name, username, destination?.folder) }
        } else {
            // The system CreateEntry confirmation already collected consent for this request.
            check(!PasskeyEntryTarget.containsPasskey(draft.values))
            if (draft.values["Title"]?.content.isNullOrBlank()) draft.update("Title", "$name (Passkey)")
            draft.addPendingTags()
            chooseTarget(PasskeyEntryTarget(draft))
        }
    }

    private fun creationPicker(rp: String, name: String, username: String, folder: java.util.UUID?) {
        showingProgress = false
        VaultEntryPicker(this, repo, rp, getString(R.string.passkey_choose_entry) + "\n" + requestLabel,
            initialGroup = folder,
            eligibleEntries = PasskeyProviderService::liveEntries,
            disabledReason = { entry ->
                getString(R.string.passkey_entry_occupied).takeIf { PasskeyEntryTarget.containsPasskey(entry.fields) }
            }, select = { entry ->
            val current = repo.database.value?.getEntry { it.uuid == entry.uuid }
            if (current != null && !PasskeyEntryTarget.containsPasskey(current.second.fields))
                chooseTarget(PasskeyEntryTarget.existing(current.second, current.first.uuid))
        }, add = {
            repo.database.value?.let { db ->
                chooseTarget(PasskeyEntryTarget.fresh(folder ?: db.content.group.uuid, "$name (Passkey)", username, rp))
            }
        }, cancel = { finish() })
    }
    private fun chooseTarget(value: PasskeyEntryTarget) {
        if (running || authenticating || completed) return
        target = value
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(window.decorView.windowToken, 0)
        confirmOperation()
    }
    private fun runOperation() {
        if (running || completed || repo.database.value == null) return
        if (creating) showProgress()
        running = true
        attempt = lifecycleScope.launch {
            try { if (creating) create() else get() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { fail(error) }
            finally { running = false }
        }
    }
    private fun confirmOperation() {
        if (creating && !creationNeedsVerification) { runOperation(); return }
        verifyBefore { runOperation() }
    }
    private fun verifyBefore(action: () -> Unit) {
        if (userVerified) { action(); return }
        if (authenticating || running || completed) return
        verificationAction = action
        if (BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL) != BiometricManager.BIOMETRIC_SUCCESS) {
            passwordUnlockForm(); return
        }
        authenticationForm(R.string.passkey_confirm, requestLabel, ::showVerificationPrompt)
        showVerificationPrompt()
    }
    private fun verificationSucceeded() {
        if (completed || repo.database.value == null) return
        authenticating = false
        userVerified = true
        val action = verificationAction
        verificationAction = null
        action?.invoke()
    }
    private fun showVerificationPrompt() {
        if (authenticating || running || completed) return
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                authenticating = false
                if (!completed && !userVerified) diagnostic.number("AUTH_ERROR", errorCode)
            }
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { verificationSucceeded() }
        })
        biometric = prompt
        authenticating = true
        diagnostic.stage(Stage.CONFIRM)
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.passkey_confirm))
            .setSubtitle((requestLabel.replace('\n', ' ') + target?.let { " · " + it.title }.orEmpty()).take(200))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL).build())
    }
    private suspend fun create() {
        diagnostic.stage(Stage.REQUEST)
        val provider = requireNotNull(PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent))
        val request = provider.callingRequest as? CreatePublicKeyCredentialRequest ?: error("Wrong credential type")
        val options = PasskeyRequests.json(request.requestJson)
        val rp = PasskeyRequests.rp(options.getJSONObject("rp").getString("id"))
        diagnostic.stage(Stage.ORIGIN)
        val origin = PasskeyTrust(this, diagnostic).origin(provider.callingAppInfo, rp)
        diagnostic.stage(Stage.VALIDATE)
        val user = options.getJSONObject("user")
        val userHandle = Passkey.decode(user.getString("id")); require(userHandle.size in 1..64)
        val username = user.getString("name"); require(username.length in 1..1024)
        val challenge = PasskeyRequests.challenge(options)
        val excluded = PasskeyRequests.allowed(options, "excludeCredentials")
        val db = requireNotNull(repo.database.value)
        fun hasExcludedCredential(entries: List<app.keemobile.kotpass.models.Entry>) =
            excluded.isNotEmpty() && entries.any { entry ->
                Passkey.from(entry)?.let { it.rpId == rp && it.credentialId in excluded } == true
            }
        require(excluded.isEmpty() || !hasExcludedCredential(PasskeyProviderService.liveEntries(db)))
        diagnostic.stage(Stage.ALGORITHM)
        val algorithm = PasskeyRequests.algorithm(options)
        diagnostic.number("ALGORITHM", algorithm)
        diagnostic.stage(Stage.GENERATE)
        val pair = withContext(Dispatchers.Default) { WebAuthn.generate(algorithm) }
        val credentialId = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val fields = Passkey.fields(username, rp, credentialId, userHandle, pair.private)
        val destination = requireNotNull(target)
        diagnostic.stage(Stage.CLIENT_DATA)
        diagnostic.number("HASH_BYTES", request.clientDataHash?.size ?: -1)
        val client = PasskeyRequests.clientData("webauthn.create", challenge, origin)
        if (request.clientDataHash != null) require(origin.startsWith("https://") && request.clientDataHash!!.size == 32)
        diagnostic.stage(Stage.ATTESTATION)
        diagnostic.number("UV_PERFORMED", if (userVerified) 1 else 0)
        check(!creationNeedsVerification || userVerified)
        val authData = WebAuthn.authenticatorData(rp, true, true, credentialId, WebAuthn.cosePublicKey(pair, algorithm), userVerified = userVerified)
        val response = CreatePublicKeyCredentialResponse(PasskeyRequests.registrationResponse(
            credentialId, if (request.clientDataHash == null) client else "{}".toByteArray(Charsets.UTF_8),
            authData, algorithm, pair.public))
        diagnostic.stage(Stage.SAVE)
        diagnostic.number("CONFLICT", if (repo.store.preferences.getBoolean("conflict", false)) 1 else 0)
        repo.mutate(rethrowFailure = true) { current ->
            check(current.content.group.uuid == db.content.group.uuid)
            if (!destination.isNew || excluded.isNotEmpty()) {
                val entries = PasskeyProviderService.liveEntries(current)
                check(!hasExcludedCredential(entries))
                if (!destination.isNew) check(entries.any { it.uuid == destination.id })
            }
            destination.attach(current, fields).first
        }
        diagnostic.stage(Stage.VERIFY_SAVE)
        val saved = repo.database.value?.getEntry { it.uuid == destination.id }?.second
        check(saved != null && Passkey.from(saved)?.credentialId == Passkey.encode(credentialId))
        diagnostic.stage(Stage.RESPONSE)
        val result = Intent()
        PendingIntentHandler.setCreateCredentialResponse(result, response)
        diagnostic.success()
        if (editorDraft != null) PasskeySavedEntry.publish(db.content.group.uuid, destination.id)
        completed = true; setResult(RESULT_OK, result); finish()
    }
    private suspend fun get() {
        diagnostic.stage(Stage.REQUEST)
        val provider = requireNotNull(PendingIntentHandler.retrieveProviderGetCredentialRequest(intent))
        val db = requireNotNull(repo.database.value)
        val entry = PasskeyProviderService.liveEntries(db).single { it.uuid == selection?.entry }
        val key = requireNotNull(Passkey.from(entry))
        val request = provider.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().firstOrNull {
            val json = PasskeyRequests.json(it.requestJson)
            val ids = PasskeyRequests.allowed(json, "allowCredentials")
            PasskeyRequests.rp(json.getString("rpId")) == key.rpId && (ids.isEmpty() || key.credentialId in ids)
        } ?: error("Credential does not match request")
        val options = PasskeyRequests.json(request.requestJson)
        diagnostic.stage(Stage.ORIGIN)
        val origin = PasskeyTrust(this, diagnostic).origin(provider.callingAppInfo, key.rpId)
        diagnostic.stage(Stage.CLIENT_DATA)
        diagnostic.number("HASH_BYTES", request.clientDataHash?.size ?: -1)
        val client = PasskeyRequests.clientData("webauthn.get", PasskeyRequests.challenge(options), origin)
        // Only a pinned browser/FIDO transport may supply precomputed client data.
        if (request.clientDataHash != null) require(origin.startsWith("https://") && request.clientDataHash!!.size == 32)
        val hash = request.clientDataHash ?: WebAuthn.sha256(client)
        val authData = WebAuthn.authenticatorData(key.rpId, key.backupEligible, key.backedUp)
        diagnostic.stage(Stage.SIGN)
        val signature = withContext(Dispatchers.Default) { WebAuthn.sign(key.privateKey(), authData, hash) }
        check(repo.database.value === db)
        diagnostic.stage(Stage.RESPONSE)
        val response = JSONObject().put("clientDataJSON", if (request.clientDataHash == null) Passkey.encode(client) else "e30")
            .put("authenticatorData", Passkey.encode(authData)).put("signature", Passkey.encode(signature)).put("userHandle", key.userHandle)
        val result = Intent()
        PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(PasskeyRequests.response(key.credentialId, response).toString())))
        diagnostic.success()
        completed = true; setResult(RESULT_OK, result); finish()
    }
    private fun fail(error: Throwable? = null, reason: String = "EXCEPTION") {
        if (completed) return
        completed = true
        diagnostic.failure(error, reason)
        val reference = getString(R.string.passkey_error_reference, diagnostic.id)
        Toast.makeText(this, reference, Toast.LENGTH_LONG).show()
        val result = Intent()
        val message = getString(R.string.passkey_operation_failed) + " " + reference
        if (creating) PendingIntentHandler.setCreateCredentialException(result, CreateCredentialUnknownException(message))
        else PendingIntentHandler.setGetCredentialException(result, GetCredentialUnknownException(message))
        setResult(RESULT_OK, result); finish()
    }
}
