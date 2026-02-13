package ru.arklual

enum class ExceptionCode(val code: Int, val message: String) {
    INCORRECT_ARGS(-1, "Некорректные аргументы. Юзайте так: %s"),
    UNKNOWN_COMMAND(-2, "Неизвестная команда: %s"),
    EMPTY_INPUT(-3, "Пустой ввод"),
    INVALID_NUMBER_FORMAT(-5, "Некорректный числовой формат: %s"),
    INVALID_TARGET_FORMAT(-6, "Некорректный target: %s. Ожидается host:port"),
    NETWORK_ERROR(-7, "Сетевая ошибка: %s"),
    CONFIG_ERROR(-8, "Ошибка конфигурации: %s"),
    UNKNOWN_NODE(-9, "Неизвестная нода: %s"),
    PROTOCOL_ERROR(-10, "Ошибка протокола: %s"),
}