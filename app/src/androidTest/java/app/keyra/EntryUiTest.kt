package app.keyra

import app.keemobile.kotpass.database.getEntry

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ToggleButton
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.lifecycleScope
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.getEntryBy
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.modifiers.modifyContent
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keyra.core.Kdbx
import app.keyra.core.Totp
import app.keyra.core.Passkey
import app.keyra.core.WebAuthn
import app.keyra.passkeys.assertBrowserRegistration
import app.keyra.passkeys.FidoQr
import app.keyra.passkeys.PasskeyProviderActivity
import app.keyra.passkeys.PasskeyProviderService
import app.keyra.passkeys.PasskeySelections
import app.keyra.passkeys.PasskeyEditorRequests
import app.keyra.autofill.FillRequests
import app.keyra.autofill.FillTarget
import app.keyra.autofill.packageCertificate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Actual Android views, synthetic vault and a separate .qa application package. */
@RunWith(AndroidJUnit4::class)
class EntryUiTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var activity: MainActivity
    private lateinit var app: KeyraApp
    private lateinit var originalRepository: VaultRepository
    private lateinit var repository: VaultRepository
    private val entryId = UUID.randomUUID()
    private val folderId = UUID.randomUUID()
    private val password = "Abc19!?"
    private var originalTheme: Int? = null

    @Before fun setUp() {
        assumeTrue("UI fixtures may run only in the isolated QA package", context.packageName.endsWith(".qa"))
        // View callbacks can run while the display sleeps, but menus and RecyclerView layout
        // cannot be tested then. Wake only for this run; do not change device timeout settings.
        for (command in listOf("input keyevent KEYCODE_WAKEUP", "wm dismiss-keyguard")) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
                .use { it.readBytes() }
        }
        assertFalse("Unlock the test device before running UI tests",
            context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked)
        InstrumentationRegistry.getArguments().getString("keyraThemeIndex")?.toInt()?.let { index ->
            originalTheme = ApplicationTheme.selectedIndex(context)
            instrumentation.runOnMainSync { ApplicationTheme.select(context, index) }
        }
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        app = context.applicationContext as KeyraApp
        originalRepository = app.repository
        val fixtureId = UUID.randomUUID().toString()
        val sandbox = object : ContextWrapper(context) {
            override fun getFilesDir() = File(context.cacheDir, "ui-$fixtureId").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = context.getSharedPreferences("ui-$fixtureId-$name", mode)
        }
        repository = VaultRepository(sandbox)
        repository.store.preferences.edit().putInt("lockSeconds", 300).commit()
        val base = Kdbx.create(Kdbx.credentials("qa-fixture-password")) as KeePassDatabase.Ver4x
        val quick = base.copy(header = base.header.copy(kdfParameters = KdfParameters.Aes(2UL, base.header.masterSeed)))
        val entry = Entry(entryId, fields = EntryFields.of(
            "Custom first" to EntryValue.Plain("custom-value"),
            "Notes" to EntryValue.Plain("notes-value"),
            "Title" to EntryValue.Plain("UI Synthetic Entry"),
            "URL" to EntryValue.Plain("https://example.test"),
            "Empty custom" to EntryValue.Plain(""),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString(password)),
            "UserName" to EntryValue.Plain("qa-user")
        ))
        val fixture = quick.modifyContent { copy(group = group.copy(groups = group.groups + Group(folderId, "QA Folder", entries = listOf(entry)))) }
        Kdbx.write(fixture, repository.store.local)
        runBlocking { repository.unlock("qa-fixture-password", null) }
        KeyraApp::class.java.getDeclaredField("repository").apply { isAccessible = true }.set(app, repository)
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        onUi { activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        await { activity.findViewById<ImageButton>(R.id.addButton).visibility == View.VISIBLE }
    }

    @After fun tearDown() {
        if (::activity.isInitialized) onUi { if (!activity.isFinishing) activity.finish() }
        instrumentation.waitForIdleSync()
        if (::repository.isInitialized) repository.lock()
        if (::app.isInitialized && ::originalRepository.isInitialized) {
            KeyraApp::class.java.getDeclaredField("repository").apply { isAccessible = true }.set(app, originalRepository)
        }
        originalTheme?.let { index -> instrumentation.runOnMainSync { ApplicationTheme.select(context, index) } }
    }

    @Test fun folderHeaderRecordFieldOrderAndSecretToggle() {
        screenshot("list")
        click(R.id.menuButton)
        clickPopupText(activity.getString(R.string.ui_settings_71))
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.ui_settings_71) }
        screenshot("settings")
        click(R.id.navigateBack)
        click(R.id.menuButton)
        clickPopupText(activity.getString(R.string.ui_data_72))
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.ui_data_72) }
        screenshot("data")
        click(R.id.navigateBack)
        openEntry()
        onUi {
            assertEquals("UI Synthetic Entry", activity.findViewById<TextView>(R.id.header).text.toString())
            val rows = descendants(activity.findViewById(R.id.content)).filterIsInstance<EntryFieldView>()
            val labels = listOf(R.string.field_login, R.string.field_password, R.string.field_url, R.string.field_notes).map { activity.getString(it) }
            assertEquals(labels + "Custom first", rows.map { it.findViewById<TextView>(R.id.fieldLabel).text.toString() })
            val secret = rows[1]
            val value = secret.findViewById<TextView>(R.id.fieldValue)
            assertEquals("********", value.text.toString())
            secret.findViewById<ImageButton>(R.id.toggleField).performClick()
            assertEquals(password, value.text.toString())
            val colored = value.text as Spanned
            assertEquals(3, colored.getSpans(0, colored.length, ForegroundColorSpan::class.java).map { it.foregroundColor }.toSet().size)
        }
        screenshot("record")
        onUi {
            val secret = descendants(activity.findViewById(R.id.content)).filterIsInstance<EntryFieldView>()[1]
            secret.findViewById<ImageButton>(R.id.toggleField).performClick()
            assertEquals("********", secret.findViewById<TextView>(R.id.fieldValue).text.toString())
            activity.findViewById<ImageButton>(R.id.menuButton).performClick()
        }
        clickPopupText(activity.getString(R.string.entry_history))
        clickPopupText(activity.getString(R.string.ui_cancel_82), optional = true)
    }

    @Test fun passkeyFieldsAreHiddenInViewerAndVisibleInEditor() {
        val fields = Passkey.fields("alice", "example.org", byteArrayOf(1), byteArrayOf(2), WebAuthn.generate(-7).private)
        runBlocking {
            repository.mutate { db ->
                val entry = db.getEntryBy { uuid == entryId }!!
                Kdbx.putEntry(db, folderId, Kdbx.edit(entry, entry.fields + fields))
            }
        }
        openEntry()
        onUi {
            val labels = descendants(activity.findViewById(R.id.content)).filterIsInstance<EntryFieldView>()
                .map { it.findViewById<TextView>(R.id.fieldLabel).text.toString() }
            assertFalse(labels.any { Passkey.isField(it) })
        }
        click(R.id.editButton)
        onUi {
            fields.forEach { (name, value) ->
                val input = editor(name).findViewById<EditText>(R.id.fieldInput)
                assertEquals(value.content, input.text.toString())
                assertEquals(value is EntryValue.Encrypted, input.transformationMethod != null)
            }
        }
    }

    private fun startSyntheticPasskeyCreation(requireVerification: Boolean = false, delegatedClientData: Boolean = false): PasskeyProviderActivity {
        @Suppress("DEPRECATION")
        val signing = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!
        val options = """{"challenge":"MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE","rp":{"id":"example.org","name":"Example"},"user":{"id":"YWxpY2U","name":"alice","displayName":"Alice"},"pubKeyCredParams":[{"type":"public-key","alg":-7}],"attestation":"none","authenticatorSelection":{"userVerification":"${if (requireVerification) "required" else "preferred"}"}}"""
        val request = androidx.credentials.CreatePublicKeyCredentialRequest(options, origin = "https://example.org",
            clientDataHash = if (delegatedClientData) WebAuthn.sha256("delegated registration".toByteArray()) else null)
        val framework = android.service.credentials.CreateCredentialRequest(
            android.service.credentials.CallingAppInfo(context.packageName, signing, "https://example.org"),
            androidx.credentials.PublicKeyCredential.TYPE_PUBLIC_KEY_CREDENTIAL, request.credentialData)
        val monitor = instrumentation.addMonitor(PasskeyProviderActivity::class.java.name, null, false)
        try {
            onUi { PasskeySelections.intent(context).send(context, 0, Intent().putExtra(
                android.service.credentials.CredentialProviderService.EXTRA_CREATE_CREDENTIAL_REQUEST, framework)) }
            return (instrumentation.waitForMonitorWithTimeout(monitor, 8000) as? PasskeyProviderActivity)
                ?: error("Passkey destination picker did not open")
        } finally { instrumentation.removeMonitor(monitor) }
    }

    private fun verifySyntheticPasskeyUser(provider: PasskeyProviderActivity) {
        // Only this test process and its synthetic QA vault bypass the physical biometric prompt.
        onUi {
            PasskeyProviderActivity::class.java.getDeclaredMethod("verificationSucceeded").apply { isAccessible = true }.invoke(provider)
            (PasskeyProviderActivity::class.java.getDeclaredField("biometric").apply { isAccessible = true }.get(provider) as? androidx.biometric.BiometricPrompt)?.cancelAuthentication()
        }
    }

    @Test fun passkeyExternalPickerFiltersEntriesAndAttachesWithoutChangingPassword() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val provider = startSyntheticPasskeyCreation()
        verifySyntheticPasskeyUser(provider)
        await { provider.hasWindowFocus() && provider.findViewById<EditText>(R.id.headerSearch)?.height?.let { it > 0 } == true }
        val searchBounds = onUiValue {
            val search = provider.findViewById<EditText>(R.id.headerSearch)
            val location = IntArray(2).also(search::getLocationOnScreen)
            val safe = androidx.core.view.ViewCompat.getRootWindowInsets(provider.window.decorView)!!.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            assertTrue("Search overlaps status bar/camera: y=${location[1]}, safeTop=${safe.top}", location[1] >= safe.top)
            search.clearFocus()
            provider.findViewById<View>(R.id.root).apply { isFocusableInTouchMode = true; requestFocus() }
            android.graphics.Rect(location[0], location[1], location[0] + search.width, location[1] + search.height)
        }
        val touchTime = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(touchTime, android.os.SystemClock.uptimeMillis(), action,
                searchBounds.centerX().toFloat(), searchBounds.centerY().toFloat(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
        }
        await { provider.findViewById<EditText>(R.id.headerSearch).hasFocus() }
        onUi {
            val search = descendants(provider.window.decorView).filterIsInstance<EditText>().single()
            assertEquals("example.org", search.text.toString())
            search.setText("example.test")
        }
        await {
            val recycler = descendants(provider.window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
            val adapter = recycler.adapter as RowsAdapter
            val position = adapter.currentList.indexOfFirst { it.id == entryId }
            position >= 0 && recycler.findViewHolderForAdapterPosition(position) != null
        }
        onUi {
            val recycler = descendants(provider.window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
            recycler.findViewHolderForAdapterPosition((recycler.adapter as RowsAdapter).currentList.indexOfFirst { it.id == entryId })!!.itemView.performClick()
        }
        awaitLong { Kdbx.entries(repository.database.value!!).any { it.uuid == entryId && Passkey.from(it) != null } }
        val saved = Kdbx.entries(repository.database.value!!).single { it.uuid == entryId }
        assertEquals(1, Kdbx.entries(repository.database.value!!).size)
        assertEquals(password, saved.fields.password!!.content)
        assertEquals("custom-value", saved.fields["Custom first"]!!.content)
        assertEquals("qa-user", saved.fields["UserName"]!!.content)
    }

    @Test fun passkeyExternalPlusCreatesAtRootAndReturnsWithoutOpeningEntry() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val provider = startSyntheticPasskeyCreation()
        verifySyntheticPasskeyUser(provider)
        onUi { descendants(provider.window.decorView).filterIsInstance<ImageButton>().single {
            it.contentDescription == provider.getString(R.string.passkey_new_entry)
        }.performClick() }
        awaitLong { Kdbx.entries(repository.database.value!!).size == 2 }
        val saved = Kdbx.entries(repository.database.value!!).single { Passkey.from(it) != null }
        assertEquals("https://example.org", saved.fields["URL"]!!.content)
        assertEquals(repository.database.value!!.content.group.uuid, repository.database.value!!.getEntry { it.uuid == saved.uuid }!!.first.uuid)
        await { provider.isFinishing || provider.isDestroyed }
        assertNotEquals(saved.uuid, onUiValue { androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].entry })
    }

    @Test fun passkeyFolderScanCreatesInStartingFolder() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        PasskeyEditorRequests.arm(repository, null, context.packageName, folderId)
        val provider = startSyntheticPasskeyCreation()
        verifySyntheticPasskeyUser(provider)
        await { provider.findViewById<View>(R.id.addButton)?.isShown == true }
        onUi { provider.findViewById<View>(R.id.addButton).performClick() }
        awaitLong { Kdbx.group(repository.database.value!!, folderId)!!.entries.any { Passkey.from(it) != null } }
        assertTrue(repository.database.value!!.content.group.entries.isEmpty())
    }

    @Test fun folderQrScannerCreatesTotpInStartingFolder() {
        openFolder()
        scanFolderTotp()
        click(R.id.addButton)
        awaitLong {
            Kdbx.group(repository.database.value!!, folderId)!!.entries.any { it.fields[Totp.FIELD] is EntryValue.Encrypted }
        }
        val added = Kdbx.group(repository.database.value!!, folderId)!!.entries.single { it.uuid != entryId }
        assertEquals("Fixture:alice", added.fields.title?.content)
        await { activity.findViewById<View>(R.id.editButton).isShown }
    }

    @Test fun folderQrScannerFindsExistingEntryAndAddsProtectedTotp() {
        openFolder()
        scanFolderTotp()
        onUi { activity.findViewById<EditText>(R.id.headerSearch).setText("example.test") }
        await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text == "UI Synthetic Entry" } }
        clickPopupText("UI Synthetic Entry")
        awaitLong {
            repository.database.value!!.getEntryBy { uuid == entryId }!!.fields[Totp.FIELD] is EntryValue.Encrypted
        }
        assertEquals(1, Kdbx.entries(repository.database.value!!).size)
        assertEquals(password, repository.database.value!!.getEntryBy { uuid == entryId }!!.fields.password?.content)
    }

    private fun scanFolderTotp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        await { activity.findViewById<View>(R.id.scanButton).isShown }
        click(R.id.scanButton)
        val field = MainActivity::class.java.getDeclaredField("qrScanner").apply { isAccessible = true }
        val handle = QrScannerDialog::class.java.getDeclaredMethod("handleResult", String::class.java).apply { isAccessible = true }
        await { (field.get(activity) as? QrScannerDialog)?.isShowing == true }
        onUi { handle.invoke(field.get(activity), "otpauth://totp/Fixture:alice?secret=JBSWY3DPEHPK3PXP") }
        await { activity.findViewById<EditText>(R.id.headerSearch).isShown }
        assertEquals("Fixture", onUiValue { activity.findViewById<EditText>(R.id.headerSearch).text.toString() })
    }

    @Test fun passkeyEditorScanSavesDraftInPlaceAndRefreshesEditor() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        openEntry(); click(R.id.editButton)
        onUi {
            val draft = androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].editing!!
            draft.update("Title", "Edited with passkey")
            PasskeyEditorRequests.arm(repository, draft, context.packageName)
        }
        val provider = startSyntheticPasskeyCreation()
        onUi { assertFalse(PasskeyProviderActivity::class.java.getDeclaredField("authenticating").apply { isAccessible = true }.getBoolean(provider)) }
        awaitLong { Kdbx.entries(repository.database.value!!).any { it.uuid == entryId && Passkey.from(it) != null } }
        assertEquals(1, Kdbx.entries(repository.database.value!!).size)
        await { androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].editing?.values?.containsKey(Passkey.KEY) == true }
        assertEquals("Edited with passkey", Kdbx.entries(repository.database.value!!).single().fields.title!!.content)
        click(R.id.saveButton)
        await { activity.findViewById<ImageButton>(R.id.editButton).visibility == View.VISIBLE }
        assertNotNull(Passkey.from(Kdbx.entries(repository.database.value!!).single()))
    }

    @Test fun passkeyEditorRequiredVerificationWaitsForAuthentication() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        openEntry(); click(R.id.editButton)
        onUi { PasskeyEditorRequests.arm(repository, androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].editing!!, context.packageName) }
        val provider = startSyntheticPasskeyCreation(requireVerification = true)
        assertNull(Passkey.from(Kdbx.entries(repository.database.value!!).single()))
        onUi { assertTrue(PasskeyProviderActivity::class.java.getDeclaredField("creationNeedsVerification").apply { isAccessible = true }.getBoolean(provider)) }
        verifySyntheticPasskeyUser(provider)
        awaitLong { Passkey.from(Kdbx.entries(repository.database.value!!).single()) != null }
    }

    @Test fun passkeyEditorDelegatedRequestVerifiesPreferredAndShowsOnlyProgressWhileSaving() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        openEntry(); click(R.id.editButton)
        onUi { PasskeyEditorRequests.arm(repository, androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].editing!!, context.packageName) }
        val provider = startSyntheticPasskeyCreation(delegatedClientData = true)
        assertNull(Passkey.from(Kdbx.entries(repository.database.value!!).single()))
        onUi { assertTrue(PasskeyProviderActivity::class.java.getDeclaredField("creationNeedsVerification").apply { isAccessible = true }.getBoolean(provider)) }
        verifySyntheticPasskeyUser(provider)
        onUi {
            assertTrue(descendants(provider.window.decorView).filterIsInstance<android.widget.ProgressBar>().any { it.isIndeterminate })
            assertFalse(descendants(provider.window.decorView).filterIsInstance<TextView>().any { it.text == provider.getString(R.string.passkey_create) })
        }
        awaitLong { Passkey.from(Kdbx.entries(repository.database.value!!).single()) != null }
        assertEquals(entryId, Kdbx.entries(repository.database.value!!).single().uuid)
    }

    @Test fun passkeyPasswordReauthenticationRejectsWrongPasswordInAlreadyUnlockedVault() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val provider = startSyntheticPasskeyCreation()
        val snapshot = repository.database.value
        onUi {
            (PasskeyProviderActivity::class.java.getDeclaredField("biometric").apply { isAccessible = true }.get(provider) as? androidx.biometric.BiometricPrompt)?.cancelAuthentication()
            descendants(provider.window.decorView).filterIsInstance<Button>().single { it.text == provider.getString(R.string.passkey_use_password) }.performClick()
            descendants(provider.window.decorView).filterIsInstance<EditText>().single { it.isShown }.setText("wrong-fixture-password")
            descendants(provider.window.decorView).filterIsInstance<Button>().single().performClick()
        }
        await { !PasskeyProviderActivity::class.java.getDeclaredField("running").apply { isAccessible = true }.getBoolean(provider) }
        onUi {
            assertNotEquals(View.VISIBLE, provider.findViewById<View>(R.id.headerSearch)?.visibility)
            descendants(provider.window.decorView).filterIsInstance<EditText>().single { it.isShown }.setText("qa-fixture-password")
            descendants(provider.window.decorView).filterIsInstance<Button>().single().performClick()
        }
        await { provider.findViewById<EditText>(R.id.headerSearch)?.visibility == View.VISIBLE }
        assertSame(snapshot, repository.database.value)
        onUi { provider.finish() }
    }

    @Test fun passkeyUnlockPrefersConfiguredBiometricsAndKeepsExplicitPasswordFallback() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        assumeTrue(androidx.biometric.BiometricManager.from(context).canAuthenticate(
            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS)
        val material = repository.quickMaterial()
        try { repository.secrets.save("quick", repository.secrets.encryptCipher(false), material) } finally { material.fill(0) }
        onUi { repository.lock() }
        val provider = startSyntheticPasskeyCreation()
        onUi {
            assertTrue(descendants(provider.window.decorView).filterIsInstance<EditText>().none { it.isShown })
            assertTrue(descendants(provider.window.decorView).filterIsInstance<Button>().any { it.text == provider.getString(R.string.passkey_use_password) })
            provider.finish()
        }
    }

    /** Real Credential Manager / provider / biometric PIN flow in an isolated emulator. */
    @Test fun credentialProviderCreatesAndSignsThroughAndroidSystem() = verifySystemPasskeyFlow(fromEditor = false)
    @Test fun editorDelegatedRegistrationReturnsVerifiedCredentialThroughAndroidSystem() = verifySystemPasskeyFlow(fromEditor = true)
    private fun verifySystemPasskeyFlow(fromEditor: Boolean) {
        assumeTrue(Build.VERSION.SDK_INT >= 34 && Build.HARDWARE in setOf("ranchu", "goldfish"))
        val automation = instrumentation.uiAutomation
        val previous = testShell("settings get secure credential_service").trim()
        val previousPrimary = testShell("settings get secure credential_service_primary").trim()
        val component = "${context.packageName}/app.keyra.passkeys.PasskeyProviderService"
        try {
            testShell("settings put secure credential_service $component")
            testShell("settings put secure credential_service_primary $component")
            awaitLong { context.getSystemService(android.credentials.CredentialManager::class.java)
                .isEnabledCredentialProviderService(android.content.ComponentName(context, PasskeyProviderService::class.java)) }
            // isEnabled reads the new setting before system_server's SettingsObserver rebuilds
            // its provider cache. Let that asynchronous update finish in this fresh emulator.
            Thread.sleep(1000)
            if (fromEditor) {
                openEntry(); click(R.id.editButton)
                onUi { PasskeyEditorRequests.arm(repository, androidx.lifecycle.ViewModelProvider(activity)[MainViewModel::class.java].editing!!, context.packageName) }
            }
            val registrationHash = if (fromEditor) WebAuthn.sha256("independent registration client data".toByteArray()) else null
            val createJson = """{"challenge":"MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE","rp":{"id":"example.org","name":"Example"},"user":{"id":"YWxpY2U","name":"alice","displayName":"Alice"},"pubKeyCredParams":[{"type":"public-key","alg":-7}],"attestation":"none","authenticatorSelection":{"residentKey":"required","userVerification":"${if (fromEditor) "preferred" else "required"}"}}"""
            val created = AtomicReference<String?>()
            val failure = AtomicReference<Throwable?>()
            val createMonitor = instrumentation.addMonitor(PasskeyProviderActivity::class.java.name, null, false)
            onUi {
                activity.lifecycleScope.launch {
                    try {
                        val response = androidx.credentials.CredentialManager.create(activity).createCredential(activity,
                            androidx.credentials.CreatePublicKeyCredentialRequest(createJson, origin = "https://example.org", clientDataHash = registrationHash))
                        created.set((response as androidx.credentials.CreatePublicKeyCredentialResponse).registrationResponseJson)
                    } catch (e: Throwable) { failure.set(e) }
                }
            }
            try { clickPopupText("Continue") } catch (e: AssertionError) {
                val labels = mutableListOf<String>()
                fun inspect(node: android.view.accessibility.AccessibilityNodeInfo) {
                    node.text?.let { labels += it.toString() }
                    repeat(node.childCount) { node.getChild(it)?.let(::inspect) }
                }
                instrumentation.uiAutomation.rootInActiveWindow?.let(::inspect)
                throw AssertionError("Credential picker unavailable; request failure=${failure.get()}; UI=$labels", e)
            }
            val creator = instrumentation.waitForMonitorWithTimeout(createMonitor, 8000) as? PasskeyProviderActivity
            instrumentation.removeMonitor(createMonitor)
            assertNotNull("Create entry picker did not open", creator)
            confirmEmulatorPin()
            if (!fromEditor) {
                await { creator!!.findViewById<EditText>(R.id.headerSearch)?.visibility == View.VISIBLE }
                onUi { creator!!.findViewById<View>(R.id.addButton).performClick() }
            }
            awaitLong { created.get() != null || failure.get() != null }
            assertNull("Create failed: ${failure.get()}", failure.get())
            val registration = org.json.JSONObject(created.get()!!)
            val credentialId = registration.getString("id")
            val entry = Kdbx.entries(repository.database.value!!).single { Passkey.from(it)?.credentialId == credentialId }
            assertEquals("example.org", Passkey.from(entry)!!.rpId)
            assertNotNull(Passkey.from(entry)!!.privateKey())
            if (fromEditor) {
                assertEquals(entryId, entry.uuid)
                assertEquals(1, Kdbx.entries(repository.database.value!!).size)
                assertEquals("e30", registration.getJSONObject("response").getString("clientDataJSON"))
            }
            await { activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && activity.hasWindowFocus() }
            onUi { repository.lock() }
            val assertion = AtomicReference<String?>()
            val clientHash = WebAuthn.sha256("independent browser client data".toByteArray())
            val unlockMonitor = instrumentation.addMonitor(PasskeyProviderActivity::class.java.name, null, false)
            onUi {
                activity.lifecycleScope.launch {
                    try {
                        val options = """{"challenge":"MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDI","rpId":"example.org","userVerification":"required","allowCredentials":[{"type":"public-key","id":"$credentialId"}]}"""
                        val response = androidx.credentials.CredentialManager.create(activity).getCredential(activity,
                            androidx.credentials.GetCredentialRequest(listOf(androidx.credentials.GetPublicKeyCredentialOption(options, clientDataHash = clientHash)), origin = "https://example.org"))
                        assertion.set((response.credential as androidx.credentials.PublicKeyCredential).authenticationResponseJson)
                    } catch (e: Throwable) { failure.set(e) }
                }
            }
            clickPopupText(activity.getString(R.string.passkey_unlock))
            val unlockActivity = instrumentation.waitForMonitorWithTimeout(unlockMonitor, 8000)
            instrumentation.removeMonitor(unlockMonitor)
            assertNotNull("Unlock activity did not open", unlockActivity)
            onUi {
                val views = descendants(unlockActivity!!.window.decorView)
                views.filterIsInstance<EditText>().single { it.isShown }.setText("qa-fixture-password")
                views.filterIsInstance<Button>().single().performClick()
            }
            await { unlockActivity!!.isFinishing }
            val signMonitor = instrumentation.addMonitor(PasskeyProviderActivity::class.java.name, null, false)
            clickPopupText("alice")
            var signer = instrumentation.waitForMonitorWithTimeout(signMonitor, 3000)
            if (signer == null) {
                clickPopupText("Continue")
                signer = instrumentation.waitForMonitorWithTimeout(signMonitor, 8000)
            }
            instrumentation.removeMonitor(signMonitor)
            assertNotNull("Selected passkey did not open", signer)
            confirmEmulatorPin()
            awaitLong { assertion.get() != null || failure.get() != null }
            assertNull("Get failed: ${failure.get()}", failure.get())
            val result = org.json.JSONObject(assertion.get()!!)
            assertEquals(credentialId, result.getString("id"))
            val response = result.getJSONObject("response")
            val signature = Passkey.decode(response.getString("signature"))
            assertTrue(signature.isNotEmpty())
            assertEquals("YWxpY2U", response.getString("userHandle"))
            assertEquals("e30", response.getString("clientDataJSON"))
            val publicKey = assertBrowserRegistration(registration.toString())
            val auth = Passkey.decode(registration.getJSONObject("response").getString("authenticatorData"))
            assertEquals("Registration must include actual user verification", 4, auth[32].toInt() and 4)
            assertTrue(java.security.Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey); update(Passkey.decode(response.getString("authenticatorData"))); update(clientHash); verify(signature)
            })
        } finally {
            for ((name, value) in listOf("credential_service" to previous, "credential_service_primary" to previousPrimary)) {
                require(value == "null" || value.matches(Regex("[A-Za-z0-9_.$/:]+")))
                testShell(if (value == "null") "settings delete secure $name" else "settings put secure $name $value")
            }
        }
    }

    private fun confirmEmulatorPin() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        // Wait for the real system PIN input; a fixed delay can type before its animation ends.
        fun hasInput(node: android.view.accessibility.AccessibilityNodeInfo): Boolean =
            node.isEditable || node.className?.toString()?.endsWith("EditText") == true ||
                (0 until node.childCount).any { node.getChild(it)?.let(::hasInput) == true }
        fun find(node: android.view.accessibility.AccessibilityNodeInfo, label: String): android.view.accessibility.AccessibilityNodeInfo? {
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            return (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let { child -> find(child, label) } }
        }
        val deadline = System.currentTimeMillis() + 12000
        while (instrumentation.uiAutomation.rootInActiveWindow?.let {
                it.packageName?.toString() in setOf("com.android.systemui", "com.android.settings") &&
                    (hasInput(it) || (find(it, "1") != null && find(it, "Enter") != null))
            } != true) {
            if (System.currentTimeMillis() >= deadline) {
                val labels = mutableListOf<String>()
                fun inspect(node: android.view.accessibility.AccessibilityNodeInfo) {
                    labels += "${node.packageName}:${node.className}:${node.isEditable}:${node.text}:${node.contentDescription}"
                    repeat(node.childCount) { node.getChild(it)?.let(::inspect) }
                }
                instrumentation.uiAutomation.rootInActiveWindow?.let(::inspect)
                fail("System PIN input did not appear: $labels")
            }
            Thread.sleep(100)
        }
        if (instrumentation.uiAutomation.rootInActiveWindow?.let { find(it, "Enter") } != null) {
            for (label in listOf("1", "2", "3", "4", "Enter")) {
                val node = find(instrumentation.uiAutomation.rootInActiveWindow!!, label) ?: error("PIN key unavailable")
                val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                testShell("input tap ${bounds.centerX()} ${bounds.centerY()}")
            }
            return
        }
        for (command in listOf("input text 1234", "input keyevent KEYCODE_ENTER")) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
        }
    }
    private fun testShell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().toString(Charsets.UTF_8) }
    private fun awaitLong(check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20000
        while (System.currentTimeMillis() < deadline) { if (onUiValue(check)) return; Thread.sleep(100) }
        fail("Credential Manager response timed out")
    }

    @Test fun totpUpdatesCopiesAndRemainsProtectedInEditor() {
        val uri = "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&period=1&digits=6&issuer=Example"
        runBlocking {
            repository.mutate { db ->
                val entry = db.getEntryBy { uuid == entryId }!!
                Kdbx.putEntry(db, folderId, Kdbx.edit(entry, entry.fields +
                    ("otp" to EntryValue.Encrypted(EncryptedValue.fromString(uri)))))
            }
        }
        openEntry()
        lateinit var row: TotpFieldView
        await {
            descendants(activity.findViewById(R.id.content)).filterIsInstance<TotpFieldView>()
                .singleOrNull()?.findViewById<TextView>(R.id.fieldValue)?.text?.toString()?.matches(Regex("[0-9]{3} [0-9]{3}")) == true
        }
        val first = onUiValue {
            row = descendants(activity.findViewById(R.id.content)).filterIsInstance<TotpFieldView>().single()
            assertTrue(row.findViewById<android.widget.ProgressBar>(R.id.remainingProgress).progress in 1..1000)
            assertTrue(row.findViewById<TextView>(R.id.remainingTime).text.isNotBlank())
            row.findViewById<TextView>(R.id.fieldValue).text.toString()
        }
        await { row.findViewById<TextView>(R.id.fieldValue).text.toString() != first }
        onUi {
            val settings = Totp.parse(uri)!!
            val before = settings.codeAt(System.currentTimeMillis()).value
            row.findViewById<ImageButton>(R.id.copyField).performClick()
            val copied = context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
            val after = settings.codeAt(System.currentTimeMillis()).value
            assertTrue(copied == before || copied == after)
            assertFalse(copied.contains("otpauth"))
        }
        screenshot("record-totp")
        click(R.id.editButton)
        onUi {
            assertEquals("", row.findViewById<TextView>(R.id.fieldValue).text.toString())
            assertFalse(row.findViewById<ImageButton>(R.id.copyField).isEnabled)
            val field = editor("otp")
            val input = field.findViewById<EditText>(R.id.fieldInput)
            assertEquals(uri, input.text.toString())
            assertNotNull(input.transformationMethod)
            field.findViewById<ImageButton>(R.id.toggleField).performClick()
            assertNull(input.transformationMethod)
            editor(activity.getString(R.string.field_title)).findViewById<EditText>(R.id.fieldInput).setText("TOTP entry")
        }
        click(R.id.saveButton)
        await { activity.findViewById<ImageButton>(R.id.saveButton).visibility == View.GONE }
        val saved = repository.database.value!!.getEntryBy { uuid == entryId }!!.fields["otp"]!!
        assertTrue(saved is EntryValue.Encrypted)
        assertEquals(uri, saved.content)
    }

    @Test fun plainTotpUriIsEditableAndInvalidUriCannotBeCopiedAsCode() {
        val uri = "otpauth://totp/Example?secret=INVALID!"
        runBlocking {
            repository.mutate { db ->
                val entry = db.getEntryBy { uuid == entryId }!!
                Kdbx.putEntry(db, folderId, Kdbx.edit(entry, entry.fields + ("otp" to EntryValue.Plain(uri))))
            }
        }
        openEntry()
        onUi {
            val row = descendants(activity.findViewById(R.id.content)).filterIsInstance<TotpFieldView>().single()
            assertEquals(activity.getString(R.string.totp_invalid), row.findViewById<TextView>(R.id.fieldValue).text.toString())
            assertFalse(row.findViewById<ImageButton>(R.id.copyField).isEnabled)
        }
        click(R.id.editButton)
        onUi {
            val field = editor("otp")
            assertEquals(uri, field.findViewById<EditText>(R.id.fieldInput).text.toString())
            assertNull(field.findViewById<EditText>(R.id.fieldInput).transformationMethod)
            assertEquals(View.GONE, field.findViewById<ImageButton>(R.id.toggleField).visibility)
        }
    }

    @Test fun editorTotpMenuOpensCameraAndImportsDecodedQrIntoProtectedField() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val uri = "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example"
        // A real QR image goes through ZXing decoding; the optical camera input is synthetic.
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(uri, com.google.zxing.BarcodeFormat.QR_CODE, 400, 400)
        val pixels = IntArray(400 * 400) { i -> if (matrix[i % 400, i / 400]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        val decoded = com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(
            com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(400, 400, pixels)))).text
        assertEquals(uri, decoded)
        openEntry()
        click(R.id.editButton)
        onUi { editor(activity.getString(R.string.field_title)).findViewById<EditText>(R.id.fieldInput).setText("Unsaved QR title") }
        click(R.id.menuButton)
        clickPopupText(activity.getString(if (Build.VERSION.SDK_INT >= 34) R.string.totp_passkey_scan else R.string.totp_label))
        val field = MainActivity::class.java.getDeclaredField("qrScanner").apply { isAccessible = true }
        await { (field.get(activity) as? QrScannerDialog)?.isShowing == true }
        val result = QrScannerDialog::class.java.getDeclaredMethod("handleResult", String::class.java).apply { isAccessible = true }
        onUi {
            val scanner = field.get(activity) as QrScannerDialog
            assertTrue(scanner.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            result.invoke(scanner, "https://example.org")
            assertTrue(scanner.isShowing)
            assertTrue(descendants(activity.findViewById(R.id.content)).filterIsInstance<EditableEntryFieldView>()
                .none { it.findViewById<TextView>(R.id.fieldLabel).text.toString() == "otp" })
            result.invoke(scanner, decoded)
            assertFalse(scanner.isShowing)
            val input = editor("otp").findViewById<EditText>(R.id.fieldInput)
            assertEquals(uri, input.text.toString())
            assertNotNull(input.transformationMethod)
            assertEquals("Unsaved QR title", editor(activity.getString(R.string.field_title)).findViewById<EditText>(R.id.fieldInput).text.toString())
        }
        click(R.id.menuButton)
        clickPopupText(activity.getString(if (Build.VERSION.SDK_INT >= 34) R.string.totp_passkey_scan else R.string.totp_label))
        await { (field.get(activity) as? QrScannerDialog)?.isShowing == true }
        onUi { (field.get(activity) as QrScannerDialog).cancel() }
        onUi { assertEquals(uri, editor("otp").findViewById<EditText>(R.id.fieldInput).text.toString()) }
        click(R.id.saveButton)
        await { activity.findViewById<ImageButton>(R.id.saveButton).visibility == View.GONE }
        val saved = repository.database.value!!.getEntryBy { uuid == entryId }!!.fields["otp"]!!
        assertTrue(saved is EntryValue.Encrypted)
        assertEquals(uri, saved.content)
    }

    @Test fun editorQrScannerRoutesFidoToAndroidWithoutImportingTotp() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val code = "FIDO:/123456789012345678901234567890"
        val probe = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) = Unit
        }
        assumeTrue("No compatible FIDO system handler", FidoQr.launch(probe, code))
        val route = android.content.IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("FIDO")
        }
        val monitor = instrumentation.addMonitor(route, null, true)
        try {
            openEntry()
            click(R.id.editButton)
            click(R.id.menuButton)
            clickPopupText(activity.getString(R.string.totp_passkey_scan))
            val field = MainActivity::class.java.getDeclaredField("qrScanner").apply { isAccessible = true }
            await { (field.get(activity) as? QrScannerDialog)?.isShowing == true }
            onUi {
                val scanner = field.get(activity) as QrScannerDialog
                val handle = QrScannerDialog::class.java.getDeclaredMethod("handleResult", String::class.java).apply { isAccessible = true }
                handle.invoke(scanner, code)
                assertFalse(scanner.isShowing)
                assertFalse(descendants(activity.findViewById(R.id.content)).filterIsInstance<EditableEntryFieldView>()
                    .any { it.findViewById<TextView>(R.id.fieldLabel).text == "otp" })
            }
            assertEquals(1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
            PasskeyEditorRequests.clear()
        }
    }

    @Test fun conflictWarningUpdatesAboveListsAndOpensResolution() {
        onUi { assertEquals(View.GONE, activity.findViewById<View>(R.id.syncConflictWarning).visibility) }
        val before = repository.database.value!!
        val original = before.getEntryBy { uuid == entryId }!!
        val remote = Kdbx.putEntry(before, folderId, original.copy(fields = original.fields +
            ("Password" to EntryValue.Encrypted(EncryptedValue.fromString("synthetic-remote-password")))))
        val file = File.createTempFile("warning-fixture-", ".kdbx", context.cacheDir)
        try {
            runBlocking {
                repository.mutate { db ->
                    val changedPassword = EntryValue.Encrypted(EncryptedValue.fromString("synthetic-local-password"))
                    val updated = Kdbx.edit(original, original.fields + ("Password" to changedPassword))
                    Kdbx.putEntry(db, folderId, updated)
                }
                Kdbx.write(remote, file)
                repository.import(file, "qa-fixture-password", null)
            }
        } finally { file.delete() }
        assertEquals("", repository.message.value)
        await { activity.findViewById<View>(R.id.syncConflictWarning)?.visibility == View.VISIBLE }
        onUi {
            val warning = activity.findViewById<Button>(R.id.syncConflictWarning)
            assertEquals(activity.getString(R.string.merge_conflicts_required), warning.text.toString())
            assertEquals(0, (warning.parent as ViewGroup).indexOfChild(warning))
        }
        screenshot("conflict-warning")
        await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text.toString() == "QA Folder" } }
        onUi { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>()
            .first { it.text.toString() == "QA Folder" }.parent.let { (it as View).parent as View }.performClick() }
        await { activity.findViewById<TextView>(R.id.header).text.toString() == "QA Folder" }
        onUi { assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.syncConflictWarning).visibility) }
        click(R.id.syncConflictWarning)
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.merge_resolve_title) }
        onUi {
            assertNull(activity.findViewById<View>(R.id.syncConflictWarning))
            descendants(activity.findViewById(R.id.content)).filterIsInstance<android.widget.RadioButton>().first().performClick()
            descendants(activity.findViewById(R.id.content)).filterIsInstance<Button>()
                .single { it.text.toString() == activity.getString(R.string.merge_apply) }.performClick()
        }
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.ui_data_72) }
        click(R.id.navigateBack)
        await { activity.findViewById<TextView>(R.id.header).text.toString() == "QA Folder" }
        onUi { assertEquals(View.GONE, activity.findViewById<View>(R.id.syncConflictWarning).visibility) }
        assertFalse(repository.store.preferences.getBoolean("conflict", false))
    }

    @Test fun applicationFieldShowsInstalledAppAndKeepsSignatureInEditorOnly() {
        runBlocking {
            repository.mutate { db ->
                val entry = db.getEntryBy { uuid == entryId }!!
                Kdbx.putEntry(db, folderId, Kdbx.edit(entry, entry.fields + mapOf(
                    "AndroidApp" to EntryValue.Plain(context.packageName),
                    "AndroidApp Signature" to EntryValue.Plain("synthetic-signature"))))
            }
        }
        openEntry()
        onUi {
            val rows = descendants(activity.findViewById(R.id.content)).filterIsInstance<EntryFieldView>()
            assertFalse(rows.any { it.findViewById<TextView>(R.id.fieldLabel).text.toString() == "AndroidApp Signature" })
            val app = rows.first { it.findViewById<TextView>(R.id.fieldLabel).text.toString() == "AndroidApp" }
            assertEquals(context.packageManager.getApplicationLabel(context.applicationInfo).toString(),
                app.findViewById<TextView>(R.id.fieldValue).text.toString())
            assertEquals(View.VISIBLE, app.findViewById<View>(R.id.applicationIcon).visibility)
            assertEquals(View.GONE, app.findViewById<View>(R.id.copyField).visibility)
        }
        screenshot("record-application")
        click(R.id.editButton)
        onUi {
            assertEquals("synthetic-signature", editor("AndroidApp Signature").findViewById<EditText>(R.id.fieldInput).text.toString())
            assertEquals(context.packageName, editor("AndroidApp").findViewById<EditText>(R.id.fieldInput).text.toString())
        }
    }

    @Test fun applicationFieldLaunchesAppAndFallsBackForMissingPackage() {
        var launched: Intent? = null
        var copied: String? = null
        onUi {
            val launchContext = object : ContextWrapper(activity) {
                override fun startActivity(intent: Intent) { launched = intent }
            }
            val installed = EntryFieldView(launchContext, "AndroidApp", EntryValue.Plain(context.packageName), false,
                { copied = it }, isApplication = true)
            installed.getChildAt(0).performClick()
            assertEquals(context.packageName, launched?.component?.packageName)
            assertNull(copied)
            val missingPackage = "app.keyra.nonexistent.synthetic"
            val missing = EntryFieldView(launchContext, "AndroidApp", EntryValue.Plain(missingPackage), false,
                { copied = it }, isApplication = true)
            assertEquals(missingPackage, missing.findViewById<TextView>(R.id.fieldValue).text.toString())
            assertEquals(View.GONE, missing.findViewById<View>(R.id.applicationIcon).visibility)
            assertEquals(View.VISIBLE, missing.findViewById<View>(R.id.copyField).visibility)
            missing.findViewById<View>(R.id.copyField).performClick()
            assertEquals(missingPackage, copied)
        }
    }

    @Test fun aboutShowsInstalledIdentityAndOfflineLicense() {
        click(R.id.menuButton)
        clickPopupText(activity.getString(R.string.ui_settings_71))
        onUi {
            descendants(activity.findViewById(R.id.content)).filterIsInstance<Button>()
                .first { it.text.toString().startsWith(activity.getString(R.string.about_title)) }.performClick()
        }
        instrumentation.waitForIdleSync()
        val root = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        for (value in listOf(context.packageName, "${info.versionName} (${info.longVersionCode})",
            context.getString(R.string.app_developer_name), context.getString(R.string.app_license_spdx))) {
            assertTrue("Missing public app information: $value", root.findAccessibilityNodeInfosByText(value).isNotEmpty())
        }
        clickPopupText(activity.getString(R.string.about_licenses))
        clickPopupText("GPL-3.0.txt")
        assertTrue("GPL must be readable offline", requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
            .findAccessibilityNodeInfosByText("GNU GENERAL PUBLIC LICENSE").isNotEmpty())
    }

    @Test fun editorAndGeneratorApplyNumericPasswordAndSaveToKdbx() {
        openEntry(); click(R.id.editButton)
        await { activity.findViewById<ImageButton>(R.id.saveButton).visibility == View.VISIBLE }
        onUi {
            assertNull(activity.findViewById<View>(R.id.copyField))
            val input = editor(activity.getString(R.string.field_password)).findViewById<EditText>(R.id.fieldInput)
            assertEquals("*".repeat(password.length), input.transformationMethod.getTransformation(input.text, input).toString())
        }
        screenshot("editor")
        onUi { editor(activity.getString(R.string.field_password)).findViewById<ImageButton>(R.id.generateField).performClick() }
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.password_generator) }
        onUi {
            val content = activity.findViewById<ViewGroup>(R.id.content)
            val checks = descendants(content).filterIsInstance<ToggleButton>()
            checks[0].isChecked = false; checks[1].isChecked = false; checks[2].isChecked = true; checks[3].isChecked = false
            descendants(content).filterIsInstance<EditText>().single { it.isShown }.setText("12")
            assertTrue(activity.findViewById<ImageButton>(R.id.saveButton).isEnabled)
            val preview = descendants(content).filterIsInstance<EntryFieldView>().single()
            preview.findViewById<ImageButton>(R.id.toggleField).performClick()
            val generated = preview.findViewById<TextView>(R.id.fieldValue).text.toString()
            assertEquals(12, generated.length); assertTrue(generated.all(Char::isDigit))
        }
        screenshot("generator")
        onUi {
            val preview = descendants(activity.findViewById(R.id.content)).filterIsInstance<EntryFieldView>().single()
            preview.findViewById<ImageButton>(R.id.copyField).performClick()
            assertEquals(preview.findViewById<TextView>(R.id.fieldValue).text.toString(), context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        }
        click(R.id.saveButton)
        onUi {
            val generated = editor(activity.getString(R.string.field_password)).findViewById<EditText>(R.id.fieldInput).text.toString()
            assertEquals(12, generated.length); assertTrue(generated.all(Char::isDigit))
        }
        click(R.id.saveButton)
        await { activity.findViewById<ImageButton>(R.id.saveButton).visibility == View.GONE }
        val db = repository.database.value!!
        val persisted = Kdbx.read(repository.store.local, db.credentials).getEntryBy { uuid == entryId }!!
        assertEquals(12, persisted.fields.password!!.content.length)
        assertTrue(persisted.fields.password!!.content.all(Char::isDigit))
        assertTrue(persisted.history.isNotEmpty())
    }

    @Test fun invalidGeneratorCannotApplyAndBackPreservesDraftPassword() {
        openEntry(); click(R.id.editButton)
        onUi { editor(activity.getString(R.string.field_password)).findViewById<ImageButton>(R.id.generateField).performClick() }
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.password_generator) }
        onUi {
            descendants(activity.findViewById(R.id.content)).filterIsInstance<ToggleButton>().forEach { it.isChecked = false }
            assertFalse(activity.findViewById<ImageButton>(R.id.saveButton).isEnabled)
        }
        click(R.id.navigateBack)
        onUi { assertEquals(password, editor(activity.getString(R.string.field_password)).findViewById<EditText>(R.id.fieldInput).text.toString()) }
    }

    @Test fun rotationPreservesEditorAndCancelDoesNotWrite() {
        openEntry(); click(R.id.editButton)
        onUi { editor(activity.getString(R.string.field_login)).findViewById<EditText>(R.id.fieldInput).setText("draft-only-user") }
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        try {
            onUi { activity.recreate() }
            activity = instrumentation.waitForMonitorWithTimeout(monitor, 8_000) as MainActivity
            await { descendants(activity.findViewById(R.id.content)).filterIsInstance<EditableEntryFieldView>().isNotEmpty() }
            onUi { assertEquals("draft-only-user", editor(activity.getString(R.string.field_login)).findViewById<EditText>(R.id.fieldInput).text.toString()) }
        } finally { instrumentation.removeMonitor(monitor) }
        // Exercise system Back (including the API 36 dispatcher path), not just the toolbar.
        onUi { WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        await { ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        clickPopupText(activity.getString(R.string.discard))
        await { activity.findViewById<ImageButton>(R.id.saveButton).visibility == View.GONE }
        assertEquals("qa-user", repository.database.value!!.getEntryBy { uuid == entryId }!!.fields.userName!!.content)
    }

    @Test fun lockingDiscardsEditorAndGeneratorState() {
        openEntry(); click(R.id.editButton)
        onUi { editor(activity.getString(R.string.field_password)).findViewById<ImageButton>(R.id.generateField).performClick() }
        onUi { repository.lock() }
        await { activity.findViewById<ImageButton>(R.id.saveButton).visibility == View.GONE && activity.findViewById<ImageButton>(R.id.menuButton).visibility == View.GONE }
        screenshot("unlock")
        runBlocking { repository.unlock("qa-fixture-password", null) }
        await { activity.findViewById<ImageButton>(R.id.addButton).visibility == View.VISIBLE }
        assertTrue(onUiValue { descendants(activity.findViewById(R.id.content)).none { it is EditableEntryFieldView || it is PasswordGeneratorView } })
    }

    @Test fun welcomeFormsNavigateWithoutOpeningExternalSources() {
        onUi { activity.finish() }
        instrumentation.waitForIdleSync()
        val fixtureId = UUID.randomUUID().toString()
        val sandbox = object : ContextWrapper(context) {
            override fun getFilesDir() = File(context.cacheDir, "welcome-$fixtureId").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences("welcome-$fixtureId-$name", mode)
        }
        val emptyRepository = VaultRepository(sandbox)
        KeyraApp::class.java.getDeclaredField("repository").apply { isAccessible = true }.set(app, emptyRepository)
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        await { descendants(activity.findViewById(R.id.content)).any { it is WelcomeView } }
        screenshot("welcome")
        clickPopupText(activity.getString(R.string.ui_create_a_new_database_214))
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.ui_new_database_216) }
        screenshot("create")
        click(R.id.navigateBack)
        clickPopupText(activity.getString(R.string.ui_open_an_existing_database_215))
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.ui_open_database_222) }
        screenshot("sources")
        onUi {
            descendants(activity.findViewById(R.id.content)).filterIsInstance<android.widget.Button>()
                .first { it.text.toString().startsWith(activity.getString(R.string.webdav_name)) }.performClick()
        }
        await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.webdav_name) }
        screenshot("webdav")
        emptyRepository.lock()
    }

    @Test fun autofillPickerBrowsesFoldersSearchesAndSavesBinding() {
        onUi { activity.finish() }
        instrumentation.waitForIdleSync()
        val autofillId = onUiValue { EditText(context).autofillId }
        val certificate = packageCertificate(context.packageManager, context.packageName)
        val token = FillRequests.put(FillTarget(autofillId, null, context.packageName, null,
            certificate, System.currentTimeMillis() + 120_000, chooseInApp = true))
        try {
            activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
                .putExtra("fillToken", token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            await { activity.findViewById<View>(R.id.headerSearch).visibility == View.VISIBLE }
            click(R.id.closeSearch)
            await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.autofill_select_entry) }
            assertEquals(View.GONE, onUiValue { activity.findViewById<View>(R.id.addButton).visibility })
            assertEquals(View.GONE, onUiValue { activity.findViewById<View>(R.id.menuButton).visibility })
            await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text.toString() == "QA Folder" } }
            clickPopupText("QA Folder")
            await { activity.findViewById<TextView>(R.id.header).text.toString() == "QA Folder" }
            click(R.id.navigateBack)
            await { activity.findViewById<TextView>(R.id.header).text.toString() == activity.getString(R.string.autofill_select_entry) }
            click(R.id.searchButton)
            onUi { activity.findViewById<EditText>(R.id.headerSearch).setText("no-such-entry") }
            await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.visibility == View.VISIBLE && it.text.toString() == activity.getString(R.string.search_empty) } }
            onUi { activity.findViewById<EditText>(R.id.headerSearch).setText("UI Synthetic") }
            await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text.toString() == "UI Synthetic Entry" } }
            screenshot("autofill-picker-search")
            assertNull(repository.database.value!!.getEntryBy { uuid == entryId }!!.fields["AndroidApp"])
            clickPopupText("UI Synthetic Entry")
            await { activity.isFinishing }
            val saved = repository.database.value!!.getEntryBy { uuid == entryId }!!
            assertEquals(context.packageName, saved.fields["AndroidApp"]?.content)
            assertEquals(certificate, saved.fields["AndroidApp Signature"]?.content)
            assertEquals("https://example.test", saved.fields.url?.content)
            assertEquals(password, saved.fields.password?.content)
            assertNull(FillRequests.get(token))
        } finally { FillRequests.remove(token) }
    }

    @Test fun returningFromEntryRestoresSearchQueryAndResults() {
        click(R.id.searchButton)
        onUi { activity.findViewById<EditText>(R.id.headerSearch).setText("Synthetic") }
        fun awaitResults() {
            await {
                activity.findViewById<View>(R.id.headerSearch).visibility == View.VISIBLE &&
                    descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>()
                        .any { it.text.toString() == "UI Synthetic Entry" }
            }
            onUi { assertEquals("Synthetic", activity.findViewById<EditText>(R.id.headerSearch).text.toString()) }
        }
        awaitResults()
        for (systemBack in listOf(false, true)) {
            onUi {
                val title = descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>()
                    .first { it.text.toString() == "UI Synthetic Entry" }
                ((title.parent as View).parent as View).performClick()
            }
            await { activity.findViewById<ImageButton>(R.id.editButton).visibility == View.VISIBLE }
            click(R.id.editButton)
            click(R.id.navigateBack)
            await { activity.findViewById<ImageButton>(R.id.editButton).visibility == View.VISIBLE }
            if (systemBack) {
                await { ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            } else click(R.id.navigateBack)
            awaitResults()
        }
        click(R.id.closeSearch)
        onUi {
            assertEquals(View.GONE, activity.findViewById<View>(R.id.headerSearch).visibility)
            assertEquals("", activity.findViewById<EditText>(R.id.headerSearch).text.toString())
        }
    }

    @Test fun returningFromEntryRestoresSearchScrollAndNewSearchStartsAtTop() {
        runBlocking {
            repository.mutate { db -> db.modifyContent {
                copy(group = group.copy(entries = group.entries + (0 until 60).map { index ->
                    Entry(UUID.randomUUID(), fields = EntryFields.of("Title" to EntryValue.Plain("Scroll item $index")))
                }))
            } }
        }
        click(R.id.searchButton)
        onUi { activity.findViewById<EditText>(R.id.headerSearch).setText("Scroll item") }
        fun results() = descendants(activity.findViewById(R.id.content))
            .filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
        await { (results().adapter as RowsAdapter).currentList.size == 60 }
        onUi { WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.ime()) }
        await { ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        onUi { (results().layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(20, -17) }
        await { (results().layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition() == 20 }
        val offset = onUiValue {
            val recycler = results()
            val layout = recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
            val top = layout.getDecoratedTop(layout.findViewByPosition(20)!!) - recycler.paddingTop
            recycler.findViewHolderForAdapterPosition(21)!!.itemView.performClick()
            top
        }
        await { activity.findViewById<ImageButton>(R.id.editButton).visibility == View.VISIBLE }
        click(R.id.navigateBack)
        await {
            val recycler = results()
            val layout = recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
            layout.findFirstVisibleItemPosition() == 20 &&
                layout.findViewByPosition(20)?.let { layout.getDecoratedTop(it) - recycler.paddingTop == offset } == true
        }
        onUi { assertEquals("Scroll item", activity.findViewById<EditText>(R.id.headerSearch).text.toString()) }
        click(R.id.closeSearch)
        click(R.id.searchButton)
        onUi { activity.findViewById<EditText>(R.id.headerSearch).setText("Scroll item") }
        await { (results().adapter as RowsAdapter).currentList.size == 60 }
        await { (results().layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition() == 0 }
    }

    @Test fun folderScrollSurvivesEntryAndParentNavigation() {
        runBlocking {
            repository.mutate { db -> db.modifyContent {
                copy(group = Kdbx.replaceGroup(group, folderId) { folder ->
                    folder.copy(entries = folder.entries + (0 until 60).map { index ->
                        Entry(UUID.randomUUID(), fields = EntryFields.of("Title" to EntryValue.Plain("Folder item $index")))
                    })
                })
            } }
        }
        fun openFolder() {
            await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text.toString() == "QA Folder" } }
            onUi {
                val title = descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().first { it.text.toString() == "QA Folder" }
                ((title.parent as View).parent as View).performClick()
            }
            await { activity.findViewById<TextView>(R.id.header).text.toString() == "QA Folder" }
        }
        fun results() = descendants(activity.findViewById(R.id.content))
            .filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
        openFolder()
        await { (results().adapter as RowsAdapter).currentList.size == 61 }
        onUi { (results().layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(20, -17) }
        await { (results().layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition() == 20 }
        val offset = onUiValue {
            val recycler = results()
            val layout = recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
            val top = layout.getDecoratedTop(layout.findViewByPosition(20)!!) - recycler.paddingTop
            recycler.findViewHolderForAdapterPosition(21)!!.itemView.performClick()
            top
        }
        await { activity.findViewById<ImageButton>(R.id.editButton).visibility == View.VISIBLE }
        click(R.id.navigateBack)
        fun awaitRestoredScroll() {
            await {
                val recycler = results()
                val layout = recycler.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
                layout.findFirstVisibleItemPosition() == 20 &&
                    layout.findViewByPosition(20)?.let { layout.getDecoratedTop(it) - recycler.paddingTop == offset } == true
            }
            onUi { assertEquals(View.GONE, activity.findViewById<View>(R.id.headerSearch).visibility) }
        }
        awaitRestoredScroll()
        click(R.id.navigateBack)
        await { (results().layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition() == 0 }
        openFolder()
        awaitRestoredScroll()
    }

    @Test fun typingInEditorKeepsVaultOpenUntilUserStops() {
        openEntry()
        click(R.id.editButton)
        onUi {
            editor(activity.getString(R.string.field_login)).findViewById<EditText>(R.id.fieldInput).requestFocus()
            repository.store.preferences.edit().putInt("lockSeconds", 1).commit()
            repository.lockTimeoutChanged()
        }
        repeat(5) {
            Thread.sleep(350)
            onUi {
                assertNotNull(repository.database.value)
                editor(activity.getString(R.string.field_login)).findViewById<EditText>(R.id.fieldInput).append("x")
            }
            instrumentation.waitForIdleSync()
        }
        onUi {
            assertNotNull(repository.database.value)
            assertEquals(View.VISIBLE, activity.findViewById<ImageButton>(R.id.saveButton).visibility)
        }
        await { repository.database.value == null }
    }

    @Test fun selectedTotpSuggestionGeneratesCurrentCodeAndCanBeSelectedAgain() {
        val uri = "otpauth://totp/Example?secret=JBSWY3DPEHPK3PXP&period=1&digits=6"
        val certificate = packageCertificate(context.packageManager, context.packageName)
        runBlocking {
            repository.mutate { db ->
                val entry = db.getEntryBy { uuid == entryId }!!
                Kdbx.putEntry(db, folderId, Kdbx.edit(entry, entry.fields + mapOf(
                    Totp.FIELD to EntryValue.Encrypted(EncryptedValue.fromString(uri)),
                    "AndroidApp" to EntryValue.Plain(context.packageName),
                    "AndroidApp Signature" to EntryValue.Plain(certificate))))
            }
        }
        val otpId = onUiValue { EditText(context).autofillId }
        val token = FillRequests.put(FillTarget(null, null, context.packageName, null, certificate,
            System.currentTimeMillis() + 120_000, chooseInApp = true, otp = listOf(otpId), entryId = entryId))
        try {
            val settings = Totp.parse(uri)!!
            onUi {
                val before = settings.codeAt(System.currentTimeMillis()).value
                MainActivity::class.java.getDeclaredMethod("chooseAutofill", String::class.java)
                    .apply { isAccessible = true }.invoke(activity, token)
                val after = settings.codeAt(System.currentTimeMillis()).value
                val result = android.app.Activity::class.java.getDeclaredField("mResultData")
                    .apply { isAccessible = true }.get(activity) as Intent
                @Suppress("DEPRECATION")
                val dataset = result.getParcelableExtra<android.service.autofill.Dataset>(android.view.autofill.AutofillManager.EXTRA_AUTHENTICATION_RESULT)!!
                @Suppress("UNCHECKED_CAST")
                val values = android.service.autofill.Dataset::class.java.getDeclaredMethod("getFieldValues")
                    .invoke(dataset) as List<android.view.autofill.AutofillValue>
                val code = values.single().textValue.toString()
                assertTrue(code == before || code == after)
                assertTrue(code.matches(Regex("[0-9]{6}")))
                if (Build.VERSION.SDK_INT >= 31) {
                    assertTrue(result.getBooleanExtra(android.view.autofill.AutofillManager.EXTRA_AUTHENTICATION_RESULT_EPHEMERAL_DATASET, false))
                }
                assertNotNull(FillRequests.get(token))
            }
        } finally { FillRequests.remove(token) }
    }

    private fun openFolder() {
        await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text.toString() == "QA Folder" } }
        onUi { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().first { it.text.toString() == "QA Folder" }.parent.let { (it as View).parent as View }.performClick() }
        await { activity.findViewById<TextView>(R.id.header).text.toString() == "QA Folder" }
    }

    private fun openEntry() {
        openFolder()
        await { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().any { it.text.toString() == "UI Synthetic Entry" } }
        onUi { descendants(activity.findViewById(R.id.content)).filterIsInstance<TextView>().first { it.text.toString() == "UI Synthetic Entry" }.parent.let { (it as View).parent as View }.performClick() }
        await { activity.findViewById<ImageButton>(R.id.editButton).visibility == View.VISIBLE }
    }

    private fun editor(label: String) = descendants(activity.findViewById(R.id.content)).filterIsInstance<EditableEntryFieldView>()
        .first { it.findViewById<TextView>(R.id.fieldLabel).text.toString() == label }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun click(id: Int) { onUi { activity.findViewById<View>(id).performClick() }; instrumentation.waitForIdleSync() }
    private fun onUi(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun <T> onUiValue(block: () -> T): T {
        val value = AtomicReference<T>(); onUi { value.set(block()) }; return value.get()
    }
    private fun await(check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline) { if (onUiValue(check)) return; Thread.sleep(50) }
        assertTrue("UI condition timed out", onUiValue(check))
    }
    private fun clickPopupText(text: String, optional: Boolean = false) {
        val deadline = System.currentTimeMillis() + if (optional) 500 else 4_000
        while (System.currentTimeMillis() < deadline) {
            val nodes = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            fun walk(node: android.view.accessibility.AccessibilityNodeInfo) {
                if (node.text?.toString()?.equals(text, ignoreCase = true) == true) nodes += node
                repeat(node.childCount) { node.getChild(it)?.let(::walk) }
            }
            instrumentation.uiAutomation.rootInActiveWindow?.let(::walk)
            for (node in nodes.filter { it.text?.toString()?.equals(text, ignoreCase = true) == true }) {
                var target: android.view.accessibility.AccessibilityNodeInfo? = node
                while (target != null) {
                    if (target.isClickable && target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                        instrumentation.waitForIdleSync(); return
                    }
                    target = target.parent
                }
                if (node.isEnabled) {
                    val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                    if (!bounds.isEmpty) {
                        val now = android.os.SystemClock.uptimeMillis()
                        val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                        val up = android.view.MotionEvent.obtain(now, now + 50, android.view.MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                        instrumentation.sendPointerSync(down); instrumentation.sendPointerSync(up)
                        down.recycle(); up.recycle(); instrumentation.waitForIdleSync(); return
                    }
                }
            }
            Thread.sleep(50)
        }
        if (!optional) fail("Popup item not found: $text")
    }
    private fun screenshot(name: String) {
        onUi { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        try {
            instrumentation.waitForIdleSync(); Thread.sleep(800)
            val image = instrumentation.uiAutomation.takeScreenshot() ?: return
            val directory = File(context.getExternalFilesDir(null), "ui-report").apply { mkdirs() }
            File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
        } finally { onUi { activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    }
}
