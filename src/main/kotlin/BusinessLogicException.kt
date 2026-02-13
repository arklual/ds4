package ru.arklual

class BusinessLogicException(
    val exceptionCode: ExceptionCode,
    val code: Int = exceptionCode.code,
    override val message: String = exceptionCode.message,
) : RuntimeException(message) {
    companion object {

        fun of(code: ExceptionCode) = BusinessLogicException(exceptionCode = code)

        fun of(code: ExceptionCode, vararg args: Any) = BusinessLogicException(
            exceptionCode = code,
            message = code.message.format(*args),
        )
    }
}
