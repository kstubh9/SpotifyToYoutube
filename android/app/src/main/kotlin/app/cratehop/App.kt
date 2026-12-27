package app.cratehop

import android.app.Application
import android.net.Uri
import app.cratehop.contract.Cratehop
import app.cratehop.engine.FileImport
import app.cratehop.engine.RealCratehop
import app.cratehop.matches.VersionSwaps
import app.cratehop.mood.LocalMoodSorter
import app.cratehop.spotify.ExportifyFiles
import app.cratehop.spotify.WebSpotify
import app.cratehop.ui.HasCratehop
import app.cratehop.web.Pages
import app.cratehop.ytm.WebYtmPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application(), HasCratehop {
    override lateinit var cratehop: Cratehop private set

    /** Not lazily: Android also starts the process just for a transfer or a sync, without any screen. */
    override fun onCreate() { super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); val files = ExportifyFiles(this)
        cratehop = RealCratehop(this, WebSpotify(this, scope), WebYtmPage(this, scope), mood = LocalMoodSorter(this), files = object : FileImport { override suspend fun read(uris: List<Uri>) = files.read(uris) }, swapper = VersionSwaps(), scope = scope, forgetPages = { Pages.forgetAll(this) })
    }
}
