package com.anatero.cmp.probe.cli

import com.anatero.cmp.probe.model.PROBE_TOKEN_VARIABLE
import com.anatero.cmp.probe.model.ProbeException
import com.anatero.cmp.probe.model.probeTokenFile
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom

// The token every probe server asks for (probeRefusal): random, made here, and handed to the server the way its
// platform allows. PROBE_TOKEN_VARIABLE wins over everything, for an app someone starts by hand with it.

private val secureRandom = SecureRandom()

/** A new random token: 32 bytes, hex. */
fun randomProbeToken(): String = ByteArray(32).also(secureRandom::nextBytes).joinToString("") { "%02x".format(it) }

/** The token set in [PROBE_TOKEN_VARIABLE], if any. */
fun probeTokenFromEnvironment(): String? = System.getenv(PROBE_TOKEN_VARIABLE)?.takeIf { it.isNotEmpty() }

/**
 * The token for the server on [port] of this computer, kept in [probeTokenFile] so a desktop app and later commands
 * read the same: the one there, or a new one when there is none or [fresh] (a server starting, like `probe web` or
 * `probe ios`, takes a new one). [PROBE_TOKEN_VARIABLE] wins when it is set.
 */
fun probeTokenForPort(port: Int, fresh: Boolean = false, home: String = System.getProperty("user.home")): String {
    probeTokenFromEnvironment()?.let { return it }
    val file = File(probeTokenFile(home, port))
    if (!fresh) file.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return randomProbeToken().also { writeToken(file, it) }
}

/** Writes [token] to [file], readable and writable by the user alone where the file system says who may. */
private fun writeToken(file: File, token: String) {
    val dir = file.parentFile
    dir.mkdirs()
    runCatching { Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------")) }
    val next = File(dir, "${file.name}.${ProcessHandle.current().pid()}")
    next.delete()
    Files.createFile(next.toPath())
    if (runCatching { Files.setPosixFilePermissions(next.toPath(), PosixFilePermissions.fromString("rw-------")) }.isFailure) {
        next.setReadable(false, false)
        next.setReadable(true, true)
        next.setWritable(false, false)
        next.setWritable(true, true)
    }
    next.writeText(token)
    if (!next.renameTo(file)) {
        file.delete()
        if (!next.renameTo(file)) throw ProbeException("probe couldn't write its token to ${file.path}")
    }
}
