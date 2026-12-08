package dev.termix.app

import dev.termix.app.engine.PtyByteTap
import dev.termix.app.engine.Vt2dTerminalEngine
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class Wo11StabilizationTest {

    @Test
    fun vt2dEngine_cursorAddressing_altScreen_decckm_dsr_utf8Split() {
        val autoReplies = mutableListOf<ByteArray>()
        val tappedAltStates = mutableListOf<Boolean>()
        val engine = Vt2dTerminalEngine(
            initialCols = 40,
            initialRows = 10,
            ptyByteTap = object : PtyByteTap {
                override fun onPtyBytes(chunk: ByteArray, isAlternateScreen: Boolean) {
                    if (chunk.isNotEmpty()) tappedAltStates.add(isAlternateScreen)
                }
            },
            onAutoReply = { autoReplies.add(it) }
        )

        // Write primary text, then switch to alt screen, position cursor, query DSR, then switch back
        engine.feed("PrimaryLine\r\n".toByteArray())
        engine.feed("\u001B[?1049h\u001B[?1h\u001B[?2004h".toByteArray())
        engine.feed("\u001B[3;5H\u001B[38;2;10;20;30mHi\u001B[6n".toByteArray())

        val altSnap = engine.snapshot.value
        assertTrue(altSnap.isAlternateScreen)
        assertTrue(engine.isApplicationCursorKeys.value)
        assertTrue(engine.isBracketedPasteActive.value)
        assertEquals('H'.code, altSnap.activeRows[2].codePoints[4])
        assertEquals('i'.code, altSnap.activeRows[2].codePoints[5])
        assertEquals(Vt2dTerminalEngine.encodeTrueColor(10, 20, 30), altSnap.activeRows[2].fgColors[4])
        assertEquals(1, autoReplies.size)
        assertEquals("\u001B[3;7R", String(autoReplies[0]))

        // Return to primary screen; primary text must still be intact
        engine.feed("\u001B[?1049l\u001B[?1l\u001B[?2004l".toByteArray())
        val priSnap = engine.snapshot.value
        assertFalse(priSnap.isAlternateScreen)
        assertFalse(engine.isApplicationCursorKeys.value)
        assertFalse(engine.isBracketedPasteActive.value)
        assertEquals('P'.code, priSnap.activeRows[0].codePoints[0])

        // Split 4-byte emoji UTF-8 across two chunks
        val emojiBytes = "\uD83D\uDE80".toByteArray(Charsets.UTF_8)
        engine.feed(emojiBytes.copyOfRange(0, 2))
        engine.feed(emojiBytes.copyOfRange(2, 4))
        val emojiSnap = engine.snapshot.value
        assertEquals(0x1F680, emojiSnap.activeRows[1].codePoints[0])
        assertTrue(tappedAltStates.contains(false))
        assertTrue(tappedAltStates.contains(true))
        assertArrayEquals("\u001B[3;7R".toByteArray(), autoReplies[0])
    }

    @Test
    fun lightweightBcOpenSshEd25519KeyLoadsAndSignsInJschWithoutGlobalProvider() {
        val generator = Ed25519KeyPairGenerator()
        generator.init(Ed25519KeyGenerationParameters(SecureRandom()))
        val pair = generator.generateKeyPair()
        val prvParam = pair.private as Ed25519PrivateKeyParameters
        val pubParam = pair.public as Ed25519PublicKeyParameters

        val rawPrv = OpenSSHPrivateKeyUtil.encodePrivateKey(prvParam)
        val b64 = Base64.getEncoder().encodeToString(rawPrv)
        val pem = buildString {
            append("-----BEGIN OPENSSH PRIVATE KEY-----\n")
            var i = 0
            while (i < b64.length) {
                val end = minOf(i + 70, b64.length)
                append(b64, i, end).append('\n')
                i = end
            }
            append("-----END OPENSSH PRIVATE KEY-----\n")
        }.toByteArray(Charsets.UTF_8)

        val pubBlob = OpenSSHPublicKeyUtil.encodePublicKey(pubParam)
        val pubLine = "ssh-ed25519 ${Base64.getEncoder().encodeToString(pubBlob)} termix@local\n".toByteArray()

        val jsch = JSch()
        val loaded = KeyPair.load(jsch, pem, pubLine)
        assertNotNull(loaded)
        assertEquals("ssh-ed25519", loaded.keyTypeString)
        val sig = loaded.getSignature("hello-termix".toByteArray())
        assertNotNull(sig)
        assertTrue(sig.isNotEmpty())
        jsch.addIdentity("termix-key", pem, pubLine, null)
        assertEquals(1, jsch.identityRepository.identities.size)
        loaded.dispose()
    }
}
