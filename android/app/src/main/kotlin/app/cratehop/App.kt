package app.cratehop

import android.app.Application
import app.cratehop.contract.Cratehop
import app.cratehop.ui.HasCratehop

class App : Application(), HasCratehop {
    /** createCratehop: src/debug (sample data) and src/release (not wired yet). Replace the call with the real one and delete both files. */
    override val cratehop: Cratehop by lazy { createCratehop(this) }
}
