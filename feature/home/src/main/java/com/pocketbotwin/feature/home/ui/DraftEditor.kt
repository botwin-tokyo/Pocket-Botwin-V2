package com.pocketbotwin.feature.home.ui

/** The editor remains authoritative until its exact revision is durably acknowledged. */
data class DraftEditor(
    val text: String = "",
    val editRevision: Long = 0,
    val savedRevision: Long = 0,
    val failure: String? = null,
) {
    val dirty: Boolean get() = editRevision != savedRevision
    fun edit(value: String) = copy(text = value, editRevision = editRevision + 1, failure = null)
    fun acknowledge(revision: Long) = if (revision <= editRevision) copy(savedRevision = maxOf(savedRevision, revision), failure = null) else this
    fun fail(message: String) = copy(failure = message)
}
