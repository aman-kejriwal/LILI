package com.example.skydive.lily

/** Something Lily wants to touch, as it looks at the moment of touching it. */
data class Target(
    val label: String,
    val viewId: String = "",
    val packageName: String = "",
    val isPassword: Boolean = false,
    /** Name of the button around it, when that is what reacts. */
    val outerLabel: String = "",
)

enum class Risk {
    /** Runs at once. */
    SAFE,
    /** Needs an OK, unless the owner has allowed the task. */
    ASK,
    /** Might delete something, or can't be identified. Always needs its own OK. */
    ALWAYS_ASK,
}

/** Decides which phone actions run immediately and which need the owner's OK. */
object LilyPolicy {
    private fun words(vararg w: String) = Regex("(?<![a-z])(?:${w.joinToString("|")})(?![a-z])")

    private val deletes = words(
        "delete", "deleted", "remove", "erase", "wipe", "trash", "bin", "uninstall", "clear", "discard", "reset", "format",
        "overwrite", "replace", "empty", "unsend",
    )
    private val commits = words(
        "send", "buy", "pay", "order", "purchase", "checkout", "check out", "proceed", "place", "book", "reserve", "subscribe",
        "post", "publish", "share", "tweet", "reply", "comment", "transfer", "donate", "bid", "confirm", "submit", "agree",
        "accept", "allow", "grant", "authorize", "authorise", "approve", "install", "sign out", "log out", "logout",
        "deactivate", "block", "report", "unfollow", "unsubscribe", "call", "dial", "invite", "forward", "ok", "yes", "continue",
        "turn on", "turn off", "enable", "disable", "force stop", "activate", "use service",
    )
    private val searching = words("search", "find", "url", "address bar", "web address", "omnibox", "query", "location bar")

    /** Screens that hand out permissions, install apps or take payments. */
    private val guarded = listOf("permissioncontroller", "packageinstaller", "com.android.vending", "paisa", "walletnfcrel", "phonepe", "paytm")

    /** "sendButton" and "send_btn" both become "send b…", so the word rules see them. */
    private fun plain(text: String) =
        text.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().replace(Regex("[_\\-/.:]+"), " ")

    fun press(target: Target): Risk =
        if (target.outerLabel.isEmpty()) judge(target)
        else maxOf(judge(target), judge(target.copy(label = target.outerLabel)))

    private fun judge(target: Target): Risk {
        val name = plain(target.label)
        val id = plain(target.viewId.substringAfter(":id/"))
        return when {
            // Longer text is content such as a message preview or headline, not a button's name.
            name.length <= 120 && deletes.containsMatchIn(name) || deletes.containsMatchIn(id) -> Risk.ALWAYS_ASK
            name.isBlank() && id.isBlank() -> Risk.ALWAYS_ASK
            guarded.any { it in target.packageName } -> Risk.ASK
            name.length <= 60 && commits.containsMatchIn(name) || commits.containsMatchIn(id) -> Risk.ASK
            else -> Risk.SAFE
        }
    }

    /** Pressing Enter sends the message in many apps, so only search and address boxes skip the question. */
    fun submit(field: Target): Risk =
        if (searching.containsMatchIn(plain("${field.label} ${field.viewId.substringAfter(":id/")}"))) Risk.SAFE else Risk.ASK

    /** Whether pressing [target] just opens somewhere to type a search. */
    fun opensSearch(target: Target): Boolean = press(target) == Risk.SAFE && submit(target) == Risk.SAFE

    private val reaching = words("send", "reply", "forward", "call", "dial", "share", "post", "invite", "transfer", "pay")

    /** Whether pressing [target] sends something to someone, so the owner needs to see who. */
    fun reachesSomeone(target: Target): Boolean =
        listOf(target.label, target.outerLabel, target.viewId.substringAfter(":id/")).any { it.length <= 60 && reaching.containsMatchIn(plain(it)) }

    /** What is wrong with a link that names a phone number, or null. Codes such as *#06# control the phone or the SIM instead of calling anyone. */
    fun numberProblem(link: String): String? {
        val t = link.trim()
        val scheme = listOf("tel:", "smsto:").firstOrNull { t.startsWith(it, ignoreCase = true) } ?: return null
        val number = t.drop(scheme.length).substringBefore('?').replace("%2B", "+", ignoreCase = true).replace("%20", " ")
        return when {
            number.isEmpty() -> null
            Regex("[*#]|%2A|%23", RegexOption.IGNORE_CASE).containsMatchIn(number) -> "Lily never opens dialler codes."
            !Regex("[+\\d][\\d ()\\-.]*").matches(number) -> "That link needs a phone number, not a name. Find the person in the app, or ask the owner for the number."
            else -> null
        }
    }

    /** Links that show a page or fill in a form for the owner. Others can start hidden parts of apps. */
    fun canOpen(link: String): Boolean =
        listOf("https:", "geo:", "google.navigation:", "tel:", "mailto:", "smsto:", "spotify:")
            .any { link.trim().startsWith(it, ignoreCase = true) }
}
