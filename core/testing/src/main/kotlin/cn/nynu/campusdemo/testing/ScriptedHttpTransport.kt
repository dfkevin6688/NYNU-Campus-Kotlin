package cn.nynu.campusdemo.testing

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.ArrayDeque

/**
 * Scripted transport double for read-path tests: each call dequeues one planned outcome and records
 * the request. No socket, DNS, credentials or production server is involved.
 */
class ScriptedHttpTransport {
    data class Request(val method: String, val url: String, val headers: Map<String, String?> = emptyMap(), val body: String? = null)
    data class Response(val code: Int, val body: String = "", val contentType: String? = "application/json")

    sealed interface Outcome {
        data class Reply(val response: Response) : Outcome
        data class Fail(val error: IOException) : Outcome
    }

    private val planned = ArrayDeque<Outcome>()
    private val requests = ArrayList<Request>()

    fun enqueue(code: Int, body: String = "", contentType: String? = "application/json") = apply {
        planned.addLast(Outcome.Reply(Response(code, body, contentType)))
    }

    fun enqueueFailure(error: IOException) = apply {
        planned.addLast(Outcome.Fail(error))
    }

    fun enqueueTimeout() = enqueueFailure(SocketTimeoutException("synthetic timeout"))

    fun requests(): List<Request> = requests.toList()

    suspend fun execute(request: Request): Response {
        requests += request
        val outcome = if (planned.isEmpty()) error("no scripted HTTP response left") else planned.removeFirst()
        return when (outcome) {
            is Outcome.Reply -> outcome.response
            is Outcome.Fail -> throw outcome.error
        }
    }
}
