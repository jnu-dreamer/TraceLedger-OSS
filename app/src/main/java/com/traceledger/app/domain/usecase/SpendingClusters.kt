package com.traceledger.app.domain.usecase

import com.traceledger.app.domain.model.RecordStatus
import com.traceledger.app.domain.model.Transaction
import com.traceledger.app.domain.model.TransactionType
import kotlin.math.abs

/** 档内中位数、实际范围和金额占比。按支出原额汇总，不能用中位数乘以笔数代替。 */
data class SpendingBand(
    val medianCents: Long,
    val count: Int,
    val minCents: Long,
    val maxCents: Long,
    val spendingPercent: Int
)
/** 保留偏高支出的流水编号，供洞察页直接查看对应账单。 */
data class SpendingPattern(val bands: List<SpendingBand>, val unusualIds: List<Long>) {
    val unusualCount: Int get() = unusualIds.size
}

/**
 * 在本机对单笔正支出做一维 K-medians。比较分位点、两端与价格间隔三种初始中心，最多 3 组，
 * 按绝对距离重分组并取实际中位数，整个过程只使用整数分。排序后每轮为 O(n)。
 * 偏高提示须超过上四分位数加 1.5 倍四分位距及上四分位数的 110%，不给消费打风险标签。
 */
object SpendingClusters {
    fun analyze(transactions: List<Transaction>): SpendingPattern? {
        val expenses = transactions.asSequence()
            .filter { it.type == TransactionType.EXPENSE && it.status == RecordStatus.CONFIRMED && it.amountCents > 0 }
            .sortedWith(compareBy<Transaction> { it.amountCents }.thenBy { it.id }).toList()
        val prices = expenses.map { it.amountCents }
        if (prices.size < 9) return null
        val distinct = prices.distinct()
        if (distinct.size < 2) return null
        val k = minOf(3, distinct.size)
        fun median(group: List<Long>) = group[(group.size - 1) / 2]

        fun fit(seed: List<Long>): List<List<Long>> {
            var centers = seed
            fun assign(): List<List<Long>> {
                val groups = List(centers.size) { mutableListOf<Long>() }
                for (price in prices) {
                    val nearest = centers.indices.minBy { abs(price - centers[it]) }
                    groups[nearest].add(price)
                }
                return groups
            }
            repeat(24) {
                val groups = assign()
                val next = groups.map(::median)
                if (next == centers) return groups
                centers = next
            }
            return assign()
        }

        // 同时尝试分位点与两端极值，避免孤立的大额支付被初始中心掩盖。
        fun loss(groups: List<List<Long>>) = groups.sumOf { group ->
            val center = median(group)
            group.sumOf { abs(it - center).toBigInteger() }
        }
        val seed = List(k) { i -> distinct[((2 * i + 1) * distinct.size) / (2 * k)] }
        val seeds = mutableListOf(seed)
        if (k == 3) {
            seeds.add(listOf(distinct.first(), distinct[distinct.size / 2], distinct.last()))
            // 高频低价会占据多个分位点。再按两个最大相邻价差切段，尝试各段的下中位数。
            var first = 0
            var second = 0
            fun gap(i: Int) = if (i == 0) 0L else distinct[i] - distinct[i - 1]
            for (i in 1 until distinct.size) {
                when {
                    gap(i) > gap(first) -> {
                        second = first
                        first = i
                    }
                    gap(i) > gap(second) -> second = i
                }
            }
            val left = minOf(first, second)
            val right = maxOf(first, second)
            seeds.add(listOf(
                median(distinct.subList(0, left)),
                median(distinct.subList(left, right)),
                median(distinct.subList(right, distinct.size))
            ))
        }
        val selected = seeds.distinct().map(::fit).minBy(::loss)
        // 展示层不放大细微价差。相邻中位数相差不超过较低档的 10% 时合并。
        val groups = mutableListOf<MutableList<Long>>()
        for (group in selected) {
            val previous = groups.lastOrNull()
            if (previous != null && median(group) - median(previous) <= median(previous) / 10) {
                previous.addAll(group)
            } else groups.add(group.toMutableList())
        }
        val amounts = groups.map { group -> group.sumOf { it.toBigInteger() } }
        val total = amounts.reduce { sum, value -> sum + value }
        val bands = groups.mapIndexed { index, group ->
            val share = (amounts[index] * 100.toBigInteger() + total / 2.toBigInteger()) / total
            SpendingBand(group[(group.size - 1) / 2], group.size, group.first(), group.last(), share.toInt())
        }
        val q3 = prices[prices.size * 3 / 4]
        val iqr = q3 - prices[prices.size / 4]
        // 拆成减法比较，避免上界或两倍金额超出 Long。
        val unusual = expenses.asReversed().takeWhile {
            val delta = it.amountCents - q3
            delta > q3 / 10 && delta > iqr && delta - iqr > iqr / 2
        }.map { it.id }
        return SpendingPattern(bands, unusual)
    }
}
