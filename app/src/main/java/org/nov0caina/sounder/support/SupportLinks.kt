package org.nov0caina.sounder.support

import android.content.Context
import org.nov0caina.sounder.util.openInBrowser

/**
 * Centralized external donation endpoints and browser launch helpers for Sounder.
 */
object SupportLinks {
    const val URL_KOFI = "https://ko-fi.com/nov0caina"
    const val URL_PAYPAL = "https://www.paypal.com/paypalme/nov0caina"

    fun openKofi(context: Context) {
        context.openInBrowser(URL_KOFI)
    }

    fun openPayPal(context: Context) {
        context.openInBrowser(URL_PAYPAL)
    }
}
