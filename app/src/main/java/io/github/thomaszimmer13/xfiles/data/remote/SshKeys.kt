package io.github.thomaszimmer13.xfiles.data.remote

import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource

/**
 * Clés privées SSH, telles que les écrivent ssh-keygen (OpenSSH, PEM) et PuTTY (.ppk). Le texte de la clé et sa
 * phrase secrète sont gardés chiffrés avec le serveur (ServerStore).
 */
object SshKeys {
    /** Une clé fait quelques kilo-octets : au-delà, le fichier choisi n'en est pas une. */
    const val MAX_BYTES = 64 * 1024

    enum class Problem { NOT_A_KEY, PUBLIC_KEY, PASSPHRASE }

    class KeyException(val problem: Problem, cause: Throwable? = null) : Exception(problem.name, cause)

    /** Clé prête à servir ; [KeyException] si le texte n'est pas une clé privée ou si la phrase secrète ne va pas. */
    fun load(text: String, passphrase: String): KeyProvider {
        if (isPublic(text)) throw KeyException(Problem.PUBLIC_KEY)
        if ("PRIVATE KEY" !in text && !text.trimStart().startsWith("PuTTY-User-Key-File")) throw KeyException(Problem.NOT_A_KEY)
        // Phrase secrète demandée par la clé : elle est donc chiffrée.
        var asked = false
        val finder = object : PasswordFinder {
            override fun reqPassword(resource: Resource<*>?): CharArray {
                asked = true
                return passphrase.toCharArray()
            }

            override fun shouldRetry(resource: Resource<*>?) = false
        }
        return try {
            SSHClient(DefaultConfig()).use { it.loadKeys(normalize(text), null, finder) }.also {
                it.private
                it.public
            }
        } catch (e: Exception) {
            throw KeyException(if (asked) Problem.PASSPHRASE else Problem.NOT_A_KEY, e)
        }
    }

    /** « ssh-ed25519, SHA256:… » : ce qui permet de reconnaître la clé sans la montrer. */
    fun describe(key: KeyProvider): String = "${KeyType.fromKey(key.public)}, ${SftpRemote.fingerprint(key.public)}"

    /** La partie publique (« .pub ») choisie par erreur : elle ne permet pas de se connecter. */
    private fun isPublic(text: String): Boolean {
        val t = text.trimStart()
        return t.startsWith("ssh-") || t.startsWith("ecdsa-sha2-") || t.startsWith("sk-") || "BEGIN PUBLIC KEY" in t || "BEGIN SSH2 PUBLIC KEY" in t
    }

    /** Fins de ligne de Windows et marque d'ordre des octets : tolérées. */
    private fun normalize(text: String) = text.removePrefix("\uFEFF").replace("\r\n", "\n").trim() + "\n"
}
