package app.wristblackbox.core.transfer

import app.wristblackbox.core.model.TransferAck
import app.wristblackbox.core.model.TransferAckStatus
import app.wristblackbox.core.model.TransferManifest

sealed interface TransferState {
    data object Idle : TransferState
    data class Preparing(val requestId: String, val segmentIds: List<String>) : TransferState
    data class Streaming(val manifest: TransferManifest) : TransferState
    data class AwaitingAck(val manifest: TransferManifest) : TransferState
    data class Completed(val manifest: TransferManifest, val canDeleteSource: Boolean) : TransferState
    data class Failed(val requestId: String, val reason: String) : TransferState
}

/**
 * Source-protection state machine for watch-to-phone audio exports.
 * Original watch files are strictly LOCKED while in Preparing/Streaming/AwaitingAck,
 * and can NEVER be marked deletable unless a VERIFIED_OK ACK matches BOTH size and SHA-256.
 */
class TransferStateMachine(
    initialState: TransferState = TransferState.Idle
) {
    var state: TransferState = initialState
        private set

    fun startPreparing(requestId: String, segmentIds: List<String>) {
        require(segmentIds.isNotEmpty()) { "Cannot start transfer with empty segmentIds" }
        state = TransferState.Preparing(requestId, segmentIds)
    }

    fun startStreaming(manifest: TransferManifest) {
        val current = state
        check(current is TransferState.Preparing && current.requestId == manifest.requestId) {
            "Invalid transition to Streaming from $current"
        }
        state = TransferState.Streaming(manifest)
    }

    fun markSentAwaitingAck() {
        val current = state
        check(current is TransferState.Streaming) {
            "Invalid transition to AwaitingAck from $current"
        }
        state = TransferState.AwaitingAck(current.manifest)
    }

    fun handleAck(ack: TransferAck, deleteSourceRequested: Boolean): Boolean {
        val current = state
        if (current !is TransferState.AwaitingAck || current.manifest.requestId != ack.requestId) {
            return false
        }

        val manifest = current.manifest
        val isVerified = ack.status == TransferAckStatus.VERIFIED_OK &&
            ack.receivedBytes == manifest.sizeBytes &&
            ack.receivedSha256Hex.equals(manifest.sha256Hex, ignoreCase = true)

        state = if (isVerified) {
            TransferState.Completed(
                manifest = manifest,
                canDeleteSource = deleteSourceRequested
            )
        } else {
            TransferState.Failed(
                requestId = manifest.requestId,
                reason = ack.errorMessage ?: "ACK_VERIFICATION_FAILED:${ack.status}"
            )
        }
        return isVerified
    }

    fun fail(requestId: String, reason: String) {
        state = TransferState.Failed(requestId, reason)
    }

    fun lockedSegmentIds(): Set<String> = when (val s = state) {
        is TransferState.Preparing -> s.segmentIds.toSet()
        is TransferState.Streaming -> s.manifest.sourceSegmentIds.toSet()
        is TransferState.AwaitingAck -> s.manifest.sourceSegmentIds.toSet()
        else -> emptySet()
    }
}
