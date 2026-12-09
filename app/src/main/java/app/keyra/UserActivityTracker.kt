package app.keyra

import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.EditText
import androidx.appcompat.view.WindowCallbackWrapper

/** Includes dialog input and IME text commits, which Activity.onUserInteraction misses. */
internal fun Window.trackUserActivity(interaction: () -> Unit) {
    val original = callback ?: return
    val decor = decorView
    var input: EditText? = null
    var disposed = false
    val watcher = object : TextWatcher {
        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(text: Editable?) {
            val edited = input ?: return
            // Rebuilding a screen clears its old inputs too; those must not keep the vault open.
            decor.post {
                if (!disposed && input === edited && edited.isFocused && edited.isShown && edited.hasWindowFocus()) interaction()
            }
        }
    }
    fun watchFocus(view: View?) {
        val focused = view as? EditText
        if (input === focused) return
        input?.removeTextChangedListener(watcher)
        input = focused
        input?.addTextChangedListener(watcher)
    }
    val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, focused -> watchFocus(focused) }
    val tracking = object : WindowCallbackWrapper(original) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (!disposed && event.actionMasked != MotionEvent.ACTION_CANCEL) interaction()
            return super.dispatchTouchEvent(event)
        }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (!disposed && event.action == KeyEvent.ACTION_DOWN) interaction()
            return super.dispatchKeyEvent(event)
        }
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            if (!disposed) interaction()
            return super.dispatchGenericMotionEvent(event)
        }
        override fun dispatchKeyShortcutEvent(event: KeyEvent): Boolean {
            if (!disposed) interaction()
            return super.dispatchKeyShortcutEvent(event)
        }
    }
    callback = tracking
    decor.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
    watchFocus(decor.findFocus())
    decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { watchFocus(view.findFocus()) }
        override fun onViewDetachedFromWindow(view: View) {
            disposed = true
            watchFocus(null)
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
            view.removeOnAttachStateChangeListener(this)
            if (callback === tracking) callback = original
        }
    })
}
