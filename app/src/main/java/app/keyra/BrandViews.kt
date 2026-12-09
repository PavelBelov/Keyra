package app.keyra

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Shared, localised introduction for entry points into the vault. */
internal fun Context.addBrandIntro(body: LinearLayout, caption: Int) {
    body.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_keyra)
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, LinearLayout.LayoutParams(dp(88), dp(88)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(24) })
    body.addView(TextView(this).apply {
        setText(R.string.app_name); textSize = 32f; gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(getColor(R.color.settings_text))
    }, LinearLayout.LayoutParams(-1, -2))
    body.addView(TextView(this).apply {
        text = L10n.text(this@addBrandIntro, caption); textSize = 16f; gravity = Gravity.CENTER
        setTextColor(getColor(R.color.settings_secondary))
        setPadding(0, dp(8), 0, dp(28))
    }, LinearLayout.LayoutParams(-1, -2))
}


internal fun Context.vaultPasswordInput() = EditText(this).apply {
    hint = L10n.text(this@vaultPasswordInput, R.string.field_password)
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    isSingleLine = true
    maskPasswordInput()
    isSaveEnabled = false
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
}

internal fun LinearLayout.addVaultAction(label: CharSequence): Button {
    val button = Button(context).apply {
        text = label
        isAllCaps = false
        backgroundTintList = null
        setBackgroundResource(R.drawable.bg_create_database)
        setTextColor(context.getColor(R.color.on_accent))
        textSize = 16f
    }
    addView(button, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(24) })
    button.minimumHeight = context.dp(64)
    return button
}

internal fun EditText.onPasswordSubmit(submit: () -> Unit) {
    setOnEditorActionListener { _, action, _ ->
        if (action == EditorInfo.IME_ACTION_GO) {
            submit()
            true
        } else false
    }
}

internal fun Context.vaultAuthBody(caption: Int) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    setPadding(context.dp(8), context.dp(24), context.dp(8), context.dp(24))
    addBrandIntro(this, caption)
}

internal fun LinearLayout.addVaultAuthBody(body: LinearLayout) {
    addView(ScrollView(context).apply {
        isFillViewport = true
        addView(body)
    }, LinearLayout.LayoutParams(-1, 0, 1f))
}
