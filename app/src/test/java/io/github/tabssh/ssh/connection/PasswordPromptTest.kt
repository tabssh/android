package io.github.tabssh.ssh.connection

import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A multi-host command cannot be typed into, so waiting at a password prompt has to be noticed. */
class PasswordPromptTest {

    @Test
    fun aPromptLeftOnTheLineIsRecognised() {
        listOf(
            "[sudo] password for me: ",
            "Get:1 done\r\n[sudo] Mot de passe de me : ",
            "Password:",
            "me@inner's password: ",
            "Enter passphrase for key '/home/me/.ssh/id_ed25519': ",
            "Password for 'https://git.example': ",
            "doas (me@host) password: ",
            "\u001B[1mVerification code: \u001B[0m"
        ).forEach { assertTrue(it, PasswordPrompt.isWaiting(it)) }
    }

    @Test
    fun finishedLinesAndOtherQuestionsAreNot() {
        listOf(
            "",
            "password changed\n",
            "Password: \n",
            "Do you want to continue? [Y/n] ",
            "Downloading: ",
            "PasswordAuthentication no"
        ).forEach { assertFalse(it, PasswordPrompt.isWaiting(it)) }
    }

    @Test(expected = CommandPasswordPromptException::class)
    fun aCommandQuietAtAPromptIsEnded(): Unit = runBlocking {
        val input = ByteArrayInputStream("[sudo] password for me: ".toByteArray())
        ExecOutputReader.readUntilClosed(
            input,
            isClosed = { false },
            output = StringBuilder(),
            timeoutMs = 30_000L,
            detectPrompt = true
        )
    }

    @Test
    fun aCommandThatEndsAfterSuchTextIsKept(): Unit = runBlocking {
        val output = StringBuilder()
        val finished = ExecOutputReader.readUntilClosed(
            ByteArrayInputStream("Password: ".toByteArray()),
            isClosed = { true },
            output = output,
            timeoutMs = 30_000L,
            detectPrompt = true
        )
        assertTrue(finished)
        assertEquals("Password: ", output.toString())
    }
}
