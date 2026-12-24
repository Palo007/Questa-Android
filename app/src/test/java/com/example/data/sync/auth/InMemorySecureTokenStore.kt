package com.example.data.sync.auth

/** JVM test double: no Keystore, no disk. */
class InMemorySecureTokenStore : SecureTokenStore {
    @Volatile private var stored: TokenSet? = null
    override suspend fun read(): TokenSet? = stored
    override suspend fun write(t: TokenSet) { stored = t }
    override suspend fun clear() { stored = null }
}
