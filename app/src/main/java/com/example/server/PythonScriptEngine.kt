package com.example.server

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import android.util.Base64
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Pattern
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

data class PythonRequestContext(
    val method: String,
    val path: String,
    val rawQuery: String,
    val queryParams: Map<String, String>,
    val headers: Map<String, String>,
    val body: String,
    val host: String,
    val port: Int,
    val clientIp: String,
    val authenticatedUsername: String? = null
)

data class PythonExecutionResult(
    val statusCode: Int,
    val statusText: String,
    val contentType: String,
    val extraHeaders: Map<String, String>,
    val bodyBytes: ByteArray
)

interface PythonStorageBridge {
    fun list(collection: String): List<Map<String, Any?>>
    fun get(collection: String, key: String): Map<String, Any?>?
    fun save(collection: String, key: String?, data: Any?): Map<String, Any?>
    fun delete(collection: String, key: String): Boolean
}

interface PythonFolderBridge {
    fun readTextFile(relativePath: String): String?
}

class PythonScriptEngine {

    class PythonException(message: String) : RuntimeException(message)
    private class ReturnSignal(val value: Any?) : RuntimeException()
    private class BreakSignal : RuntimeException()
    private class ContinueSignal : RuntimeException()
    private class UserRaiseSignal(val errorName: String, val errorMessage: String) : RuntimeException("$errorName: $errorMessage")

    fun execute(
        source: String,
        request: PythonRequestContext,
        storageBridge: PythonStorageBridge? = null,
        folderBridge: PythonFolderBridge? = null
    ): PythonExecutionResult {
        return try {
            val tokens = PythonLexer(source).tokenize()
            val program = Parser(tokens).parseModule()
            val stdout = StringBuilder()
            val env = Environment(parent = null)
            val state = EvalState(
                stdout = stdout,
                deadlineMs = System.currentTimeMillis() + 3500L,
                maxSteps = 450_000,
                storageBridge = storageBridge,
                folderBridge = folderBridge,
                request = request,
                rootEnv = env
            )
            installBuiltins(env, state)
            installRequestVariables(env, request, storageBridge)

            val evaluator = Evaluator(state)
            evaluator.execBlock(program, env)

            val handleFn = env.getLocalOrNull("handle")
                ?: env.getLocalOrNull("handler")
                ?: env.getLocalOrNull("app")

            if (handleFn is PyCallable) {
                val reqObj = buildRequestDict(request)
                val args = if (handleFn.acceptsAtLeastOneArg()) listOf(reqObj) else emptyList()
                val resVal = evaluator.invokeCallable(handleFn, args, emptyMap())
                return convertReturnValueToHttp(resVal, stdout.toString())
            }

            if (stdout.isEmpty()) {
                val mainFn = env.getLocalOrNull("main")
                if (mainFn is PyCallable) {
                    val reqObj = buildRequestDict(request)
                    val args = if (mainFn.acceptsAtLeastOneArg()) listOf(reqObj) else emptyList()
                    val resVal = evaluator.invokeCallable(mainFn, args, emptyMap())
                    if (resVal != null && stdout.isEmpty()) {
                        return convertReturnValueToHttp(resVal, "")
                    }
                }
            }

            convertStdoutToHttp(stdout.toString())
        } catch (ex: UserRaiseSignal) {
            errorResponse(500, "Python ${ex.errorName}: ${ex.errorMessage}")
        } catch (ex: PythonException) {
            errorResponse(500, ex.message ?: "Erro ao executar script Python.")
        } catch (ex: Throwable) {
            errorResponse(500, "Erro Python: ${ex.message ?: ex::class.simpleName}")
        }
    }

