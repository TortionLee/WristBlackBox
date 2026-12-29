package app.wristblackbox.wear.complication

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import app.wristblackbox.core.model.RecordingMode
import app.wristblackbox.wear.R
import app.wristblackbox.wear.WristBlackBoxWearApp
import app.wristblackbox.wear.ui.WearMainActivity

class WbbComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        return buildData(type, "대기", null)
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val snap = (applicationContext as? WristBlackBoxWearApp)?.segmentRepository?.snapshot?.value
        val shortLabel = when {
            snap != null && snap.isRecording && snap.isOffWristWaiting -> "착용대기"
            snap != null && snap.isRecording && snap.recordingMode == RecordingMode.EVENT_TRIGGERED -> "감시"
            snap != null && snap.isRecording -> "녹음"
            else -> "대기"
        }
        val tapIntent = Intent(this, WearMainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            1001,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return buildData(request.complicationType, shortLabel, pendingIntent)
    }

    private fun buildData(
        type: ComplicationType,
        label: String,
        tapAction: PendingIntent?
    ): ComplicationData? {
        val monoImage = MonochromaticImage.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat_recording_dot)
        ).build()

        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
                text = PlainComplicationText.Builder(label).build(),
                contentDescription = PlainComplicationText.Builder("리스트 블랙박스 $label").build()
            )
                .setMonochromaticImage(monoImage)
                .setTapAction(tapAction)
                .build()

            ComplicationType.MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(
                monochromaticImage = monoImage,
                contentDescription = PlainComplicationText.Builder("리스트 블랙박스 $label").build()
            )
                .setTapAction(tapAction)
                .build()

            else -> null
        }
    }
}
