package io.github.tabssh.utils

/**
 * The one place a boolean written as text is read (AI.md "Boolean Handling"). `ask` is neither truthy
 * nor falsey; neither is an empty or unknown word, which leaves the caller's default in place.
 */
private val TRUTHY = setOf(
    "1", "y", "t", "yes", "true", "on", "ok", "okay", "enable", "enabled", "yep", "yup", "yeah",
    "ja", "aye", "si", "oui", "da", "hai", "affirmative", "accept", "allow", "grant", "agree",
    "approve", "confirm", "permit", "include", "active", "sure", "totally", "always"
)

private val FALSEY = setOf(
    "0", "n", "f", "no", "false", "off", "disable", "disabled", "nope", "nah", "nay", "nee", "nix",
    "nein", "non", "niet", "iie", "lie", "negative", "reject", "block", "revoke", "deny",
    "disagree", "decline", "cancel", "forbid", "exclude", "inactive", "noway", "never", "none"
)

fun String.isTruthy(): Boolean = trim().lowercase(java.util.Locale.ROOT) in TRUTHY

fun String.isFalsey(): Boolean = trim().lowercase(java.util.Locale.ROOT) in FALSEY
