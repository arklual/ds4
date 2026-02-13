package ru.arklual.starter_strategies

import ru.arklual.Modes

object StarterStrategyProvider {

    fun provide(mode: Modes): AbstractStarterStrategy {
        return mode.strategyClass.java.getDeclaredConstructor().newInstance()
    }

    fun provide(modeName: String): AbstractStarterStrategy? {
        val mode = Modes.fromString(modeName) ?: return null
        return provide(mode)
    }
}