package com.ispmanager.app.data

object AppStamp {
    private val suffix = Regex(""" \| ARAM-TEK \| (Created|Modified) by App \| [A-Za-z ]+ \| [0-9]{4}-[0-9]{2}-[0-9]{2}$""")
    fun original(value: String) = value.replace(suffix, "")
    fun mark(value: String, feature: String, modified: Boolean = false): String {
        val operation = if (modified) "Modified" else "Created"
        return original(value) + " | ARAM-TEK | $operation by App | $feature | " + java.time.LocalDate.now()
    }
}
