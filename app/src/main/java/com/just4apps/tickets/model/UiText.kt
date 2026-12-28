package com.just4apps.tickets.model

/** A text for the user, in the language of the device */
data class UiText(val id: Int, val args: List<Any> = emptyList()) {
    constructor(id: Int, vararg args: Any) : this(id, args.toList())
}

/** A problem to show to the user */
open class UserError(val text: UiText) : Exception("message ${text.id} ${text.args}") {
    constructor(id: Int, vararg args: Any) : this(UiText(id, args.toList()))
}
