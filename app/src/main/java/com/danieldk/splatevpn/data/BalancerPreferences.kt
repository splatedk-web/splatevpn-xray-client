package com.danieldk.splatevpn.data

enum class BalancerMode { BALANCED, FAILOVER, INITIAL_ONLY }
enum class BalancerMetric {
    LATENCY, DOWNLOAD, STABILITY, GAMING, VIDEO, ECONOMY, ADAPTIVE;
    val measuresSpeed get() = this == DOWNLOAD || this == VIDEO
    val weighted get() = this in setOf(GAMING, VIDEO, ECONOMY, ADAPTIVE)
}
enum class BalancerGoal { GENERAL, TELEGRAM, YOUTUBE, TIKTOK, YOUTUBE_RU, INSTAGRAM, DISCORD, WHATSAPP, TWITCH, AI }

data class BalancerPreferences(
    val mode: BalancerMode = BalancerMode.BALANCED,
    val healthIntervalSeconds: Int = 10,
    val failureConfirmations: Int = 3,
    val optimizationMinutes: Int = 5,
    val cooldownSeconds: Int = 60,
    val improvementPercent: Int = 30,
    val metric: BalancerMetric = BalancerMetric.LATENCY,
    val goals: Set<BalancerGoal> = emptySet(),
    val warmStandby: Boolean = true,
    val speedBudgetMiB: Int = 64,
    val preferredCountry: String = ""
) {
    val checkSeconds get() = if (metric == BalancerMetric.ECONOMY) maxOf(healthIntervalSeconds, 45) else healthIntervalSeconds
    val monitorsConnection get() = mode != BalancerMode.INITIAL_ONLY
    val optimizesConnection get() = mode == BalancerMode.BALANCED && metric != BalancerMetric.ECONOMY
    val maintainsStandby get() = warmStandby && monitorsConnection && metric != BalancerMetric.ECONOMY
    val needsServiceQualification get() = goals.isNotEmpty()
    val needsCandidateQualification get() = needsServiceQualification || preferredCountry.isNotEmpty()

    fun toggledGoal(goal: BalancerGoal): BalancerPreferences {
        if (goal == BalancerGoal.GENERAL) return copy(goals = emptySet())
        val selected = if (goal in goals) goals - goal else (goals + goal) - when (goal) {
            BalancerGoal.YOUTUBE -> setOf(BalancerGoal.YOUTUBE_RU)
            BalancerGoal.YOUTUBE_RU -> setOf(BalancerGoal.YOUTUBE)
            else -> emptySet()
        }
        return copy(goals = selected).validated()
    }

    fun validated() = copy(
        healthIntervalSeconds = healthIntervalSeconds.coerceIn(2, 60),
        failureConfirmations = failureConfirmations.coerceIn(2, 5),
        optimizationMinutes = optimizationMinutes.coerceIn(5, 60),
        cooldownSeconds = cooldownSeconds.coerceIn(60, 1800),
        improvementPercent = improvementPercent.coerceIn(30, 80),
        speedBudgetMiB = speedBudgetMiB.coerceIn(16, 256),
        goals = goals - BalancerGoal.GENERAL - if (BalancerGoal.YOUTUBE_RU in goals) setOf(BalancerGoal.YOUTUBE) else emptySet(),
        preferredCountry = ExitCountry.normalize(preferredCountry).orEmpty()
    )

    companion object {
        /** Used by preferences and backup import, including the original single-service format. */
        fun parseGoals(names: Collection<String>): Set<BalancerGoal> = names.mapNotNull {
            runCatching { BalancerGoal.valueOf(it) }.getOrNull()
        }.toSet().let { BalancerPreferences(goals = it).validated().goals }
    }
}
