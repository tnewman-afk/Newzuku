package moe.shizuku.manager.start

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The pairing as the next step after something else, opened by the home screen once it is there. */
object PairRequest {
    private val asked = MutableStateFlow(false)
    val pending = asked.asStateFlow()

    fun ask() {
        asked.value = true
    }

    fun taken() {
        asked.value = false
    }
}
