package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable enum class Capability { TEXT, STREAMING, IMAGES, STRUCTURED_TOOLS, CANCELLATION, APPROVALS, STEERING, SESSION_HISTORY, IDEMPOTENT_RECOVERY, PHONE_BRIDGE }
@Serializable enum class CapabilityEvidence { VERIFIED, DECLARED, UNAVAILABLE }
@Serializable data class CapabilityFlag(val available: Boolean, val evidence: CapabilityEvidence = CapabilityEvidence.UNAVAILABLE, val reason: String? = null)
@Serializable data class AttachmentPolicy(
    val acceptedMimeTypes: Set<String> = emptySet(),
    val maxBytesPerFile: Long = ContractLimits.MAX_ATTACHMENT_BYTES,
    val maxFiles: Int = ContractLimits.MAX_ATTACHMENTS,
) {
    fun accepts(attachment: Attachment): Boolean = attachment.mimeType in acceptedMimeTypes && attachment.sizeBytes in 1..minOf(maxBytesPerFile, ContractLimits.MAX_ATTACHMENT_BYTES)
}
@Serializable data class CapabilitySnapshot(
    val connectionId: ConnectionId,
    val checkedAtEpochMillis: Long,
    val flags: Map<Capability, CapabilityFlag> = emptyMap(),
    val protocolVersions: Map<String, String> = emptyMap(),
    val attachmentPolicy: AttachmentPolicy = AttachmentPolicy(),
    val expiresAtEpochMillis: Long? = null,
) {
    fun supports(capability: Capability, nowEpochMillis: Long): Boolean =
        (expiresAtEpochMillis == null || nowEpochMillis < expiresAtEpochMillis) && flags[capability]?.let { it.available && it.evidence == CapabilityEvidence.VERIFIED } == true
}
