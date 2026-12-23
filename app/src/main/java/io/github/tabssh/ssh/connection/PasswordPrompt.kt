package io.github.tabssh.ssh.connection

/**
 * Recognises a command that has stopped to ask for a password, for runs that cannot answer one.
 */
object PasswordPrompt {

    private val ANSI = Regex("\u001B\\[[0-9;?]*[A-Za-z]")

    private val PROMPT = Regex(
        "(\\[sudo]|password|passphrase|verification code|one-time (password|code)|passwort|mot de passe|contraseña)" +
            ".*[:：]\\s*$",
        RegexOption.IGNORE_CASE
    )

    private const val MAX_PROMPT_CHARS = 300

    /**
     * True when [output] ends in an unfinished line that asks for a password. A prompt leaves the
     * cursor on its line, which is what tells it apart from a finished line that mentions passwords.
     */
    fun isWaiting(output: CharSequence): Boolean {
        val tail = output.takeLast(MAX_PROMPT_CHARS).toString().substringAfterLast('\n')
        return PROMPT.containsMatchIn(tail.replace(ANSI, "").replace("\r", ""))
    }
}

/** A command asked for a password nothing can type; [partialOutput] is what it had printed. */
class CommandPasswordPromptException(val partialOutput: String) : Exception("The command asked for a password")
