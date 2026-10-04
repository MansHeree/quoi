package quoi.module.impl.floor7

internal object SimonSaysCompletion {
    fun clearedFinalRound(progress: Int, sequenceSize: Int, boardCleared: Boolean): Boolean =
        sequenceSize == 5 && progress >= sequenceSize && boardCleared
}
