package app.wristblackbox.mobile

import android.app.Application
import app.wristblackbox.mobile.data.BillingRepository
import app.wristblackbox.mobile.data.LocalClipStore
import app.wristblackbox.mobile.data.PhoneSyncClient

class WristBlackBoxMobileApp : Application() {
    lateinit var clipStore: LocalClipStore
        private set
    lateinit var syncClient: PhoneSyncClient
        private set
    lateinit var billingRepository: BillingRepository
        private set

    override fun onCreate() {
        super.onCreate()
        clipStore = LocalClipStore(this)
        syncClient = PhoneSyncClient(this, clipStore)
        billingRepository = BillingRepository(this)
    }
}
