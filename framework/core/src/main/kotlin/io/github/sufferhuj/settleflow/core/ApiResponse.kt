package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.core.type.TypeReference
import io.ktor.http.HttpStatusCode

class ApiResponse<T>(
    val status: HttpStatusCode,
    val headers: Map<String, String>,
    val rawBody: String,
    val rawBytes: ByteArray,
    private val bodyDeserializer: (String) -> T,
) {
    fun body(): T = bodyDeserializer(rawBody)

    fun <R> bodyAs(typeRef: TypeReference<R>): R = JsonMapper.shared.readValue(rawBody, typeRef)

    fun <R> bodyAs(clazz: Class<R>): R = JsonMapper.shared.readValue(rawBody, clazz)
}
