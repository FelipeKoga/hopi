package dev.koga.hopi.cli

import dev.koga.hopi.connect.CliException
import dev.koga.hopi.connect.ExitCode
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

internal fun parse(vararg argv: String): CliArgs = assertIs<Invocation.Run>(parseInvocation(argv.toList())).args

internal fun usage(vararg argv: String): String {
    val failure = assertFailsWith<CliException> { parseInvocation(argv.toList()) }
    assertEquals(ExitCode.USAGE, failure.exitCode)
    return failure.message.orEmpty()
}
