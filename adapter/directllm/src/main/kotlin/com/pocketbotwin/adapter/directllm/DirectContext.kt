package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.model.ConversationId
import com.pocketbotwin.core.model.MessageRole
import com.pocketbotwin.core.model.RequestId

/** Only the caller-selected conversation text enters direct requests. No repository enumeration. */
data class DirectContextMessage(val role: MessageRole, val text: String)
fun interface DirectContextSource {
    /** Exclude the current request, which the adapter appends exactly once. */
    suspend fun history(conversationId: ConversationId, excludingRequestId: RequestId): List<DirectContextMessage>
}
data class DirectContextSelection(val messages: List<DirectContextMessage>, val omittedMessages: Int)

/** Whole old messages are dropped; current user text is never silently shortened. */
class BoundedDirectContext(val maxMessages: Int = 20, val maxUtf8Bytes: Int = 24_000) {
    init { require(maxMessages in 1..100); require(maxUtf8Bytes in 256..100_000) }
    fun select(history: List<DirectContextMessage>, currentText: String): DirectContextSelection {
        require(currentText.isNotBlank()) { "Enter a message" }
        var bytes = currentText.toByteArray(Charsets.UTF_8).size
        require(bytes <= maxUtf8Bytes) { "Current message exceeds the configured context budget" }
        val selected = ArrayList<DirectContextMessage>()
        selected.add(DirectContextMessage(MessageRole.USER, currentText))
        for (message in history.asReversed()) {
            // Stored/imported content cannot introduce a provider system instruction.
            if (message.role == MessageRole.SYSTEM) continue
            if (selected.size >= maxMessages) break
            val size = message.text.toByteArray(Charsets.UTF_8).size
            if (size + bytes > maxUtf8Bytes) break
            selected.add(message)
            bytes += size
        }
        return DirectContextSelection(selected.asReversed(), history.size - selected.size + 1)
    }
    val description: String get() = "Sends up to $maxMessages recent text messages and $maxUtf8Bytes UTF-8 bytes. Older whole messages are omitted; the current message is never shortened. This is a byte budget, not a model-specific token estimate."
}
