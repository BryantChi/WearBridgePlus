package com.wearos.ancsbridge.health

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 手錶回報「睡著」到「醒來」之間的一段時間。 */
data class SleepSegment(val start: Long, val end: Long)

/** 一次睡眠：中途短暫醒來仍算同一次。[date] 是醒來那天。 */
data class SleepNight(val date: LocalDate, val segments: List<SleepSegment>) {
    val start: Long get() = segments.first().start
    val end: Long get() = segments.last().end
    val asleepMillis: Long get() = segments.sumOf { it.end - it.start }
    val awakeMillis: Long get() = end - start - asleepMillis
    val awakenings: Int get() = segments.size - 1

    /** 睡著期間的平均心率；沒有量到時是 null。這不是靜止心率。 */
    fun averageHeartRate(samples: List<HeartRateSample>): Double? =
        samples.filter { sample -> segments.any { sample.time in it.start..it.end } }
            .map { it.bpm }
            .ifEmpty { null }
            ?.average()
}

/** 醒來超過這段時間，就算另一次睡眠（例如起床後又睡午覺）。 */
private const val MAX_AWAKE_MS = 60 * 60_000L

/** 在 [from] 當天或之後醒來的睡眠，最近的在最前面。 */
internal fun HealthDatabase.sleepNights(from: LocalDate, zone: ZoneId): List<SleepNight> {
    // 往前多查一天再挑：午夜前短暫醒來時，前一段屬於同一晚，卻是在前一天結束的
    val since = from.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return sleepNights(sleepSince(since), zone).filter { it.date >= from }
}

/** @return 最近的在最前面 */
internal fun sleepNights(segments: List<SleepSegment>, zone: ZoneId): List<SleepNight> {
    val groups = mutableListOf<MutableList<SleepSegment>>()
    segments.sortedBy { it.start }.forEach { segment ->
        val current = groups.lastOrNull()
        if (current != null && segment.start - current.last().end <= MAX_AWAKE_MS) current += segment
        else groups += mutableListOf(segment)
    }
    return groups.map { SleepNight(Instant.ofEpochMilli(it.last().end).atZone(zone).toLocalDate(), it) }.asReversed()
}
