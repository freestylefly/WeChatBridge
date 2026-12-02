package com.xiangming.wechatbridge.core.scene

/**
 * Recognizes a group by who speaks in it. This is the main path on Android,
 * where a shared archive carries no group name: the speakers of the incoming
 * transcript are compared with the speakers remembered for each group.
 */
object GroupFingerprint {
    const val MINIMUM_SENDER_COUNT = 2
    const val SCORE_THRESHOLD = 0.7

    /**
     * The key of the one remembered group whose speakers overlap [senders]
     * best, or null when there are fewer than two speakers on either side,
     * no group reaches the threshold, or the best score is shared.
     *
     * The score is overlap divided by the smaller of the two sets, so a
     * short excerpt of a large group still matches it.
     */
    fun match(senders: Set<String>, memories: Map<String, GroupMemory>): String? {
        val current = normalized(senders)
        if (current.size < MINIMUM_SENDER_COUNT) return null

        var bestKey: String? = null
        var bestScore = 0.0
        var tied = false
        for ((key, memory) in memories) {
            val known = normalized(memory.senders)
            if (known.size < MINIMUM_SENDER_COUNT) continue
            val overlap = current.count { it in known }
            val score = overlap.toDouble() / minOf(current.size, known.size).toDouble()
            if (score < SCORE_THRESHOLD) continue
            if (bestKey == null || score > bestScore) {
                bestKey = key
                bestScore = score
                tied = false
            } else if (score == bestScore) {
                tied = true
            }
        }
        return if (tied) null else bestKey
    }

    private fun normalized(senders: Set<String>): Set<String> =
        senders.map(GroupName::normalizeSender).filter { it.isNotEmpty() }.toSet()
}
