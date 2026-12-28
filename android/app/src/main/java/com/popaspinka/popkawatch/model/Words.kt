// Words.kt — the few texts the model and the link say themselves (the rest are the screens' string resources).
package com.popaspinka.popkawatch.model

class Words {
    var tapToUpdate = "Tap your watch to update it"
    var noAnswer = "The watch didn’t answer. Tap its screen to wake it, then tap Connect again."
    var unpaired = "The watch was unpaired. To link it again: on the watch open Phone and tap Pair."
    var othersWatch = "This watch is paired with another phone. On the watch open Phone, tap Unpair, then Pair."
    var lowTitle: (Int) -> String = { "PopkaWatch battery $it %" }
    var lowBody: (Int?) -> String = { h -> h?.let { "About $it h left — time to charge it." } ?: "Time to charge it." }

    companion object {
        var now = Words()
    }
}
