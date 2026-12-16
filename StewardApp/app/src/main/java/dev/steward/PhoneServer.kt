package dev.steward

import dev.steward.core.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import io.ktor.utils.io.core.*
import java.security.MessageDigest
import kotlinx.coroutines.*

class PhoneServer(
    private val options: Options,
    private val command: suspend (Command) -> Boolean,
    private val install: suspend (Skill) -> Unit,
    private val port: Int = 8787
) {
    private var server: ApplicationEngine? = null
    fun start() {
        options.validate()
        require(options.phoneIp.isNotBlank())
        val expected = "Bearer ${options.token}".toByteArray()
        server = embeddedServer(CIO, host = options.phoneIp, port = port) {
            routing {
                suspend fun ApplicationCall.handle(action: suspend (String) -> Boolean) {
                    val auth = request.headers[HttpHeaders.Authorization].orEmpty()
                    if (!MessageDigest.isEqual(auth.toByteArray(), expected)) {
                        respond(HttpStatusCode.Unauthorized); return
                    }
                    try {
                        val packet = withTimeout(8_000) { receiveChannel().readRemaining(262145L) }
                        val bytes = packet.readBytes()
                        if (bytes.size > 262144) {
                            respond(HttpStatusCode.PayloadTooLarge); return
                        }
                        val accepted = action(bytes.decodeToString(throwOnInvalidSequence = true))
                        respond(if (accepted) HttpStatusCode.Accepted else HttpStatusCode.Conflict)
                    } catch (_: TimeoutCancellationException) {
                        respond(HttpStatusCode.RequestTimeout)
                    } catch (_: IllegalArgumentException) {
                        respond(HttpStatusCode.UnprocessableEntity)
                    } catch (_: java.nio.charset.CharacterCodingException) {
                        respond(HttpStatusCode.BadRequest)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        respond(HttpStatusCode.ServiceUnavailable)
                    }
                }
                post("/outbox") {
                    call.handle { raw ->
                        val cmd = wire.decodeFromString<Command>(raw)
                        cmd.validate()
                        require(options.accepts(cmd.target_app))
                        command(cmd)
                    }
                }
                post("/skills") {
                    call.handle { raw ->
                        val skill = wire.decodeFromString<Skill>(raw)
                        skill.validate()
                        install(skill)
                        true
                    }
                }
            }
        }.start(wait = false)
    }
    fun stop() { server?.stop(200, 1000); server = null }
}
