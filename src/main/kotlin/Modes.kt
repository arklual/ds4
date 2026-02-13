package ru.arklual

import ru.arklual.starter_strategies.AbstractStarterStrategy
import ru.arklual.starter_strategies.CliStrategy
import ru.arklual.starter_strategies.NodeStrategy
import kotlin.reflect.KClass

enum class Modes(val mode: String, val strategyClass: KClass<out AbstractStarterStrategy>) {
    CLI("cli", CliStrategy::class),
    NODE("node", NodeStrategy::class);

    companion object {
        private val modeMap = entries.associateBy { it.mode }

        fun fromString(mode: String): Modes? = modeMap[mode.lowercase()]
    }
}