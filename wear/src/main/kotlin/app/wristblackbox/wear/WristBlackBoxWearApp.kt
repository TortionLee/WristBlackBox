package app.wristblackbox.wear

import android.app.Application
import app.wristblackbox.wear.recording.SegmentRepository

class WristBlackBoxWearApp : Application() {
    lateinit var segmentRepository: SegmentRepository
        private set

    override fun onCreate() {
        super.onCreate()
        segmentRepository = SegmentRepository(this)
    }
}
