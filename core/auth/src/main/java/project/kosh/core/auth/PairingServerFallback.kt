package project.kosh.core.auth

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import project.kosh.core.crypto.EcdhPairingCrypto
import project.kosh.core.crypto.HashcashSolver
import project.kosh.core.crypto.X25519KeyPair
import project.kosh.core.model.MailboxJoinResponse
import project.kosh.core.model.NetworkResult
import project.kosh.core.model.PairingQrPayload
import project.kosh.core.network.AuthClient
import project.kosh.core.network.MailboxClient
import project.kosh.core.network.ServerConfig
import project.kosh.core.network.ServerConfigurationStore
import java.security.MessageDigest
import java.util.UUID

internal sealed interface PowAttemptResult {
    data class Success(val header: String) : PowAttemptResult
    data class Failure(val errorMessage: String) : PowAttemptResult
}

internal sealed interface JoinAttemptOutcome {
    data class Joined(
        val response: MailboxJoinResponse,
        val receiverKeyPair: X25519KeyPair
    ) : JoinAttemptOutcome

    data class Failed(val errorMessage: String) : JoinAttemptOutcome
}

/**
 * Encapsulates QR payload serialization, registration Proof-of-Work solving, and
 * temporary server endpoint fallback when joining a Flow B pairing mailbox.
 */
internal class PairingServerFallback(
    private val mailboxClient: MailboxClient,
    private val authClient: AuthClient,
    private val hashcashSolver: HashcashSolver,
    private val serverConfigStore: ServerConfigurationStore
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun solveRegistrationPow(): PowAttemptResult {
        val challengeResult = authClient.fetchChallenge("register")
        if (challengeResult !is NetworkResult.Success) {
            val failure = challengeResult as NetworkResult.Failure
            return PowAttemptResult.Failure(
                "Failed to fetch Proof-of-Work challenge: ${failure.userMessage}"
            )
        }
        val ephemeralIdentityHash = generateEphemeralIdentityHash()
        return try {
            val header = hashcashSolver.solve(ephemeralIdentityHash, challengeResult.data.challenge)
            PowAttemptResult.Success(header)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PowAttemptResult.Failure("Proof-of-Work solver failed: ${error.message}")
        }
    }

    suspend fun joinWithCurrentOrFallbackServer(
        mailboxId: String,
        host: String?,
        port: Int?,
        fingerprint: String?
    ): JoinAttemptOutcome {
        val originalConfig = serverConfigStore.getServerConfig()
        var attempt = attemptJoin(mailboxId)

        val isAlternateServer = !host.isNullOrBlank() &&
            (host != originalConfig.host || (port != null && port != originalConfig.port))

        if (attempt !is JoinAttemptOutcome.Joined && isAlternateServer && !host.isNullOrBlank()) {
            applyQrServerConfig(host, port, fingerprint, originalConfig)
            attempt = attemptJoin(mailboxId)
            if (attempt !is JoinAttemptOutcome.Joined) {
                restoreServerConfig(originalConfig)
            }
        }
        return attempt
    }

    fun encodeQrPayload(
        mailboxId: String,
        publicKeyHex: String?,
        mode: String
    ): String {
        val serverConfig = serverConfigStore.getServerConfig()
        val payload = PairingQrPayload(
            mailboxId = mailboxId,
            publicKeyHex = publicKeyHex,
            host = serverConfig.host,
            port = serverConfig.port,
            fingerprint = serverConfig.fingerprintHex,
            mode = mode
        )
        return json.encodeToString(PairingQrPayload.serializer(), payload)
    }

    private suspend fun attemptJoin(mailboxId: String): JoinAttemptOutcome {
        val powHeader = when (val powResult = solveRegistrationPow()) {
            is PowAttemptResult.Success -> powResult.header
            is PowAttemptResult.Failure -> return JoinAttemptOutcome.Failed(powResult.errorMessage)
        }

        val receiverKeyPair = EcdhPairingCrypto.generateKeyPair()
        val joinResult = try {
            mailboxClient.joinMailbox(
                mailboxId = mailboxId,
                pubTempHex = EcdhPairingCrypto.bytesToHex(receiverKeyPair.publicKey),
                hashcashHeader = powHeader
            )
        } catch (cancelled: CancellationException) {
            receiverKeyPair.close()
            throw cancelled
        } catch (error: Exception) {
            receiverKeyPair.close()
            return JoinAttemptOutcome.Failed(
                "Failed to join pairing mailbox: ${error.message}"
            )
        }

        return when (joinResult) {
            is NetworkResult.Success -> JoinAttemptOutcome.Joined(joinResult.data, receiverKeyPair)
            is NetworkResult.Failure -> {
                receiverKeyPair.close()
                JoinAttemptOutcome.Failed(
                    "Failed to join pairing mailbox: ${joinResult.userMessage}"
                )
            }
        }
    }

    private fun applyQrServerConfig(
        host: String,
        port: Int?,
        fingerprint: String?,
        fallbackConfig: ServerConfig
    ) {
        val fingerprintBytes = fingerprint?.let { hex ->
            runCatching {
                EcdhPairingCrypto.hexToBytes(hex).takeIf { it.size == 32 }
            }.getOrNull()
        } ?: fallbackConfig.pinnedCertFingerprintSha256

        serverConfigStore.updateServer(
            host = host,
            port = port ?: ServerConfig.PORT_DEV,
            useTls = fingerprint != null || fallbackConfig.useTls,
            pinnedCertFingerprintSha256 = fingerprintBytes
        )
    }

    private fun restoreServerConfig(config: ServerConfig) {
        serverConfigStore.updateServer(
            host = config.host,
            port = config.port,
            useTls = config.useTls,
            pinnedCertFingerprintSha256 = config.pinnedCertFingerprintSha256
        )
    }

    private fun generateEphemeralIdentityHash(): String {
        val randomBytes = UUID.randomUUID().toString().toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256")
            .digest(randomBytes)
            .joinToString("") { "%02x".format(it) }
    }
}
