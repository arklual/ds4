package ru.arklual.node

fun interface NodeRequestHandler {

    fun handle(requestLine: String): String
}
