package `in`.evorez.vault.app

import android.app.Application
import `in`.evorez.vault.app.security.AndroidCrypto

/**
 * Application class.  Deliberately tiny: it initialises the non-secret
 * preference holder and nothing else.  No analytics, no crash reporter, no
 * network initialisation of any kind.
 */
class EvorezApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AndroidCrypto.init(this)
    }
}
