package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.core.type.TypeReference
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode

class ApiResponse<T>(
    val status: HttpStatusCode,
    val headers: Map<String, String>,
    val rawBody: String,
    val rawBytes: ByteArray,
    private val bodyDeserializer: (String) -> T,
) {
    private val cachedBody: T by lazy { bodyDeserializer(rawBody) }

    val contentType: String?
        get() = headers.entries.firstOrNull { (k, _) -> k.equals(HttpHeaders.ContentType, ignoreCase = true) }?.value

    fun body(): T = cachedBody

    fun <R> bodyAs(typeRef: TypeReference<R>): R = JsonMapper.shared.readValue(rawBody, typeRef)

    fun <R> bodyAs(clazz: Class<R>): R = JsonMapper.shared.readValue(rawBody, clazz)
}
