package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

const val CONTRACT_VERSION = 1

/** Opaque identifiers never derive from a person's name or a mutable record title. */
private fun requireId(value: String) = require(value.isNotBlank() && value.length <= 200 && value.none { it.isISOControl() }) { "Invalid opaque identifier" }
@Serializable @JvmInline value class AssistantId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class ConnectionId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class NodeId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class ConversationId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class MessageId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class RequestId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class RunId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class ActionId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class RecordId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class AttachmentId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class SecretRef(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class SpeechProfileId(val value: String) { init { requireId(value) } }
@Serializable @JvmInline value class DeviceId(val value: String) { init { requireId(value) } }

@Serializable
data class AssistantProfile(
    val id: AssistantId = AssistantId("local-assistant"),
    val displayName: String = "Agent",
    val avatarRef: String? = null,
    val revision: Long = 0,
)

@Serializable enum class HomeChatTarget { CHAT_SERVER, AGENT_DOTS }
@Serializable enum class NavigationLabelLanguage { JAPANESE, CHINESE_SIMPLIFIED }
@Serializable enum class ThemeMode { LIGHT, DARK, SYSTEM, EVA_UNIT_01, EVA_UNIT_02, EVA_UNIT_03 }
@Serializable data class DateTimePreferences(val use24HourTime: Boolean = true, val timeZoneId: String = "UTC", val firstDayOfWeek: Int = 1)
@Serializable data class AccessibilityPreferences(val reduceMotion: Boolean = false, val announceResponses: Boolean = true)
@Serializable data class Preferences(
    val theme: ThemeMode = ThemeMode.LIGHT,
    val homeChatTarget: HomeChatTarget = HomeChatTarget.CHAT_SERVER,
    val dateTime: DateTimePreferences = DateTimePreferences(),
    val accessibility: AccessibilityPreferences = AccessibilityPreferences(),
    val navigationLabelLanguage: NavigationLabelLanguage = NavigationLabelLanguage.JAPANESE,
)
@Serializable enum class ConnectionMode { HERMES, DIRECT, COMPANION, DOTS }
@Serializable data class EndpointIdentity(val origin: String, val pathScope: String = "/", val remoteProfile: String? = null)
@Serializable data class ModelConfig(val protocol: String, val model: String? = null)
@Serializable data class ConnectionProfile(
    val id: ConnectionId,
    val displayLabel: String,
    val mode: ConnectionMode,
    val endpointIdentity: EndpointIdentity,
    val modelConfig: ModelConfig,
    val secretRef: SecretRef? = null,
    val revision: Long = 0,
)
@Serializable enum class ConnectionStatus { NOT_CONFIGURED, CONNECTING, CONNECTED, OFFLINE, CONNECTION_ERROR }
@Serializable data class ConnectionHealth(
    val status: ConnectionStatus = ConnectionStatus.NOT_CONFIGURED,
    val lastVerifiedAtEpochMillis: Long? = null,
    val stale: Boolean = true,
    val error: AppError? = null,
)
/** Full tuple is mandatory: a remote session string is never globally unique. */
@Serializable data class SessionMapping(
    val localConversationId: ConversationId,
    val connectionId: ConnectionId,
    val nodeId: NodeId,
    val remoteProfile: String,
    val remoteSessionId: String,
) {
    init { requireId(remoteProfile); requireId(remoteSessionId) }
    /** Structured tuple, never ambiguous separator concatenation or session ID alone. */
    val remoteIdentity: RemoteSessionIdentity get() = RemoteSessionIdentity(nodeId, remoteProfile, remoteSessionId)
}
@Serializable data class RemoteSessionIdentity(val nodeId: NodeId, val remoteProfile: String, val remoteSessionId: String) {
    init { requireId(remoteProfile); requireId(remoteSessionId) }
}
