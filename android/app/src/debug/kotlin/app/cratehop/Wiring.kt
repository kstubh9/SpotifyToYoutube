package app.cratehop

import android.app.Application
import app.cratehop.contract.Cratehop
import app.cratehop.ui.FakeCratehop

internal fun createCratehop(app: Application): Cratehop = FakeCratehop(live = true)