    private fun errorResponse(statusCode: Int, message: String): PythonExecutionResult {
        val escaped = message
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val html = """
            <!DOCTYPE html><html lang="pt"><head><meta charset="UTF-8"><title>Erro Python ($statusCode)</title>
            <style>body{font-family:monospace;background:#0b1117;color:#fda4af;padding:24px}.box{max-width:680px;margin:auto;background:#111923;border:1px solid #881337;border-radius:12px;padding:18px;white-space:pre-wrap}</style>
            </head><body><div class="box"><strong>Erro na execução do script Python</strong>\n\n$escaped</div></body></html>
        """.trimIndent()
        return PythonExecutionResult(
            statusCode = statusCode,
            statusText = httpStatusText(statusCode),
            contentType = "text/html; charset=utf-8",
            extraHeaders = emptyMap(),
            bodyBytes = html.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun convertReturnValueToHttp(value: Any?, stdoutFallback: String): PythonExecutionResult {
        if (value == null) {
            return convertStdoutToHttp(stdoutFallback)
        }
        // Tuple return style: (body, status) or (body, status, headers)
        if (value is PyTuple && value.items.isNotEmpty()) {
            val bodyPart = value.items[0]
            val statusPart = (value.items.getOrNull(1) as? Number)?.toInt() ?: 200
            val headersPart = (value.items.getOrNull(2) as? MutableMap<*, *>)?.entries
                ?.associate { pyToString(it.key) to pyToString(it.value) }
                ?: emptyMap()
            return buildResponseFromBodyAndMeta(bodyPart, statusPart, headersPart)
        }
        if (value is MutableMap<*, *>) {
            val hasResponseShape = value.containsKey("body") && (
                value.containsKey("status") || value.containsKey("statusCode") || value.containsKey("headers")
                )
            if (hasResponseShape) {
                val status = ((value["status"] ?: value["statusCode"]) as? Number)?.toInt() ?: 200
                val headersMap = (value["headers"] as? MutableMap<*, *>)?.entries
                    ?.associate { pyToString(it.key) to pyToString(it.value) }
                    ?: emptyMap()
                return buildResponseFromBodyAndMeta(value["body"], status, headersMap)
            }
            val json = toJsonString(value)
            return PythonExecutionResult(
                statusCode = 200,
                statusText = "OK",
                contentType = "application/json; charset=utf-8",
                extraHeaders = emptyMap(),
                bodyBytes = json.toByteArray(StandardCharsets.UTF_8)
            )
        }
        if (value is MutableList<*>) {
            val json = toJsonString(value)
            return PythonExecutionResult(
                statusCode = 200,
                statusText = "OK",
                contentType = "application/json; charset=utf-8",
                extraHeaders = emptyMap(),
                bodyBytes = json.toByteArray(StandardCharsets.UTF_8)
            )
        }
        val text = pyToString(value)
        return PythonExecutionResult(
            statusCode = 200,
            statusText = "OK",
            contentType = inferContentType(text),
            extraHeaders = emptyMap(),
            bodyBytes = text.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun buildResponseFromBodyAndMeta(
        bodyPart: Any?,
        status: Int,
        headers: Map<String, String>
    ): PythonExecutionResult {
        val normalizedHeaders = mutableMapOf<String, String>()
        var explicitContentType: String? = null
        headers.forEach { (k, v) ->
            if (k.equals("Content-Type", ignoreCase = true)) {
                explicitContentType = v
            } else {
                normalizedHeaders[k] = v
            }
        }
        val bodyStr = when (bodyPart) {
            null -> ""
            is MutableMap<*, *>, is MutableList<*> -> {
                if (explicitContentType == null) explicitContentType = "application/json; charset=utf-8"
                toJsonString(bodyPart)
            }
            else -> pyToString(bodyPart)
        }
        val contentType = explicitContentType ?: inferContentType(bodyStr)
        return PythonExecutionResult(
            statusCode = status.coerceIn(100, 599),
            statusText = httpStatusText(status),
            contentType = contentType,
            extraHeaders = normalizedHeaders,
            bodyBytes = bodyStr.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun convertStdoutToHttp(rawOutput: String): PythonExecutionResult {
        // Detect CGI headers (e.g. "Content-Type: text/html\n\n<body>")
        val crlfIdx = rawOutput.indexOf("\r\n\r\n")
        val lfIdx = rawOutput.indexOf("\n\n")
        val sepIdx = when {
            crlfIdx >= 0 && lfIdx >= 0 -> minOf(crlfIdx, lfIdx)
            crlfIdx >= 0 -> crlfIdx
            lfIdx >= 0 -> lfIdx
            else -> -1
        }
        if (sepIdx > 0) {
            val sepLen = if (rawOutput.startsWith("\r\n\r\n", sepIdx)) 4 else 2
            val headerCandidate = rawOutput.substring(0, sepIdx)
            val lines = headerCandidate.lines().filter { it.isNotBlank() }
            if (lines.isNotEmpty() && lines.all { line ->
                    val colon = line.indexOf(':')
                    colon in 1..40 && line.substring(0, colon).all { it.isLetterOrDigit() || it == '-' }
                }
            ) {
                var statusCode = 200
                var contentType: String? = null
                val extra = mutableMapOf<String, String>()
                lines.forEach { line ->
                    val idx = line.indexOf(':')
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    when {
                        key.equals("Status", ignoreCase = true) -> {
                            statusCode = value.substringBefore(' ').toIntOrNull() ?: 200
                        }
                        key.equals("Content-Type", ignoreCase = true) -> {
                            contentType = value
                        }
                        else -> extra[key] = value
                    }
                }
                if (contentType != null || statusCode != 200 || extra.containsKey("Location")) {
                    val body = rawOutput.substring(sepIdx + sepLen)
                    return PythonExecutionResult(
                        statusCode = statusCode,
                        statusText = httpStatusText(statusCode),
                        contentType = contentType ?: inferContentType(body),
                        extraHeaders = extra,
                        bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                    )
                }
            }
        }
        return PythonExecutionResult(
            statusCode = 200,
            statusText = "OK",
            contentType = inferContentType(rawOutput),
            extraHeaders = emptyMap(),
            bodyBytes = rawOutput.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun inferContentType(text: String): String {
        val trimmed = text.trimStart()
        return when {
            trimmed.startsWith("<!DOCTYPE", ignoreCase = true) ||
                trimmed.startsWith("<html", ignoreCase = true) ||
                (trimmed.startsWith("<") && trimmed.contains(">")) -> "text/html; charset=utf-8"
            (trimmed.startsWith("{") && runCatching { JSONObject(trimmed) }.isSuccess) ||
                (trimmed.startsWith("[") && runCatching { JSONArray(trimmed) }.isSuccess) -> "application/json; charset=utf-8"
            else -> "text/plain; charset=utf-8"
        }
    }

    private fun httpStatusText(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        500 -> "Internal Server Error"
        else -> "Status $code"
    }

    // =========================================================================
    // Request, Builtins & Standard Modules
    // =========================================================================

    private fun buildRequestDict(req: PythonRequestContext): MutableMap<Any?, Any?> {
        val parsedJson: Any? = if (req.body.isNotBlank()) {
            val trimmed = req.body.trimStart()
            when {
                trimmed.startsWith("{") -> runCatching { jsonToPy(JSONObject(trimmed)) }.getOrNull()
                trimmed.startsWith("[") -> runCatching { jsonToPy(JSONArray(trimmed)) }.getOrNull()
                else -> null
            }
        } else null

        val queryMap = linkedMapOf<Any?, Any?>().apply {
            req.queryParams.forEach { (k, v) -> put(k, v) }
        }
        val headersMap = linkedMapOf<Any?, Any?>().apply {
            req.headers.forEach { (k, v) -> put(k, v) }
        }
        return linkedMapOf(
            "method" to req.method,
            "path" to req.path.substringBefore('?'),
            "full_path" to req.path,
            "raw_query" to req.rawQuery,
            "query" to queryMap,
            "headers" to headersMap,
            "body" to req.body,
            "json" to parsedJson,
            "host" to req.host,
            "port" to req.port.toLong(),
            "client_ip" to req.clientIp,
            "user" to req.authenticatedUsername
        )
    }

    private fun installRequestVariables(
        env: Environment,
        req: PythonRequestContext,
        storageBridge: PythonStorageBridge?
    ) {
        val reqDict = buildRequestDict(req)
        env.define("request", reqDict)
        env.define("req", reqDict)
        env.define("query", reqDict["query"])
        env.define("method", req.method)
        env.define("path", reqDict["path"])
        env.define("body", req.body)

        if (storageBridge != null) {
            val dbObj = PyModule("db", mapOf(
                "list" to PyNativeFunction("db.list", 1) { args, _ ->
                    val col = pyToString(args.getOrNull(0))
                    storageBridge.list(col).map { mapToPyDict(it) }.toMutableList()
                },
                "get" to PyNativeFunction("db.get", 2) { args, _ ->
                    val col = pyToString(args.getOrNull(0))
                    val key = pyToString(args.getOrNull(1))
                    storageBridge.get(col, key)?.let { mapToPyDict(it) }
                },
                "save" to PyNativeFunction("db.save", 2) { args, _ ->
                    val col = pyToString(args.getOrNull(0))
                    if (args.size >= 3) {
                        val key = args[1]?.let { pyToString(it) }
                        mapToPyDict(storageBridge.save(col, key, pyToJvm(args[2])))
                    } else {
                        mapToPyDict(storageBridge.save(col, null, pyToJvm(args.getOrNull(1))))
                    }
                },
                "delete" to PyNativeFunction("db.delete", 2) { args, _ ->
                    val col = pyToString(args.getOrNull(0))
                    val key = pyToString(args.getOrNull(1))
                    storageBridge.delete(col, key)
                }
            ))
            env.define("db", dbObj)
            env.define("storage", dbObj)
        }
    }

    private fun installBuiltins(env: Environment, state: EvalState) {
        env.define("print", PyNativeFunction("print", 0) { args, kwargs ->
            val sep = kwargs["sep"]?.let { pyToString(it) } ?: " "
            val end = kwargs["end"]?.let { pyToString(it) } ?: "\n"
            state.stdout.append(args.joinToString(sep) { pyToString(it) }).append(end)
            null
        })
        env.define("len", PyNativeFunction("len", 1) { args, _ ->
            pyLen(args.firstOrNull()).toLong()
        })
        env.define("range", PyNativeFunction("range", 1) { args, _ ->
            val start: Long
            val stop: Long
            val step: Long
            when (args.size) {
                1 -> {
                    start = 0L
                    stop = toLong(args[0])
                    step = 1L
                }
                2 -> {
                    start = toLong(args[0])
                    stop = toLong(args[1])
                    step = 1L
                }
                else -> {
                    start = toLong(args[0])
                    stop = toLong(args[1])
                    step = toLong(args[2])
                    if (step == 0L) throw PythonException("ValueError: range() arg 3 must not be zero")
                }
            }
            val list = mutableListOf<Any?>()
            var cur = start
            var guard = 0
            while ((if (step > 0) cur < stop else cur > stop) && guard < 100_000) {
                list.add(cur)
                cur += step
                guard++
            }
            list
        })
        env.define("str", PyNativeFunction("str", 0) { args, _ ->
            if (args.isEmpty()) "" else pyToString(args[0])
        })
        env.define("repr", PyNativeFunction("repr", 1) { args, _ ->
            pyRepr(args.firstOrNull())
        })
        env.define("int", PyNativeFunction("int", 0) { args, _ ->
            if (args.isEmpty()) 0L else when (val v = args[0]) {
                is Boolean -> if (v) 1L else 0L
                is Number -> v.toLong()
                is String -> {
                    val base = (args.getOrNull(1) as? Number)?.toInt() ?: 10
                    v.trim().toLongOrNull(base) ?: v.trim().toDoubleOrNull()?.toLong()
                        ?: throw PythonException("ValueError: invalid literal for int(): '$v'")
                }
                else -> throw PythonException("TypeError: int() argument must be a string or a number")
            }
        })
        env.define("float", PyNativeFunction("float", 0) { args, _ ->
            if (args.isEmpty()) 0.0 else when (val v = args[0]) {
                is Boolean -> if (v) 1.0 else 0.0
                is Number -> v.toDouble()
                is String -> v.trim().toDoubleOrNull()
                    ?: throw PythonException("ValueError: could not convert string to float: '$v'")
                else -> throw PythonException("TypeError: float() argument must be a string or a number")
            }
        })
        env.define("bool", PyNativeFunction("bool", 0) { args, _ ->
            if (args.isEmpty()) false else isTruthy(args[0])
        })
        env.define("list", PyNativeFunction("list", 0) { args, _ ->
            if (args.isEmpty()) mutableListOf<Any?>() else pyToIterable(args[0]).toMutableList()
        })
        env.define("tuple", PyNativeFunction("tuple", 0) { args, _ ->
            if (args.isEmpty()) PyTuple(emptyList()) else PyTuple(pyToIterable(args[0]))
        })
        env.define("dict", PyNativeFunction("dict", 0) { args, kwargs ->
            val out = linkedMapOf<Any?, Any?>()
            if (args.isNotEmpty()) {
                when (val first = args[0]) {
                    is MutableMap<*, *> -> first.forEach { (k, v) -> out[k] = v }
                    else -> pyToIterable(first).forEach { item ->
                        val pair = pyToIterable(item)
                        if (pair.size >= 2) out[pair[0]] = pair[1]
                    }
                }
            }
            kwargs.forEach { (k, v) -> out[k] = v }
            out
        })
        env.define("set", PyNativeFunction("set", 0) { args, _ ->
            if (args.isEmpty()) linkedSetOf<Any?>() else pyToIterable(args[0]).toCollection(linkedSetOf())
        })
        env.define("abs", PyNativeFunction("abs", 1) { args, _ ->
            when (val v = args.firstOrNull()) {
                is Long -> kotlin.math.abs(v)
                is Int -> kotlin.math.abs(v.toLong())
                is Number -> kotlin.math.abs(v.toDouble())
                else -> throw PythonException("TypeError: bad operand type for abs()")
            }
        })
        env.define("round", PyNativeFunction("round", 1) { args, _ ->
            val d = toDouble(args.firstOrNull())
            val digits = (args.getOrNull(1) as? Number)?.toInt()
            if (digits == null) {
                d.roundToLong()
            } else {
                val factor = 10.0.pow(digits)
                kotlin.math.round(d * factor) / factor
            }
        })
        env.define("min", PyNativeFunction("min", 1) { args, _ ->
            val items = if (args.size == 1) pyToIterable(args[0]) else args
            items.minWithOrNull { a, b -> compareValuesPy(a, b) }
                ?: throw PythonException("ValueError: min() arg is an empty sequence")
        })
        env.define("max", PyNativeFunction("max", 1) { args, _ ->
            val items = if (args.size == 1) pyToIterable(args[0]) else args
            items.maxWithOrNull { a, b -> compareValuesPy(a, b) }
                ?: throw PythonException("ValueError: max() arg is an empty sequence")
        })
        env.define("sum", PyNativeFunction("sum", 1) { args, _ ->
            val items = pyToIterable(args.firstOrNull())
            val start = args.getOrNull(1) ?: 0L
            var hasFloat = start is Double || start is Float
            var accD = (start as? Number)?.toDouble() ?: 0.0
            var accL = (start as? Number)?.toLong() ?: 0L
            for (item in items) {
                if (item is Double || item is Float) hasFloat = true
                accD += toDouble(item)
                if (!hasFloat) accL += toLong(item)
            }
            if (hasFloat) accD else accL
        })
        env.define("sorted", PyNativeFunction("sorted", 1) { args, kwargs ->
            val items = pyToIterable(args.firstOrNull()).toMutableList()
            val keyFn = kwargs["key"] as? PyCallable
            val reverse = isTruthy(kwargs["reverse"])
            val ev = Evaluator(state)
            if (keyFn != null) {
                items.sortWith { a, b ->
                    val ka = ev.invokeCallable(keyFn, listOf(a), emptyMap())
                    val kb = ev.invokeCallable(keyFn, listOf(b), emptyMap())
                    compareValuesPy(ka, kb)
                }
            } else {
                items.sortWith { a, b -> compareValuesPy(a, b) }
            }
            if (reverse) items.reverse()
            items
        })
        env.define("reversed", PyNativeFunction("reversed", 1) { args, _ ->
            pyToIterable(args.firstOrNull()).reversed().toMutableList()
        })
        env.define("enumerate", PyNativeFunction("enumerate", 1) { args, kwargs ->
            val start = ((args.getOrNull(1) ?: kwargs["start"]) as? Number)?.toLong() ?: 0L
            pyToIterable(args.firstOrNull()).mapIndexed { idx, v ->
                PyTuple(listOf(start + idx, v))
            }.toMutableList()
        })
        env.define("zip", PyNativeFunction("zip", 0) { args, _ ->
            if (args.isEmpty()) return@PyNativeFunction mutableListOf<Any?>()
            val lists = args.map { pyToIterable(it) }
            val minSize = lists.minOf { it.size }
            (0 until minSize).map { i ->
                PyTuple(lists.map { it[i] })
            }.toMutableList()
        })
        env.define("any", PyNativeFunction("any", 1) { args, _ ->
            pyToIterable(args.firstOrNull()).any { isTruthy(it) }
        })
        env.define("all", PyNativeFunction("all", 1) { args, _ ->
            pyToIterable(args.firstOrNull()).all { isTruthy(it) }
        })
        env.define("map", PyNativeFunction("map", 2) { args, _ ->
            val fn = args[0] as? PyCallable ?: throw PythonException("TypeError: first argument must be callable")
            val ev = Evaluator(state)
            pyToIterable(args[1]).map { ev.invokeCallable(fn, listOf(it), emptyMap()) }.toMutableList()
        })
        env.define("filter", PyNativeFunction("filter", 2) { args, _ ->
            val fn = args[0]
            val ev = Evaluator(state)
            pyToIterable(args[1]).filter { item ->
                if (fn == null) isTruthy(item)
                else if (fn is PyCallable) isTruthy(ev.invokeCallable(fn, listOf(item), emptyMap()))
                else throw PythonException("TypeError: filter function must be callable or None")
            }.toMutableList()
        })
        env.define("type", PyNativeFunction("type", 1) { args, _ ->
            when (val v = args.firstOrNull()) {
                null -> "<class 'NoneType'>"
                is Boolean -> "<class 'bool'>"
                is Long, is Int -> "<class 'int'>"
                is Double, is Float -> "<class 'float'>"
                is String -> "<class 'str'>"
                is MutableList<*> -> "<class 'list'>"
                is PyTuple -> "<class 'tuple'>"
                is MutableMap<*, *> -> "<class 'dict'>"
                is LinkedHashSet<*> -> "<class 'set'>"
                is PyInstance -> "<class '${v.clazz.name}'>"
                else -> "<class '${v::class.simpleName}'>"
            }
        })
        env.define("isinstance", PyNativeFunction("isinstance", 2) { args, _ ->
            val obj = args[0]
            val target = args[1]
            when (target) {
                is PyClass -> obj is PyInstance && obj.clazz == target
                is PyNativeFunction -> when (target.name) {
                    "int" -> obj is Long || obj is Int
                    "float" -> obj is Double || obj is Float
                    "str" -> obj is String
                    "bool" -> obj is Boolean
                    "list" -> obj is MutableList<*>
                    "dict" -> obj is MutableMap<*, *>
                    "tuple" -> obj is PyTuple
                    "set" -> obj is Set<*>
                    else -> false
                }
                else -> false
            }
        })
        env.define("ord", PyNativeFunction("ord", 1) { args, _ ->
            val s = pyToString(args.firstOrNull())
            if (s.isEmpty()) throw PythonException("TypeError: ord() expected a character")
            s[0].code.toLong()
        })
        env.define("chr", PyNativeFunction("chr", 1) { args, _ ->
            toLong(args.firstOrNull()).toInt().toChar().toString()
        })
        env.define("open", PyNativeFunction("open", 1) { args, _ ->
            val relPath = pyToString(args.firstOrNull())
            val content = state.folderBridge?.readTextFile(relPath)
                ?: throw PythonException("FileNotFoundError: [Errno 2] No such file: '$relPath'")
            PyFileObject(content)
        })
    }

    private fun resolveModule(name: String, state: EvalState): Any? {
        return when (name) {
            "json" -> PyModule("json", mapOf(
                "dumps" to PyNativeFunction("json.dumps", 1) { args, kwargs ->
                    val indent = (kwargs["indent"] as? Number)?.toInt()
                    toJsonString(args.firstOrNull(), indent)
                },
                "loads" to PyNativeFunction("json.loads", 1) { args, _ ->
                    val raw = pyToString(args.firstOrNull()).trim()
                    when {
                        raw.startsWith("{") -> jsonToPy(JSONObject(raw))
                        raw.startsWith("[") -> jsonToPy(JSONArray(raw))
                        raw == "true" -> true
                        raw == "false" -> false
                        raw == "null" -> null
                        raw.startsWith("\"") && raw.endsWith("\"") -> JSONArray("[$raw]").getString(0)
                        raw.toLongOrNull() != null -> raw.toLong()
                        raw.toDoubleOrNull() != null -> raw.toDouble()
                        else -> throw PythonException("JSONDecodeError: Invalid JSON")
                    }
                }
            ))
            "math" -> PyModule("math", mapOf(
                "pi" to Math.PI,
                "e" to Math.E,
                "sqrt" to PyNativeFunction("math.sqrt", 1) { a, _ -> sqrt(toDouble(a[0])) },
                "floor" to PyNativeFunction("math.floor", 1) { a, _ -> floor(toDouble(a[0])).toLong() },
                "ceil" to PyNativeFunction("math.ceil", 1) { a, _ -> ceil(toDouble(a[0])).toLong() },
                "pow" to PyNativeFunction("math.pow", 2) { a, _ -> toDouble(a[0]).pow(toDouble(a[1])) },
                "sin" to PyNativeFunction("math.sin", 1) { a, _ -> sin(toDouble(a[0])) },
                "cos" to PyNativeFunction("math.cos", 1) { a, _ -> cos(toDouble(a[0])) },
                "tan" to PyNativeFunction("math.tan", 1) { a, _ -> tan(toDouble(a[0])) },
                "log" to PyNativeFunction("math.log", 1) { a, _ -> ln(toDouble(a[0])) },
                "log10" to PyNativeFunction("math.log10", 1) { a, _ -> log10(toDouble(a[0])) },
                "fabs" to PyNativeFunction("math.fabs", 1) { a, _ -> kotlin.math.abs(toDouble(a[0])) }
            ))
            "time" -> PyModule("time", mapOf(
                "time" to PyNativeFunction("time.time", 0) { _, _ -> System.currentTimeMillis() / 1000.0 },
                "time_ns" to PyNativeFunction("time.time_ns", 0) { _, _ -> System.nanoTime() },
                "sleep" to PyNativeFunction("time.sleep", 1) { a, _ ->
                    val ms = (toDouble(a[0]) * 1000.0).toLong().coerceIn(0L, 1500L)
                    if (ms > 0) Thread.sleep(ms)
                    null
                }
            ))
            "datetime" -> {
                val dtClass = PyModule("datetime", mapOf(
                    "now" to PyNativeFunction("datetime.now", 0) { _, _ ->
                        PyDateTime(Date())
                    },
                    "utcnow" to PyNativeFunction("datetime.utcnow", 0) { _, _ ->
                        PyDateTime(Date(), utc = true)
                    }
                ))
                PyModule("datetime", mapOf("datetime" to dtClass))
            }
            "random" -> PyModule("random", mapOf(
                "random" to PyNativeFunction("random.random", 0) { _, _ -> Random.nextDouble() },
                "randint" to PyNativeFunction("random.randint", 2) { a, _ ->
                    val lo = toLong(a[0])
                    val hi = toLong(a[1])
                    Random.nextLong(lo, hi + 1)
                },
                "choice" to PyNativeFunction("random.choice", 1) { a, _ ->
                    val list = pyToIterable(a[0])
                    if (list.isEmpty()) throw PythonException("IndexError: Cannot choose from an empty sequence")
                    list[Random.nextInt(list.size)]
                }
            ))
            "re" -> PyModule("re", mapOf(
                "search" to PyNativeFunction("re.search", 2) { a, _ ->
                    val m = Pattern.compile(pyToString(a[0])).matcher(pyToString(a[1]))
                    if (m.find()) PyRegexMatch(m.group(), m.start(), m.end()) else null
                },
                "match" to PyNativeFunction("re.match", 2) { a, _ ->
                    val m = Pattern.compile(pyToString(a[0])).matcher(pyToString(a[1]))
                    if (m.lookingAt()) PyRegexMatch(m.group(), m.start(), m.end()) else null
                },
                "findall" to PyNativeFunction("re.findall", 2) { a, _ ->
                    val m = Pattern.compile(pyToString(a[0])).matcher(pyToString(a[1]))
                    val out = mutableListOf<Any?>()
                    while (m.find()) out.add(m.group())
                    out
                },
                "sub" to PyNativeFunction("re.sub", 3) { a, _ ->
                    Pattern.compile(pyToString(a[0])).matcher(pyToString(a[2])).replaceAll(pyToString(a[1]))
                }
            ))
            "os" -> {
                val environ = linkedMapOf<Any?, Any?>(
                    "REQUEST_METHOD" to state.request.method,
                    "PATH_INFO" to state.request.path.substringBefore('?'),
                    "QUERY_STRING" to state.request.rawQuery,
                    "SERVER_NAME" to state.request.host,
                    "SERVER_PORT" to state.request.port.toString(),
                    "REMOTE_ADDR" to state.request.clientIp,
                    "CONTENT_TYPE" to (state.request.headers["content-type"] ?: "")
                )
                PyModule("os", mapOf(
                    "environ" to environ,
                    "name" to "posix"
                ))
            }
            "sys" -> PyModule("sys", mapOf(
                "version" to "3.11 (LocalHost Embedded)",
                "platform" to "android"
            ))
            "html" -> PyModule("html", mapOf(
                "escape" to PyNativeFunction("html.escape", 1) { a, _ ->
                    pyToString(a[0])
                        .replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                        .replace("\"", "&quot;")
                        .replace("'", "&#x27;")
                }
            ))
            "base64" -> PyModule("base64", mapOf(
                "b64encode" to PyNativeFunction("base64.b64encode", 1) { a, _ ->
                    Base64.encodeToString(pyToString(a[0]).toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
                },
                "b64decode" to PyNativeFunction("base64.b64decode", 1) { a, _ ->
                    String(Base64.decode(pyToString(a[0]), Base64.DEFAULT), StandardCharsets.UTF_8)
                }
            ))
            "hashlib" -> PyModule("hashlib", mapOf(
                "sha256" to PyNativeFunction("hashlib.sha256", 1) { a, _ ->
                    PyHashObject("SHA-256", pyToString(a.firstOrNull() ?: ""))
                },
                "md5" to PyNativeFunction("hashlib.md5", 1) { a, _ ->
                    PyHashObject("MD5", pyToString(a.firstOrNull() ?: ""))
                }
            ))
            "urllib" -> {
                val parseMod = PyModule("urllib.parse", mapOf(
                    "quote" to PyNativeFunction("quote", 1) { a, _ -> URLEncoder.encode(pyToString(a[0]), "UTF-8") },
                    "unquote" to PyNativeFunction("unquote", 1) { a, _ -> URLDecoder.decode(pyToString(a[0]), "UTF-8") },
                    "parse_qs" to PyNativeFunction("parse_qs", 1) { a, _ ->
                        val out = linkedMapOf<Any?, Any?>()
                        pyToString(a[0]).split('&').filter { it.isNotBlank() }.forEach { pair ->
                            val k = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                            val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                            @Suppress("UNCHECKED_CAST")
                            val list = out.getOrPut(k) { mutableListOf<Any?>() } as MutableList<Any?>
                            list.add(v)
                        }
                        out
                    }
                ))
                PyModule("urllib", mapOf("parse" to parseMod))
            }
            "urllib.parse" -> resolveModule("urllib", state)?.let { (it as PyModule).attrs["parse"] }
            else -> {
                state.loadedLocalModules[name]?.let { return it }
                val fileSrc = state.folderBridge?.readTextFile("$name.py")
                if (fileSrc != null) {
                    val modEnv = Environment(parent = null)
                    installBuiltins(modEnv, state)
                    installRequestVariables(modEnv, state.request, state.storageBridge)
                    val ast = Parser(PythonLexer(fileSrc).tokenize()).parseModule()
                    Evaluator(state).execBlock(ast, modEnv)
                    val mod = PyModule(name, modEnv.snapshotLocals())
                    state.loadedLocalModules[name] = mod
                    mod
                } else null
            }
        }
    }

    // =========================================================================
    // Runtime Data Types
    // =========================================================================

    private interface PyCallable {
        fun acceptsAtLeastOneArg(): Boolean
    }

    private class PyNativeFunction(
        val name: String,
        val minArgs: Int,
        val fn: (List<Any?>, Map<String, Any?>) -> Any?
    ) : PyCallable {
        override fun acceptsAtLeastOneArg(): Boolean = minArgs >= 1
    }

    private class PyUserFunction(
        val name: String,
        val params: List<PyParam>,
        val body: List<Stmt>,
        val closure: Environment
    ) : PyCallable {
        override fun acceptsAtLeastOneArg(): Boolean = params.isNotEmpty()
    }

    private class PyBoundMethod(
        val receiver: Any?,
        val fn: PyCallable
    ) : PyCallable {
        override fun acceptsAtLeastOneArg(): Boolean = fn.acceptsAtLeastOneArg()
    }

    private class PyClass(
        val name: String,
        val methods: Map<String, PyUserFunction>
    ) : PyCallable {
        override fun acceptsAtLeastOneArg(): Boolean = true
    }

    private class PyInstance(
        val clazz: PyClass,
        val fields: MutableMap<String, Any?> = linkedMapOf()
    )

    private data class PyTuple(val items: List<Any?>) {
        override fun toString(): String = if (items.size == 1) {
            "(${pyRepr(items[0])},)"
        } else {
            "(${items.joinToString(", ") { pyRepr(it) }})"
        }
    }

    private class PyModule(val name: String, val attrs: Map<String, Any?>)

    private class PyFileObject(private val content: String) {
        fun read(): String = content
        fun readlines(): MutableList<Any?> = content.lines().toMutableList()
    }

    private class PyDateTime(private val date: Date, private val utc: Boolean = false) {
        fun isoformat(): String {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                if (utc) timeZone = TimeZone.getTimeZone("UTC")
            }
            return fmt.format(date)
        }
        fun strftime(pattern: String): String {
            val javaPattern = pattern
                .replace("%Y", "yyyy")
                .replace("%m", "MM")
                .replace("%d", "dd")
                .replace("%H", "HH")
                .replace("%M", "mm")
                .replace("%S", "ss")
            return SimpleDateFormat(javaPattern, Locale.US).format(date)
        }
        override fun toString(): String = isoformat()
    }

    private class PyRegexMatch(private val matched: String, private val startIdx: Int, private val endIdx: Int) {
        fun group(): String = matched
        fun start(): Long = startIdx.toLong()
        fun end(): Long = endIdx.toLong()
    }

    private class PyHashObject(private val alg: String, private var data: String) {
        fun update(s: String) { data += s }
        fun hexdigest(): String {
            val bytes = MessageDigest.getInstance(alg).digest(data.toByteArray(StandardCharsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }

    private data class PyParam(val name: String, val defaultExpr: Expr? = null, val isVarArgs: Boolean = false, val isKwArgs: Boolean = false)

    private class Environment(val parent: Environment?) {
        private val values = linkedMapOf<String, Any?>()
        private val globals = mutableSetOf<String>()

        fun declareGlobal(name: String) { globals.add(name) }

        fun define(name: String, value: Any?) {
            values[name] = value
        }

        fun assign(name: String, value: Any?, rootEnv: Environment) {
            if (name in globals) {
                rootEnv.values[name] = value
            } else {
                values[name] = value
            }
        }

        fun get(name: String): Any? {
            if (values.containsKey(name)) return values[name]
            if (parent != null) return parent.get(name)
            throw PythonException("NameError: name '$name' is not defined")
        }

        fun getLocalOrNull(name: String): Any? = values[name]

        fun delete(name: String) {
            if (values.containsKey(name)) {
                values.remove(name)
            } else if (parent != null) {
                parent.delete(name)
            } else {
                throw PythonException("NameError: name '$name' is not defined")
            }
        }

        fun snapshotLocals(): Map<String, Any?> = values.toMap()
    }

    private class EvalState(
        val stdout: StringBuilder,
        val deadlineMs: Long,
        val maxSteps: Int,
        val storageBridge: PythonStorageBridge?,
        val folderBridge: PythonFolderBridge?,
        val request: PythonRequestContext,
        val rootEnv: Environment
    ) {
        var steps: Int = 0
        val loadedLocalModules = mutableMapOf<String, PyModule>()

        fun tick() {
            steps++
            if (steps > maxSteps) {
                throw PythonException("RuntimeError: Limite de instruções excedido ($maxSteps)")
            }
            if ((steps and 1023) == 0 && System.currentTimeMillis() > deadlineMs) {
                throw PythonException("TimeoutError: Execução do script Python excedeu o tempo limite")
            }
        }
    }

    // =========================================================================
    // PythonLexer extracted to PythonLexer.kt
    // =========================================================================

    // =========================================================================
    // AST Nodes
    // =========================================================================

    private sealed interface Stmt
    private data class ExprStmt(val expr: Expr) : Stmt
    private data class AssignStmt(val targets: List<Expr>, val value: Expr) : Stmt
    private data class AugAssignStmt(val target: Expr, val op: String, val value: Expr) : Stmt
    private data class ReturnStmt(val value: Expr?) : Stmt
    private data object BreakStmt : Stmt
    private data object ContinueStmt : Stmt
    private data object PassStmt : Stmt
    private data class DelStmt(val target: Expr) : Stmt
    private data class GlobalStmt(val names: List<String>) : Stmt
    private data class AssertStmt(val test: Expr, val msg: Expr?) : Stmt
    private data class RaiseStmt(val name: String, val msg: Expr?) : Stmt
    private data class IfStmt(val branches: List<Pair<Expr, List<Stmt>>>, val elseBody: List<Stmt>) : Stmt
    private data class WhileStmt(val test: Expr, val body: List<Stmt>, val elseBody: List<Stmt>) : Stmt
    private data class ForStmt(val target: Expr, val iter: Expr, val body: List<Stmt>, val elseBody: List<Stmt>) : Stmt
    private data class DefStmt(val name: String, val params: List<PyParam>, val body: List<Stmt>) : Stmt
    private data class ClassStmt(val name: String, val body: List<Stmt>) : Stmt
    private data class ImportStmt(val aliases: List<Pair<String, String?>>) : Stmt
    private data class FromImportStmt(val module: String, val names: List<Pair<String, String?>>) : Stmt
    private data class TryStmt(
        val tryBody: List<Stmt>,
        val handlers: List<Triple<String?, String?, List<Stmt>>>,
        val finallyBody: List<Stmt>
    ) : Stmt
    private data class WithStmt(val expr: Expr, val asName: String?, val body: List<Stmt>) : Stmt

    private sealed interface Expr
    private data class LiteralExpr(val value: Any?) : Expr
    private data class NameExpr(val name: String) : Expr
    private data class ListExpr(val elements: List<Expr>) : Expr
    private data class TupleExpr(val elements: List<Expr>) : Expr
    private data class SetExpr(val elements: List<Expr>) : Expr
    private data class DictExpr(val entries: List<Pair<Expr, Expr>>) : Expr
    private data class ListCompExpr(val elt: Expr, val target: Expr, val iter: Expr, val cond: Expr?) : Expr
    private data class DictCompExpr(val key: Expr, val value: Expr, val target: Expr, val iter: Expr, val cond: Expr?) : Expr
    private data class UnaryExpr(val op: String, val operand: Expr) : Expr
    private data class BinaryExpr(val left: Expr, val op: String, val right: Expr) : Expr
    private data class BoolExpr(val op: String, val left: Expr, val right: Expr) : Expr
    private data class CompareExpr(val left: Expr, val ops: List<String>, val rights: List<Expr>) : Expr
    private data class IfExpr(val test: Expr, val body: Expr, val orelse: Expr) : Expr
    private data class AttrExpr(val obj: Expr, val attr: String) : Expr
    private data class SubscriptExpr(val obj: Expr, val index: Expr?, val end: Expr?, val step: Expr?, val isSlice: Boolean) : Expr
    private data class CallExpr(val callee: Expr, val args: List<CallArg>) : Expr
    private data class LambdaExpr(val params: List<PyParam>, val body: Expr) : Expr
    private data class FStringExpr(val raw: String) : Expr

    private data class CallArg(val name: String?, val expr: Expr, val isStar: Boolean = false, val isDoubleStar: Boolean = false)

    // =========================================================================
    // Parser
    // =========================================================================

    private class Parser(private val tokens: List<PyToken>) {
        private var pos = 0

        private fun peek(offset: Int = 0): PyToken = tokens.getOrElse(pos + offset) { tokens.last() }
        private fun advance(): PyToken = tokens[pos++]
        private fun check(type: PyTokenType, lexeme: String? = null): Boolean {
            val t = peek()
            return t.type == type && (lexeme == null || t.lexeme == lexeme)
        }
        private fun match(type: PyTokenType, lexeme: String? = null): Boolean {
            if (check(type, lexeme)) {
                advance()
                return true
            }
            return false
        }
        private fun expect(type: PyTokenType, lexeme: String? = null): PyToken {
            if (!check(type, lexeme)) {
                val t = peek()
                throw PythonException("SyntaxError: expected ${lexeme ?: type} but got '${t.lexeme}' at line ${t.line}")
            }
            return advance()
        }
        private fun skipNewlines() {
            while (match(PyTokenType.NEWLINE)) {}
        }

        fun parseModule(): List<Stmt> {
            val stmts = mutableListOf<Stmt>()
            skipNewlines()
            while (!check(PyTokenType.EOF)) {
                stmts.addAll(parseStmt())
                skipNewlines()
            }
            return stmts
        }

        private fun parseBlock(): List<Stmt> {
            expect(PyTokenType.OP, ":")
            if (!check(PyTokenType.NEWLINE)) {
                return parseSimpleLine()
            }
            skipNewlines()
            expect(PyTokenType.INDENT)
            val stmts = mutableListOf<Stmt>()
            while (!check(PyTokenType.DEDENT) && !check(PyTokenType.EOF)) {
                skipNewlines()
                if (check(PyTokenType.DEDENT) || check(PyTokenType.EOF)) break
                stmts.addAll(parseStmt())
                skipNewlines()
            }
            match(PyTokenType.DEDENT)
            return stmts
        }

        private fun parseStmt(): List<Stmt> {
            val t = peek()
            if (t.type == PyTokenType.KEYWORD) {
                return when (t.lexeme) {
                    "if" -> listOf(parseIf())
                    "while" -> listOf(parseWhile())
                    "for" -> listOf(parseFor())
                    "def" -> listOf(parseDef())
                    "class" -> listOf(parseClass())
                    "try" -> listOf(parseTry())
                    "with" -> listOf(parseWith())
                    else -> parseSimpleLine()
                }
            }
            return parseSimpleLine()
        }

        private fun parseSimpleLine(): List<Stmt> {
            val stmts = mutableListOf<Stmt>()
            stmts.add(parseSimpleStmt())
            while (match(PyTokenType.OP, ";")) {
                if (check(PyTokenType.NEWLINE) || check(PyTokenType.EOF) || check(PyTokenType.DEDENT)) break
                stmts.add(parseSimpleStmt())
            }
            if (!check(PyTokenType.EOF) && !check(PyTokenType.DEDENT)) {
                match(PyTokenType.NEWLINE)
            }
            return stmts
        }

        private fun parseSimpleStmt(): Stmt {
            val t = peek()
            if (t.type == PyTokenType.KEYWORD) {
                when (t.lexeme) {
                    "return" -> {
                        advance()
                        val v = if (check(PyTokenType.NEWLINE) || check(PyTokenType.OP, ";") || check(PyTokenType.EOF) || check(PyTokenType.DEDENT)) {
                            null
                        } else {
                            parseTupleOrExpr()
                        }
                        return ReturnStmt(v)
                    }
                    "break" -> { advance(); return BreakStmt }
                    "continue" -> { advance(); return ContinueStmt }
                    "pass" -> { advance(); return PassStmt }
                    "del" -> { advance(); return DelStmt(parseExpr()) }
                    "global", "nonlocal" -> {
                        advance()
                        val names = mutableListOf(expect(PyTokenType.IDENT).lexeme)
                        while (match(PyTokenType.OP, ",")) names.add(expect(PyTokenType.IDENT).lexeme)
                        return GlobalStmt(names)
                    }
                    "assert" -> {
                        advance()
                        val test = parseExpr()
                        val msg = if (match(PyTokenType.OP, ",")) parseExpr() else null
                        return AssertStmt(test, msg)
                    }
                    "raise" -> {
                        advance()
                        if (check(PyTokenType.NEWLINE) || check(PyTokenType.EOF)) return RaiseStmt("RuntimeError", null)
                        val expr = parseExpr()
                        return when (expr) {
                            is CallExpr -> RaiseStmt((expr.callee as? NameExpr)?.name ?: "Exception", expr.args.firstOrNull()?.expr)
                            is NameExpr -> RaiseStmt(expr.name, null)
                            else -> RaiseStmt("Exception", expr)
                        }
                    }
                    "import" -> return parseImport()
                    "from" -> return parseFromImport()
                }
            }

            val first = parseTupleOrExpr()
            val augOps = setOf("+=", "-=", "*=", "/=", "//=", "%=")
            if (peek().type == PyTokenType.OP && peek().lexeme in augOps) {
                val op = advance().lexeme
                val rhs = parseTupleOrExpr()
                return AugAssignStmt(first, op, rhs)
            }
            if (match(PyTokenType.OP, "=")) {
                val targets = mutableListOf(first)
                var rhs = parseTupleOrExpr()
                while (match(PyTokenType.OP, "=")) {
                    targets.add(rhs)
                    rhs = parseTupleOrExpr()
                }
                return AssignStmt(targets, rhs)
            }
            return ExprStmt(first)
        }

        private fun parseImport(): ImportStmt {
            expect(PyTokenType.KEYWORD, "import")
            val aliases = mutableListOf<Pair<String, String?>>()
            do {
                val modParts = mutableListOf(expect(PyTokenType.IDENT).lexeme)
                while (match(PyTokenType.OP, ".")) modParts.add(expect(PyTokenType.IDENT).lexeme)
                val alias = if (match(PyTokenType.KEYWORD, "as")) expect(PyTokenType.IDENT).lexeme else null
                aliases.add(modParts.joinToString(".") to alias)
            } while (match(PyTokenType.OP, ","))
            return ImportStmt(aliases)
        }

        private fun parseFromImport(): FromImportStmt {
            expect(PyTokenType.KEYWORD, "from")
            val modParts = mutableListOf(expect(PyTokenType.IDENT).lexeme)
            while (match(PyTokenType.OP, ".")) modParts.add(expect(PyTokenType.IDENT).lexeme)
            expect(PyTokenType.KEYWORD, "import")
            val names = mutableListOf<Pair<String, String?>>()
            val paren = match(PyTokenType.OP, "(")
            do {
                if (match(PyTokenType.OP, "*")) {
                    names.add("*" to null)
                } else {
                    val name = expect(PyTokenType.IDENT).lexeme
                    val alias = if (match(PyTokenType.KEYWORD, "as")) expect(PyTokenType.IDENT).lexeme else null
                    names.add(name to alias)
                }
            } while (match(PyTokenType.OP, ",") && !(paren && check(PyTokenType.OP, ")")))
            if (paren) expect(PyTokenType.OP, ")")
            return FromImportStmt(modParts.joinToString("."), names)
        }

        private fun parseIf(): IfStmt {
            expect(PyTokenType.KEYWORD, "if")
            val branches = mutableListOf<Pair<Expr, List<Stmt>>>()
            val cond = parseExpr()
            val body = parseBlock()
            branches.add(cond to body)
            skipNewlines()
            while (match(PyTokenType.KEYWORD, "elif")) {
                val elifCond = parseExpr()
                val elifBody = parseBlock()
                branches.add(elifCond to elifBody)
                skipNewlines()
            }
            val elseBody = if (match(PyTokenType.KEYWORD, "else")) parseBlock() else emptyList()
            return IfStmt(branches, elseBody)
        }

        private fun parseWhile(): WhileStmt {
            expect(PyTokenType.KEYWORD, "while")
            val test = parseExpr()
            val body = parseBlock()
            skipNewlines()
            val elseBody = if (match(PyTokenType.KEYWORD, "else")) parseBlock() else emptyList()
            return WhileStmt(test, body, elseBody)
        }

        private fun parseFor(): ForStmt {
            expect(PyTokenType.KEYWORD, "for")
            val targets = mutableListOf(parseExprNoIf())
            while (match(PyTokenType.OP, ",")) {
                if (check(PyTokenType.KEYWORD, "in")) break
                targets.add(parseExprNoIf())
            }
            val target = if (targets.size == 1) targets[0] else TupleExpr(targets)
            expect(PyTokenType.KEYWORD, "in")
            val iter = parseTupleOrExpr()
            val body = parseBlock()
            skipNewlines()
            val elseBody = if (match(PyTokenType.KEYWORD, "else")) parseBlock() else emptyList()
            return ForStmt(target, iter, body, elseBody)
        }

        private fun parseDef(): DefStmt {
            expect(PyTokenType.KEYWORD, "def")
            val name = expect(PyTokenType.IDENT).lexeme
            expect(PyTokenType.OP, "(")
            val params = parseParamList(PyTokenType.OP, ")")
            expect(PyTokenType.OP, ")")
            if (match(PyTokenType.OP, "->")) {
                parseExpr() // ignore return type annotation
            }
            val body = parseBlock()
            return DefStmt(name, params, body)
        }

        private fun parseParamList(endType: PyTokenType, endLexeme: String): List<PyParam> {
            val params = mutableListOf<PyParam>()
            while (!check(endType, endLexeme) && !check(PyTokenType.EOF)) {
                var isVar = false
                var isKw = false
                if (match(PyTokenType.OP, "**")) isKw = true
                else if (match(PyTokenType.OP, "*")) isVar = true

                val name = expect(PyTokenType.IDENT).lexeme
                if (match(PyTokenType.OP, ":")) {
                    parseExpr() // type annotation
                }
                val defVal = if (match(PyTokenType.OP, "=")) parseExpr() else null
                params.add(PyParam(name, defVal, isVar, isKw))
                if (!match(PyTokenType.OP, ",")) break
            }
            return params
        }

        private fun parseClass(): ClassStmt {
            expect(PyTokenType.KEYWORD, "class")
            val name = expect(PyTokenType.IDENT).lexeme
            if (match(PyTokenType.OP, "(")) {
                while (!check(PyTokenType.OP, ")") && !check(PyTokenType.EOF)) advance()
                expect(PyTokenType.OP, ")")
            }
            val body = parseBlock()
            return ClassStmt(name, body)
        }

        private fun parseTry(): TryStmt {
            expect(PyTokenType.KEYWORD, "try")
            val tryBody = parseBlock()
            skipNewlines()
            val handlers = mutableListOf<Triple<String?, String?, List<Stmt>>>()
            while (match(PyTokenType.KEYWORD, "except")) {
                var excType: String? = null
                var excAlias: String? = null
                if (!check(PyTokenType.OP, ":")) {
                    excType = advance().lexeme
                    while (match(PyTokenType.OP, ".")) excType += "." + advance().lexeme
                    if (match(PyTokenType.KEYWORD, "as")) excAlias = expect(PyTokenType.IDENT).lexeme
                }
                val handlerBody = parseBlock()
                handlers.add(Triple(excType, excAlias, handlerBody))
                skipNewlines()
            }
            if (match(PyTokenType.KEYWORD, "else")) {
                parseBlock()
                skipNewlines()
            }
            val finallyBody = if (match(PyTokenType.KEYWORD, "finally")) parseBlock() else emptyList()
            return TryStmt(tryBody, handlers, finallyBody)
        }

        private fun parseWith(): WithStmt {
            expect(PyTokenType.KEYWORD, "with")
            val expr = parseExpr()
            val asName = if (match(PyTokenType.KEYWORD, "as")) expect(PyTokenType.IDENT).lexeme else null
            val body = parseBlock()
            return WithStmt(expr, asName, body)
        }

        private fun parseTupleOrExpr(): Expr {
            val first = parseExpr()
            if (!match(PyTokenType.OP, ",")) return first
            val items = mutableListOf(first)
            while (!check(PyTokenType.NEWLINE) && !check(PyTokenType.OP, "=") && !check(PyTokenType.OP, ";") &&
                !check(PyTokenType.EOF) && !check(PyTokenType.DEDENT) && !check(PyTokenType.OP, ":") &&
                !check(PyTokenType.OP, ")") && !check(PyTokenType.OP, "]")
            ) {
                items.add(parseExpr())
                if (!match(PyTokenType.OP, ",")) break
            }
            return TupleExpr(items)
        }

        private fun parseExpr(): Expr {
            if (check(PyTokenType.KEYWORD, "lambda")) {
                advance()
                val params = parseParamList(PyTokenType.OP, ":")
                expect(PyTokenType.OP, ":")
                return LambdaExpr(params, parseExpr())
            }
            val body = parseOr()
            if (match(PyTokenType.KEYWORD, "if")) {
                val test = parseOr()
                expect(PyTokenType.KEYWORD, "else")
                val orelse = parseExpr()
                return IfExpr(test, body, orelse)
            }
            return body
        }

        private fun parseExprNoIf(): Expr = parseOr()

        private fun parseOr(): Expr {
            var left = parseAnd()
            while (match(PyTokenType.KEYWORD, "or")) {
                left = BoolExpr("or", left, parseAnd())
            }
            return left
        }

        private fun parseAnd(): Expr {
            var left = parseNot()
            while (match(PyTokenType.KEYWORD, "and")) {
                left = BoolExpr("and", left, parseNot())
            }
            return left
        }

        private fun parseNot(): Expr {
            if (match(PyTokenType.KEYWORD, "not")) {
                return UnaryExpr("not", parseNot())
            }
            return parseCompare()
        }

        private fun parseCompare(): Expr {
            val left = parseAdd()
            val ops = mutableListOf<String>()
            val rights = mutableListOf<Expr>()
            while (true) {
                val op = when {
                    peek().type == PyTokenType.OP && peek().lexeme in setOf("==", "!=", "<", "<=", ">", ">=") -> advance().lexeme
                    match(PyTokenType.KEYWORD, "in") -> "in"
                    match(PyTokenType.KEYWORD, "not") -> {
                        expect(PyTokenType.KEYWORD, "in")
                        "not in"
                    }
                    match(PyTokenType.KEYWORD, "is") -> {
                        if (match(PyTokenType.KEYWORD, "not")) "is not" else "is"
                    }
                    else -> null
                } ?: break
                ops.add(op)
                rights.add(parseAdd())
            }
            return if (ops.isEmpty()) left else CompareExpr(left, ops, rights)
        }

        private fun parseAdd(): Expr {
            var left = parseMul()
            while (peek().type == PyTokenType.OP && (peek().lexeme == "+" || peek().lexeme == "-")) {
                val op = advance().lexeme
                left = BinaryExpr(left, op, parseMul())
            }
            return left
        }

        private fun parseMul(): Expr {
            var left = parseUnary()
            while (peek().type == PyTokenType.OP && peek().lexeme in setOf("*", "/", "//", "%")) {
                val op = advance().lexeme
                left = BinaryExpr(left, op, parseUnary())
            }
            return left
        }

        private fun parseUnary(): Expr {
            if (peek().type == PyTokenType.OP && (peek().lexeme == "-" || peek().lexeme == "+")) {
                val op = advance().lexeme
                return UnaryExpr(op, parseUnary())
            }
            return parsePower()
        }

        private fun parsePower(): Expr {
            val left = parsePostfix()
            if (match(PyTokenType.OP, "**")) {
                return BinaryExpr(left, "**", parseUnary())
            }
            return left
        }

        private fun parsePostfix(): Expr {
            var expr = parsePrimary()
            while (true) {
                expr = when {
                    match(PyTokenType.OP, ".") -> {
                        val attr = expect(PyTokenType.IDENT).lexeme
                        AttrExpr(expr, attr)
                    }
                    match(PyTokenType.OP, "(") -> {
                        val args = mutableListOf<CallArg>()
                        while (!check(PyTokenType.OP, ")") && !check(PyTokenType.EOF)) {
                            when {
                                match(PyTokenType.OP, "**") -> args.add(CallArg(null, parseExpr(), isDoubleStar = true))
                                match(PyTokenType.OP, "*") -> args.add(CallArg(null, parseExpr(), isStar = true))
                                peek().type == PyTokenType.IDENT && peek(1).type == PyTokenType.OP && peek(1).lexeme == "=" -> {
                                    val argName = advance().lexeme
                                    advance() // =
                                    args.add(CallArg(argName, parseExpr()))
                                }
                                else -> args.add(CallArg(null, parseExpr()))
                            }
                            if (!match(PyTokenType.OP, ",")) break
                        }
                        expect(PyTokenType.OP, ")")
                        CallExpr(expr, args)
                    }
                    match(PyTokenType.OP, "[") -> {
                        val start = if (check(PyTokenType.OP, ":")) null else parseExpr()
                        if (match(PyTokenType.OP, ":")) {
                            val end = if (check(PyTokenType.OP, ":") || check(PyTokenType.OP, "]")) null else parseExpr()
                            val step = if (match(PyTokenType.OP, ":")) {
                                if (check(PyTokenType.OP, "]")) null else parseExpr()
                            } else null
                            expect(PyTokenType.OP, "]")
                            SubscriptExpr(expr, start, end, step, isSlice = true)
                        } else {
                            expect(PyTokenType.OP, "]")
                            SubscriptExpr(expr, start, null, null, isSlice = false)
                        }
                    }
                    else -> return expr
                }
            }
        }

        private fun parsePrimary(): Expr {
            val t = peek()
            return when (t.type) {
                PyTokenType.INT -> { advance(); LiteralExpr(t.lexeme.toLong()) }
                PyTokenType.FLOAT -> { advance(); LiteralExpr(t.lexeme.toDouble()) }
                PyTokenType.STRING -> { advance(); LiteralExpr(t.lexeme) }
                PyTokenType.FSTRING -> { advance(); FStringExpr(t.lexeme) }
                PyTokenType.IDENT -> { advance(); NameExpr(t.lexeme) }
                PyTokenType.KEYWORD -> when (t.lexeme) {
                    "True" -> { advance(); LiteralExpr(true) }
                    "False" -> { advance(); LiteralExpr(false) }
                    "None" -> { advance(); LiteralExpr(null) }
                    else -> throw PythonException("SyntaxError: unexpected keyword '${t.lexeme}' at line ${t.line}")
                }
                PyTokenType.OP -> when (t.lexeme) {
                    "(" -> {
                        advance()
                        if (match(PyTokenType.OP, ")")) return TupleExpr(emptyList())
                        val first = parseExpr()
                        if (match(PyTokenType.OP, ",")) {
                            val items = mutableListOf(first)
                            while (!check(PyTokenType.OP, ")") && !check(PyTokenType.EOF)) {
                                items.add(parseExpr())
                                if (!match(PyTokenType.OP, ",")) break
                            }
                            expect(PyTokenType.OP, ")")
                            TupleExpr(items)
                        } else {
                            expect(PyTokenType.OP, ")")
                            first
                        }
                    }
                    "[" -> {
                        advance()
                        if (match(PyTokenType.OP, "]")) return ListExpr(emptyList())
                        val first = parseExpr()
                        if (match(PyTokenType.KEYWORD, "for")) {
                            val target = parseForTarget()
                            expect(PyTokenType.KEYWORD, "in")
                            val iter = parseOr()
                            val cond = if (match(PyTokenType.KEYWORD, "if")) parseExpr() else null
                            expect(PyTokenType.OP, "]")
                            ListCompExpr(first, target, iter, cond)
                        } else {
                            val items = mutableListOf(first)
                            while (match(PyTokenType.OP, ",")) {
                                if (check(PyTokenType.OP, "]")) break
                                items.add(parseExpr())
                            }
                            expect(PyTokenType.OP, "]")
                            ListExpr(items)
                        }
                    }
                    "{" -> {
                        advance()
                        if (match(PyTokenType.OP, "}")) return DictExpr(emptyList())
                        val firstKey = parseExpr()
                        if (match(PyTokenType.OP, ":")) {
                            val firstVal = parseExpr()
                            if (match(PyTokenType.KEYWORD, "for")) {
                                val target = parseForTarget()
                                expect(PyTokenType.KEYWORD, "in")
                                val iter = parseOr()
                                val cond = if (match(PyTokenType.KEYWORD, "if")) parseExpr() else null
                                expect(PyTokenType.OP, "}")
                                DictCompExpr(firstKey, firstVal, target, iter, cond)
                            } else {
                                val entries = mutableListOf(firstKey to firstVal)
                                while (match(PyTokenType.OP, ",")) {
                                    if (check(PyTokenType.OP, "}")) break
                                    val k = parseExpr()
                                    expect(PyTokenType.OP, ":")
                                    val v = parseExpr()
                                    entries.add(k to v)
                                }
                                expect(PyTokenType.OP, "}")
                                DictExpr(entries)
                            }
                        } else {
                            val items = mutableListOf(firstKey)
                            while (match(PyTokenType.OP, ",")) {
                                if (check(PyTokenType.OP, "}")) break
                                items.add(parseExpr())
                            }
                            expect(PyTokenType.OP, "}")
                            SetExpr(items)
                        }
                    }
                    else -> throw PythonException("SyntaxError: unexpected '${t.lexeme}' at line ${t.line}")
                }
                else -> throw PythonException("SyntaxError: unexpected PyToken '${t.lexeme}' at line ${t.line}")
            }
        }

        private fun parseForTarget(): Expr {
            val targets = mutableListOf(parsePostfix())
            while (match(PyTokenType.OP, ",")) {
                if (check(PyTokenType.KEYWORD, "in")) break
                targets.add(parsePostfix())
            }
            return if (targets.size == 1) targets[0] else TupleExpr(targets)
        }
    }

    // =========================================================================
    // Evaluator
    // =========================================================================

    private inner class Evaluator(private val state: EvalState) {

        fun execBlock(stmts: List<Stmt>, env: Environment) {
            for (stmt in stmts) {
                state.tick()
                execStmt(stmt, env)
            }
        }

        private fun execStmt(stmt: Stmt, env: Environment) {
            when (stmt) {
                is ExprStmt -> evalExpr(stmt.expr, env)
                is PassStmt -> Unit
                is BreakStmt -> throw BreakSignal()
                is ContinueStmt -> throw ContinueSignal()
                is ReturnStmt -> throw ReturnSignal(stmt.value?.let { evalExpr(it, env) })
                is GlobalStmt -> stmt.names.forEach { env.declareGlobal(it) }
                is AssertStmt -> {
                    if (!isTruthy(evalExpr(stmt.test, env))) {
                        val msg = stmt.msg?.let { pyToString(evalExpr(it, env)) } ?: "Assertion failed"
                        throw UserRaiseSignal("AssertionError", msg)
                    }
                }
                is RaiseStmt -> {
                    val msg = stmt.msg?.let { pyToString(evalExpr(it, env)) } ?: ""
                    throw UserRaiseSignal(stmt.name, msg)
                }
                is DelStmt -> execDelete(stmt.target, env)
                is AssignStmt -> {
                    val value = evalExpr(stmt.value, env)
                    stmt.targets.forEach { target -> assignTarget(target, value, env) }
                }
                is AugAssignStmt -> {
                    val cur = evalExpr(stmt.target, env)
                    val rhs = evalExpr(stmt.value, env)
                    val binOp = stmt.op.removeSuffix("=")
                    val updated = evalBinaryOp(cur, binOp, rhs)
                    assignTarget(stmt.target, updated, env)
                }
                is IfStmt -> {
                    var matched = false
                    for ((cond, body) in stmt.branches) {
                        if (isTruthy(evalExpr(cond, env))) {
                            execBlock(body, env)
                            matched = true
                            break
                        }
                    }
                    if (!matched && stmt.elseBody.isNotEmpty()) {
                        execBlock(stmt.elseBody, env)
                    }
                }
                is WhileStmt -> {
                    var broke = false
                    while (isTruthy(evalExpr(stmt.test, env))) {
                        state.tick()
                        try {
                            execBlock(stmt.body, env)
                        } catch (_: ContinueSignal) {
                            continue
                        } catch (_: BreakSignal) {
                            broke = true
                            break
                        }
                    }
                    if (!broke && stmt.elseBody.isNotEmpty()) execBlock(stmt.elseBody, env)
                }
                is ForStmt -> {
                    val items = pyToIterable(evalExpr(stmt.iter, env))
                    var broke = false
                    for (item in items) {
                        state.tick()
                        assignTarget(stmt.target, item, env)
                        try {
                            execBlock(stmt.body, env)
                        } catch (_: ContinueSignal) {
                            continue
                        } catch (_: BreakSignal) {
                            broke = true
                            break
                        }
                    }
                    if (!broke && stmt.elseBody.isNotEmpty()) execBlock(stmt.elseBody, env)
                }
                is DefStmt -> {
                    val fn = PyUserFunction(stmt.name, stmt.params, stmt.body, env)
                    env.define(stmt.name, fn)
                }
                is ClassStmt -> {
                    val classEnv = Environment(env)
                    execBlock(stmt.body, classEnv)
                    val methods = classEnv.snapshotLocals()
                        .filterValues { it is PyUserFunction }
                        .mapValues { it.value as PyUserFunction }
                    env.define(stmt.name, PyClass(stmt.name, methods))
                }
                is ImportStmt -> {
                    for ((modName, alias) in stmt.aliases) {
                        val mod = resolveModule(modName, state)
                            ?: throw PythonException("ModuleNotFoundError: No module named '$modName'")
                        if (alias != null) {
                            env.define(alias, mod)
                        } else {
                            val rootName = modName.substringBefore('.')
                            val rootMod = resolveModule(rootName, state) ?: mod
                            env.define(rootName, rootMod)
                        }
                    }
                }
                is FromImportStmt -> {
                    val mod = resolveModule(stmt.module, state)
                        ?: throw PythonException("ModuleNotFoundError: No module named '${stmt.module}'")
                    val attrs = when (mod) {
                        is PyModule -> mod.attrs
                        else -> emptyMap()
                    }
                    for ((name, alias) in stmt.names) {
                        if (name == "*") {
                            attrs.forEach { (k, v) -> if (!k.startsWith("_")) env.define(k, v) }
                        } else {
                            if (!attrs.containsKey(name)) {
                                throw PythonException("ImportError: cannot import name '$name' from '${stmt.module}'")
                            }
                            env.define(alias ?: name, attrs[name])
                        }
                    }
                }
                is TryStmt -> {
                    try {
                        execBlock(stmt.tryBody, env)
                    } catch (ex: Throwable) {
                        if (ex is ReturnSignal || ex is BreakSignal || ex is ContinueSignal) throw ex
                        val handled = stmt.handlers.firstOrNull { (excType, _, _) ->
                            excType == null || excType == "Exception" ||
                                (ex is UserRaiseSignal && excType == ex.errorName) ||
                                ex.message?.startsWith(excType) == true
                        }
                        if (handled != null) {
                            val (_, alias, body) = handled
                            if (alias != null) env.define(alias, ex.message ?: "error")
                            execBlock(body, env)
                        } else {
                            throw ex
                        }
                    } finally {
                        if (stmt.finallyBody.isNotEmpty()) execBlock(stmt.finallyBody, env)
                    }
                }
                is WithStmt -> {
                    val res = evalExpr(stmt.expr, env)
                    if (stmt.asName != null) env.define(stmt.asName, res)
                    execBlock(stmt.body, env)
                }
            }
        }

        private fun assignTarget(target: Expr, value: Any?, env: Environment) {
            when (target) {
                is NameExpr -> env.assign(target.name, value, state.rootEnv)
                is TupleExpr -> {
                    val items = pyToIterable(value)
                    if (items.size != target.elements.size) {
                        throw PythonException("ValueError: cannot unpack ${items.size} values into ${target.elements.size}")
                    }
                    target.elements.forEachIndexed { idx, elem -> assignTarget(elem, items[idx], env) }
                }
                is ListExpr -> {
                    val items = pyToIterable(value)
                    if (items.size != target.elements.size) {
                        throw PythonException("ValueError: cannot unpack ${items.size} values into ${target.elements.size}")
                    }
                    target.elements.forEachIndexed { idx, elem -> assignTarget(elem, items[idx], env) }
                }
                is AttrExpr -> {
                    val obj = evalExpr(target.obj, env)
                    if (obj is PyInstance) {
                        obj.fields[target.attr] = value
                    } else {
                        throw PythonException("AttributeError: cannot set attribute '${target.attr}'")
                    }
                }
                is SubscriptExpr -> {
                    val container = evalExpr(target.obj, env)
                    val idxVal = target.index?.let { evalExpr(it, env) }
                    when (container) {
                        is MutableList<*> -> {
                            @Suppress("UNCHECKED_CAST")
                            val list = container as MutableList<Any?>
                            val idx = normalizeIndex(toLong(idxVal).toInt(), list.size)
                            list[idx] = value
                        }
                        is MutableMap<*, *> -> {
                            @Suppress("UNCHECKED_CAST")
                            val map = container as MutableMap<Any?, Any?>
                            map[idxVal] = value
                        }
                        else -> throw PythonException("TypeError: object does not support item assignment")
                    }
                }
                else -> throw PythonException("SyntaxError: invalid assignment target")
            }
        }

        private fun execDelete(target: Expr, env: Environment) {
            when (target) {
                is NameExpr -> env.delete(target.name)
                is SubscriptExpr -> {
                    val container = evalExpr(target.obj, env)
                    val key = target.index?.let { evalExpr(it, env) }
                    when (container) {
                        is MutableMap<*, *> -> {
                            @Suppress("UNCHECKED_CAST")
                            (container as MutableMap<Any?, Any?>).remove(key)
                        }
                        is MutableList<*> -> {
                            @Suppress("UNCHECKED_CAST")
                            val list = container as MutableList<Any?>
                            list.removeAt(normalizeIndex(toLong(key).toInt(), list.size))
                        }
                        else -> throw PythonException("TypeError: object doesn't support item deletion")
                    }
                }
                else -> throw PythonException("SyntaxError: cannot delete target")
            }
        }

        fun evalExpr(expr: Expr, env: Environment): Any? {
            state.tick()
            return when (expr) {
                is LiteralExpr -> expr.value
                is NameExpr -> env.get(expr.name)
                is ListExpr -> expr.elements.map { evalExpr(it, env) }.toMutableList()
                is TupleExpr -> PyTuple(expr.elements.map { evalExpr(it, env) })
                is SetExpr -> expr.elements.map { evalExpr(it, env) }.toCollection(linkedSetOf())
                is DictExpr -> linkedMapOf<Any?, Any?>().apply {
                    expr.entries.forEach { (k, v) -> put(evalExpr(k, env), evalExpr(v, env)) }
                }
                is ListCompExpr -> {
                    val out = mutableListOf<Any?>()
                    val compEnv = Environment(env)
                    for (item in pyToIterable(evalExpr(expr.iter, env))) {
                        assignTarget(expr.target, item, compEnv)
                        if (expr.cond == null || isTruthy(evalExpr(expr.cond, compEnv))) {
                            out.add(evalExpr(expr.elt, compEnv))
                        }
                    }
                    out
                }
                is DictCompExpr -> {
                    val out = linkedMapOf<Any?, Any?>()
                    val compEnv = Environment(env)
                    for (item in pyToIterable(evalExpr(expr.iter, env))) {
                        assignTarget(expr.target, item, compEnv)
                        if (expr.cond == null || isTruthy(evalExpr(expr.cond, compEnv))) {
                            out[evalExpr(expr.key, compEnv)] = evalExpr(expr.value, compEnv)
                        }
                    }
                    out
                }
                is UnaryExpr -> {
                    val v = evalExpr(expr.operand, env)
                    when (expr.op) {
                        "-" -> if (v is Double || v is Float) -toDouble(v) else -toLong(v)
                        "+" -> if (v is Double || v is Float) toDouble(v) else toLong(v)
                        "not" -> !isTruthy(v)
                        else -> throw PythonException("Unsupported unary op ${expr.op}")
                    }
                }
                is BinaryExpr -> evalBinaryOp(evalExpr(expr.left, env), expr.op, evalExpr(expr.right, env))
                is BoolExpr -> {
                    val l = evalExpr(expr.left, env)
                    when (expr.op) {
                        "and" -> if (isTruthy(l)) evalExpr(expr.right, env) else l
                        "or" -> if (isTruthy(l)) l else evalExpr(expr.right, env)
                        else -> false
                    }
                }
                is CompareExpr -> {
                    var curLeft = evalExpr(expr.left, env)
                    var result = true
                    for (i in expr.ops.indices) {
                        val right = evalExpr(expr.rights[i], env)
                        if (!evalCompareOp(curLeft, expr.ops[i], right)) {
                            result = false
                            break
                        }
                        curLeft = right
                    }
                    result
                }
                is IfExpr -> if (isTruthy(evalExpr(expr.test, env))) evalExpr(expr.body, env) else evalExpr(expr.orelse, env)
                is LambdaExpr -> PyUserFunction("<lambda>", expr.params, listOf(ReturnStmt(expr.body)), env)
                is FStringExpr -> evalFString(expr.raw, env)
                is AttrExpr -> resolveAttr(evalExpr(expr.obj, env), expr.attr)
                is SubscriptExpr -> evalSubscript(expr, env)
                is CallExpr -> {
                    val callee = evalExpr(expr.callee, env)
                    val posArgs = mutableListOf<Any?>()
                    val kwArgs = linkedMapOf<String, Any?>()
                    for (arg in expr.args) {
                        val evaluated = evalExpr(arg.expr, env)
                        when {
                            arg.isStar -> posArgs.addAll(pyToIterable(evaluated))
                            arg.isDoubleStar -> {
                                val map = evaluated as? Map<*, *>
                                    ?: throw PythonException("TypeError: argument after ** must be a mapping")
                                map.forEach { (k, v) -> kwArgs[pyToString(k)] = v }
                            }
                            arg.name != null -> kwArgs[arg.name] = evaluated
                            else -> posArgs.add(evaluated)
                        }
                    }
                    invokeCallable(callee, posArgs, kwArgs)
                }
            }
        }

        fun invokeCallable(callee: Any?, posArgs: List<Any?>, kwArgs: Map<String, Any?>): Any? {
            return when (callee) {
                is PyNativeFunction -> callee.fn(posArgs, kwArgs)
                is PyBoundMethod -> {
                    val combined = listOf(callee.receiver) + posArgs
                    invokeCallable(callee.fn, combined, kwArgs)
                }
                is PyClass -> {
                    val instance = PyInstance(callee)
                    val initFn = callee.methods["__init__"]
                    if (initFn != null) {
                        invokeUserFunction(initFn, listOf(instance) + posArgs, kwArgs)
                    }
                    instance
                }
                is PyUserFunction -> invokeUserFunction(callee, posArgs, kwArgs)
                else -> throw PythonException("TypeError: '${callee?.let { it::class.simpleName } ?: "None"}' object is not callable")
            }
        }

        private fun invokeUserFunction(
            fn: PyUserFunction,
            posArgs: List<Any?>,
            kwArgs: Map<String, Any?>
        ): Any? {
            val localEnv = Environment(fn.closure)
            val remainingKw = LinkedHashMap(kwArgs)
            var posIdx = 0
            for (param in fn.params) {
                when {
                    param.isVarArgs -> {
                        val rest = if (posIdx < posArgs.size) posArgs.subList(posIdx, posArgs.size) else emptyList()
                        posIdx = posArgs.size
                        localEnv.define(param.name, PyTuple(rest))
                    }
                    param.isKwArgs -> {
                        val dict = linkedMapOf<Any?, Any?>()
                        remainingKw.forEach { (k, v) -> dict[k] = v }
                        remainingKw.clear()
                        localEnv.define(param.name, dict)
                    }
                    posIdx < posArgs.size -> {
                        localEnv.define(param.name, posArgs[posIdx++])
                    }
                    remainingKw.containsKey(param.name) -> {
                        localEnv.define(param.name, remainingKw.remove(param.name))
                    }
                    param.defaultExpr != null -> {
                        localEnv.define(param.name, evalExpr(param.defaultExpr, fn.closure))
                    }
                    else -> throw PythonException("TypeError: ${fn.name}() missing required argument '${param.name}'")
                }
            }
            return try {
                execBlock(fn.body, localEnv)
                null
            } catch (ret: ReturnSignal) {
                ret.value
            }
        }

        private fun evalFString(raw: String, env: Environment): String {
            val sb = StringBuilder()
            var i = 0
            val n = raw.length
            while (i < n) {
                val c = raw[i]
                if (c == '{') {
                    if (i + 1 < n && raw[i + 1] == '{') {
                        sb.append('{')
                        i += 2
                        continue
                    }
                    var depth = 1
                    var j = i + 1
                    while (j < n && depth > 0) {
                        when (raw[j]) {
                            '{' -> depth++
                            '}' -> depth--
                        }
                        if (depth > 0) j++
                    }
                    if (depth != 0) throw PythonException("SyntaxError: f-string: expecting '}'")
                    val inner = raw.substring(i + 1, j)
                    val formatColon = findTopLevelFormatColon(inner)
                    val exprPart = if (formatColon >= 0) inner.substring(0, formatColon) else inner
                    val fmtPart = if (formatColon >= 0) inner.substring(formatColon + 1) else null
                    val exprAst = Parser(PythonLexer(exprPart.trim()).tokenize()).parseModule()
                    val exprValue = (exprAst.firstOrNull() as? ExprStmt)?.expr?.let { evalExpr(it, env) }
                    sb.append(formatValue(exprValue, fmtPart))
                    i = j + 1
                } else if (c == '}' && i + 1 < n && raw[i + 1] == '}') {
                    sb.append('}')
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        private fun findTopLevelFormatColon(s: String): Int {
            var depth = 0
            var inStr: Char? = null
            for (idx in s.indices) {
                val ch = s[idx]
                if (inStr != null) {
                    if (ch == inStr && (idx == 0 || s[idx - 1] != '\\')) inStr = null
                    continue
                }
                when (ch) {
                    '\'', '"' -> inStr = ch
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                    ':' -> if (depth == 0) return idx
                }
            }
            return -1
        }

        private fun formatValue(value: Any?, fmtSpec: String?): String {
            if (fmtSpec.isNullOrBlank()) return pyToString(value)
            val match = Regex("^\\.?(\\d+)f$").matchEntire(fmtSpec.trim())
            if (match != null) {
                val decimals = match.groupValues[1].toInt()
                return String.format(Locale.US, "%.${decimals}f", toDouble(value))
            }
            return pyToString(value)
        }

        private fun evalSubscript(expr: SubscriptExpr, env: Environment): Any? {
            val obj = evalExpr(expr.obj, env)
            if (!expr.isSlice) {
                val idxVal = evalExpr(expr.index!!, env)
                return when (obj) {
                    is MutableMap<*, *> -> {
                        if (!obj.containsKey(idxVal)) throw PythonException("KeyError: ${pyRepr(idxVal)}")
                        obj[idxVal]
                    }
                    is MutableList<*> -> obj[normalizeIndex(toLong(idxVal).toInt(), obj.size)]
                    is PyTuple -> obj.items[normalizeIndex(toLong(idxVal).toInt(), obj.items.size)]
                    is String -> obj[normalizeIndex(toLong(idxVal).toInt(), obj.length)].toString()
                    else -> throw PythonException("TypeError: object is not subscriptable")
                }
            }

            val step = expr.step?.let { evalExpr(it, env) }?.let { toLong(it).toInt() } ?: 1
            if (step == 0) throw PythonException("ValueError: slice step cannot be zero")
            val size = pyLen(obj)
            val startRaw = expr.index?.let { evalExpr(it, env) }?.let { toLong(it).toInt() }
            val endRaw = expr.end?.let { evalExpr(it, env) }?.let { toLong(it).toInt() }

            val indices = if (step > 0) {
                val s = (startRaw?.let { if (it < 0) size + it else it } ?: 0).coerceIn(0, size)
                val e = (endRaw?.let { if (it < 0) size + it else it } ?: size).coerceIn(0, size)
                (s until e step step).toList()
            } else {
                val s = (startRaw?.let { if (it < 0) size + it else it } ?: (size - 1)).coerceIn(-1, size - 1)
                val e = (endRaw?.let { if (it < 0) size + it else it } ?: -1).coerceIn(-1, size - 1)
                val list = mutableListOf<Int>()
                var cur = s
                while (cur > e && cur >= 0) {
                    list.add(cur)
                    cur += step
                }
                list
            }

            return when (obj) {
                is String -> buildString { indices.forEach { append(obj[it]) } }
                is MutableList<*> -> indices.map { obj[it] }.toMutableList()
                is PyTuple -> PyTuple(indices.map { obj.items[it] })
                else -> throw PythonException("TypeError: slice not supported on object")
            }
        }

        private fun resolveAttr(obj: Any?, attr: String): Any? {
            if (obj is PyModule) {
                if (!obj.attrs.containsKey(attr)) throw PythonException("AttributeError: module '${obj.name}' has no attribute '$attr'")
                return obj.attrs[attr]
            }
            if (obj is PyInstance) {
                if (obj.fields.containsKey(attr)) return obj.fields[attr]
                val method = obj.clazz.methods[attr]
                if (method != null) return PyBoundMethod(obj, method)
                throw PythonException("AttributeError: '${obj.clazz.name}' object has no attribute '$attr'")
            }
            if (obj is PyFileObject) {
                return when (attr) {
                    "read" -> PyNativeFunction("file.read", 0) { _, _ -> obj.read() }
                    "readlines" -> PyNativeFunction("file.readlines", 0) { _, _ -> obj.readlines() }
                    "close" -> PyNativeFunction("file.close", 0) { _, _ -> null }
                    else -> throw PythonException("AttributeError: file has no attribute '$attr'")
                }
            }
            if (obj is PyDateTime) {
                return when (attr) {
                    "isoformat" -> PyNativeFunction("datetime.isoformat", 0) { _, _ -> obj.isoformat() }
                    "strftime" -> PyNativeFunction("datetime.strftime", 1) { a, _ -> obj.strftime(pyToString(a[0])) }
                    else -> throw PythonException("AttributeError: datetime has no attribute '$attr'")
                }
            }
            if (obj is PyRegexMatch) {
                return when (attr) {
                    "group" -> PyNativeFunction("match.group", 0) { _, _ -> obj.group() }
                    "start" -> PyNativeFunction("match.start", 0) { _, _ -> obj.start() }
                    "end" -> PyNativeFunction("match.end", 0) { _, _ -> obj.end() }
                    else -> throw PythonException("AttributeError: Match has no attribute '$attr'")
                }
            }
            if (obj is PyHashObject) {
                return when (attr) {
                    "update" -> PyNativeFunction("hash.update", 1) { a, _ -> obj.update(pyToString(a[0])); null }
                    "hexdigest" -> PyNativeFunction("hash.hexdigest", 0) { _, _ -> obj.hexdigest() }
                    else -> throw PythonException("AttributeError: hash has no attribute '$attr'")
                }
            }
            if (obj is String) {
                return when (attr) {
                    "upper" -> PyNativeFunction("str.upper", 0) { _, _ -> obj.uppercase(Locale.US) }
                    "lower" -> PyNativeFunction("str.lower", 0) { _, _ -> obj.lowercase(Locale.US) }
                    "strip" -> PyNativeFunction("str.strip", 0) { a, _ ->
                        if (a.isEmpty()) obj.trim() else obj.trim(*pyToString(a[0]).toCharArray())
                    }
                    "lstrip" -> PyNativeFunction("str.lstrip", 0) { _, _ -> obj.trimStart() }
                    "rstrip" -> PyNativeFunction("str.rstrip", 0) { _, _ -> obj.trimEnd() }
                    "split" -> PyNativeFunction("str.split", 0) { a, _ ->
                        if (a.isEmpty()) obj.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
                        else obj.split(pyToString(a[0])).toMutableList()
                    }
                    "splitlines" -> PyNativeFunction("str.splitlines", 0) { _, _ -> obj.lines().toMutableList() }
                    "join" -> PyNativeFunction("str.join", 1) { a, _ ->
                        pyToIterable(a[0]).joinToString(obj) { pyToString(it) }
                    }
                    "replace" -> PyNativeFunction("str.replace", 2) { a, _ ->
                        obj.replace(pyToString(a[0]), pyToString(a[1]))
                    }
                    "startswith" -> PyNativeFunction("str.startswith", 1) { a, _ -> obj.startsWith(pyToString(a[0])) }
                    "endswith" -> PyNativeFunction("str.endswith", 1) { a, _ -> obj.endsWith(pyToString(a[0])) }
                    "find" -> PyNativeFunction("str.find", 1) { a, _ -> obj.indexOf(pyToString(a[0])).toLong() }
                    "count" -> PyNativeFunction("str.count", 1) { a, _ ->
                        val sub = pyToString(a[0])
                        if (sub.isEmpty()) (obj.length + 1).toLong()
                        else obj.windowed(sub.length).count { it == sub }.toLong()
                    }
                    "isdigit" -> PyNativeFunction("str.isdigit", 0) { _, _ -> obj.isNotEmpty() && obj.all { it.isDigit() } }
                    "isalpha" -> PyNativeFunction("str.isalpha", 0) { _, _ -> obj.isNotEmpty() && obj.all { it.isLetter() } }
                    "title" -> PyNativeFunction("str.title", 0) { _, _ ->
                        obj.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                    }
                    "format" -> PyNativeFunction("str.format", 0) { a, kw ->
                        var out: String = obj
                        a.forEachIndexed { idx, v ->
                            val rep = pyToString(v)
                            out = out.replaceFirst("{}", rep)
                            out = out.replace("{$idx}", rep)
                        }
                        kw.forEach { (k, v) -> out = out.replace("{$k}", pyToString(v)) }
                        out
                    }
                    else -> throw PythonException("AttributeError: 'str' object has no attribute '$attr'")
                }
            }
            if (obj is MutableList<*>) {
                @Suppress("UNCHECKED_CAST")
                val list = obj as MutableList<Any?>
                return when (attr) {
                    "append" -> PyNativeFunction("list.append", 1) { a, _ -> list.add(a[0]); null }
                    "extend" -> PyNativeFunction("list.extend", 1) { a, _ -> list.addAll(pyToIterable(a[0])); null }
                    "pop" -> PyNativeFunction("list.pop", 0) { a, _ ->
                        if (list.isEmpty()) throw PythonException("IndexError: pop from empty list")
                        val idx = if (a.isEmpty()) list.lastIndex else normalizeIndex(toLong(a[0]).toInt(), list.size)
                        list.removeAt(idx)
                    }
                    "insert" -> PyNativeFunction("list.insert", 2) { a, _ ->
                        val idx = toLong(a[0]).toInt().coerceIn(0, list.size)
                        list.add(idx, a[1])
                        null
                    }
                    "remove" -> PyNativeFunction("list.remove", 1) { a, _ -> list.remove(a[0]); null }
                    "clear" -> PyNativeFunction("list.clear", 0) { _, _ -> list.clear(); null }
                    "reverse" -> PyNativeFunction("list.reverse", 0) { _, _ -> list.reverse(); null }
                    "sort" -> PyNativeFunction("list.sort", 0) { _, kw ->
                        list.sortWith { x, y -> compareValuesPy(x, y) }
                        if (isTruthy(kw["reverse"])) list.reverse()
                        null
                    }
                    "copy" -> PyNativeFunction("list.copy", 0) { _, _ -> list.toMutableList() }
                    else -> throw PythonException("AttributeError: 'list' object has no attribute '$attr'")
                }
            }
            if (obj is MutableMap<*, *>) {
                @Suppress("UNCHECKED_CAST")
                val map = obj as MutableMap<Any?, Any?>
                return when (attr) {
                    "get" -> PyNativeFunction("dict.get", 1) { a, _ ->
                        val k = a[0]
                        if (map.containsKey(k)) map[k] else a.getOrNull(1)
                    }
                    "keys" -> PyNativeFunction("dict.keys", 0) { _, _ -> map.keys.toMutableList() }
                    "values" -> PyNativeFunction("dict.values", 0) { _, _ -> map.values.toMutableList() }
                    "items" -> PyNativeFunction("dict.items", 0) { _, _ ->
                        map.entries.map { PyTuple(listOf(it.key, it.value)) }.toMutableList()
                    }
                    "pop" -> PyNativeFunction("dict.pop", 1) { a, _ ->
                        val k = a[0]
                        if (map.containsKey(k)) map.remove(k)
                        else if (a.size >= 2) a[1]
                        else throw PythonException("KeyError: ${pyRepr(k)}")
                    }
                    "update" -> PyNativeFunction("dict.update", 1) { a, _ ->
                        val other = a[0] as? Map<*, *> ?: throw PythonException("TypeError: dict.update() expected mapping")
                        other.forEach { (k, v) -> map[k] = v }
                        null
                    }
                    "clear" -> PyNativeFunction("dict.clear", 0) { _, _ -> map.clear(); null }
                    "copy" -> PyNativeFunction("dict.copy", 0) { _, _ -> LinkedHashMap(map) }
                    else -> throw PythonException("AttributeError: 'dict' object has no attribute '$attr'")
                }
            }
            throw PythonException("AttributeError: object has no attribute '$attr'")
        }

        private fun evalBinaryOp(l: Any?, op: String, r: Any?): Any? {
            if (op == "+" && l is String && r is String) return l + r
            if (op == "+" && l is MutableList<*> && r is MutableList<*>) return (l + r).toMutableList()
            if (op == "+" && l is PyTuple && r is PyTuple) return PyTuple(l.items + r.items)
            if (op == "*" && l is String && r is Number) return l.repeat(r.toInt().coerceAtLeast(0))
            if (op == "*" && l is Number && r is String) return r.repeat(l.toInt().coerceAtLeast(0))
            if (op == "*" && l is MutableList<*> && r is Number) {
                val times = r.toInt().coerceAtLeast(0)
                return buildList { repeat(times) { addAll(l) } }.toMutableList()
            }

            if (op == "/") return toDouble(l) / toDouble(r)
            if (op == "**") {
                val res = toDouble(l).pow(toDouble(r))
                return if ((l is Long || l is Int) && (r is Long || r is Int) && toLong(r) >= 0) res.toLong() else res
            }

            val isFloat = l is Double || l is Float || r is Double || r is Float
            return if (isFloat) {
                val dl = toDouble(l)
                val dr = toDouble(r)
                when (op) {
                    "+" -> dl + dr
                    "-" -> dl - dr
                    "*" -> dl * dr
                    "//" -> floor(dl / dr)
                    "%" -> ((dl % dr) + dr) % dr
                    else -> throw PythonException("TypeError: unsupported operand type(s) for $op")
                }
            } else {
                val ll = toLong(l)
                val lr = toLong(r)
                when (op) {
                    "+" -> ll + lr
                    "-" -> ll - lr
                    "*" -> ll * lr
                    "//" -> {
                        if (lr == 0L) throw PythonException("ZeroDivisionError: integer division by zero")
                        Math.floorDiv(ll, lr)
                    }
                    "%" -> {
                        if (lr == 0L) throw PythonException("ZeroDivisionError: integer modulo by zero")
                        Math.floorMod(ll, lr)
                    }
                    else -> throw PythonException("TypeError: unsupported operand type(s) for $op")
                }
            }
        }

        private fun evalCompareOp(l: Any?, op: String, r: Any?): Boolean {
            return when (op) {
                "==" -> pyEquals(l, r)
                "!=" -> !pyEquals(l, r)
                "is" -> l === r || (l == null && r == null) || (l is Boolean && r is Boolean && l == r)
                "is not" -> !evalCompareOp(l, "is", r)
                "in" -> pyContains(r, l)
                "not in" -> !pyContains(r, l)
                "<" -> compareValuesPy(l, r) < 0
                "<=" -> compareValuesPy(l, r) <= 0
                ">" -> compareValuesPy(l, r) > 0
                ">=" -> compareValuesPy(l, r) >= 0
                else -> false
            }
        }
    }

    // =========================================================================
    // Conversion & Python Semantics Helpers
    // =========================================================================

    private fun isTruthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Long -> v != 0L
        is Int -> v != 0
        is Double -> v != 0.0
        is Float -> v != 0f
        is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        is PyTuple -> v.items.isNotEmpty()
        else -> true
    }

    private fun pyLen(v: Any?): Int = when (v) {
        is String -> v.length
        is Collection<*> -> v.size
        is Map<*, *> -> v.size
        is PyTuple -> v.items.size
        else -> throw PythonException("TypeError: object has no len()")
    }

    private fun pyToIterable(v: Any?): List<Any?> = when (v) {
        is List<*> -> v.toList()
        is PyTuple -> v.items
        is Set<*> -> v.toList()
        is Map<*, *> -> v.keys.toList()
        is String -> v.map { it.toString() }
        else -> throw PythonException("TypeError: object is not iterable")
    }

    private fun normalizeIndex(idx: Int, size: Int): Int {
        val norm = if (idx < 0) size + idx else idx
        if (norm !in 0 until size) throw PythonException("IndexError: index out of range")
        return norm
    }

    private fun toLong(v: Any?): Long = when (v) {
        is Boolean -> if (v) 1L else 0L
        is Long -> v
        is Int -> v.toLong()
        is Number -> v.toLong()
        else -> throw PythonException("TypeError: expected integer")
    }

    private fun toDouble(v: Any?): Double = when (v) {
        is Boolean -> if (v) 1.0 else 0.0
        is Number -> v.toDouble()
        else -> throw PythonException("TypeError: expected number")
    }

    private fun pyEquals(a: Any?, b: Any?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        if (a is Number && b is Number) {
            if ((a is Double || a is Float) || (b is Double || b is Float)) {
                return a.toDouble() == b.toDouble()
            }
            return a.toLong() == b.toLong()
        }
        return a == b
    }

    private fun pyContains(container: Any?, item: Any?): Boolean = when (container) {
        is String -> item is String && container.contains(item)
        is Map<*, *> -> container.containsKey(item)
        is Collection<*> -> container.any { pyEquals(it, item) }
        is PyTuple -> container.items.any { pyEquals(it, item) }
        else -> throw PythonException("TypeError: argument is not iterable")
    }

    private fun compareValuesPy(a: Any?, b: Any?): Int {
        if (a is Number && b is Number) {
            return if (a is Double || a is Float || b is Double || b is Float) {
                a.toDouble().compareTo(b.toDouble())
            } else {
                a.toLong().compareTo(b.toLong())
            }
        }
        if (a is String && b is String) return a.compareTo(b)
        throw PythonException("TypeError: '<' not supported between instances")
    }

    private fun toJsonString(v: Any?, indent: Int? = null): String {
        val jvm = pyToJvm(v)
        val wrapped = when (jvm) {
            is Map<*, *> -> JSONObject(jvm)
            is List<*> -> JSONArray(jvm)
            else -> return JSONObject.quote(jvm?.toString() ?: "null").let {
                if (jvm == null) "null" else if (jvm is Number || jvm is Boolean) jvm.toString() else it
            }
        }
        return when {
            indent != null && wrapped is JSONObject -> wrapped.toString(indent)
            indent != null && wrapped is JSONArray -> wrapped.toString(indent)
            else -> wrapped.toString()
        }
    }

    private fun pyToJvm(v: Any?): Any? = when (v) {
        null, is Boolean, is String, is Number -> v
        is PyTuple -> v.items.map { pyToJvm(it) }
        is Collection<*> -> v.map { pyToJvm(it) }
        is Map<*, *> -> linkedMapOf<String, Any?>().apply {
            v.forEach { (k, value) -> put(pyToString(k), pyToJvm(value)) }
        }
        else -> pyToString(v)
    }

    private fun jsonToPy(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> linkedMapOf<Any?, Any?>().apply {
            val keys = v.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, jsonToPy(v.get(k)))
            }
        }
        is JSONArray -> mutableListOf<Any?>().apply {
            for (i in 0 until v.length()) add(jsonToPy(v.get(i)))
        }
        is Int -> v.toLong()
        else -> v
    }

    private fun mapToPyDict(map: Map<String, Any?>): MutableMap<Any?, Any?> {
        return linkedMapOf<Any?, Any?>().apply {
            map.forEach { (k, value) -> put(k, jvmToPyValue(value)) }
        }
    }

    private fun jvmToPyValue(value: Any?): Any? = when (value) {
        is Map<*, *> -> linkedMapOf<Any?, Any?>().apply {
            value.forEach { (k, v) -> put(k?.toString(), jvmToPyValue(v)) }
        }
        is List<*> -> value.map { jvmToPyValue(it) }.toMutableList()
        else -> value
    }

    companion object {
        private fun pyToString(v: Any?): String = when (v) {
            null -> "None"
            true -> "True"
            false -> "False"
            is List<*> -> "[${v.joinToString(", ") { pyRepr(it) }}]"
            is Map<*, *> -> "{${v.entries.joinToString(", ") { "${pyRepr(it.key)}: ${pyRepr(it.value)}" }}}"
            else -> v.toString()
        }

        private fun pyRepr(v: Any?): String = when (v) {
            is String -> "'${v.replace("'", "\\'")}'"
            else -> pyToString(v)
        }
    }
}
