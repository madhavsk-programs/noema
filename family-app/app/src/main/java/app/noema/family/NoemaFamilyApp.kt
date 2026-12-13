package app.noema.family

import android.app.Application
import app.noema.family.data.AppState
import app.noema.family.push.Push

class NoemaFamilyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Push.init(this)
        AppState.init(this)
    }
}
