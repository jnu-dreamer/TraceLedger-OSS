package com.traceledger.app.domain.backup

import com.traceledger.app.domain.usecase.BalancePosting
import java.math.BigInteger
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** 三方合并按表和主键判断变化。若有冲突，data 只是预览，必须经用户选择后才能写入。 */
internal data class MergePreview(
    val data: LedgerBackupPayload,
    val conflicts: List<String>,
    val wholeLedger: Boolean = false
)

internal object LedgerSync {
    private val json = Json { encodeDefaults = true }
    private val tables = setOf("accounts", "categories", "budgets", "transactions", "captureTraces", "merchantRules", "recurringBills")

    fun same(a: LedgerBackupPayload, b: LedgerBackupPayload): Boolean =
        a.accounts.toSet() == b.accounts.toSet() && a.categories.toSet() == b.categories.toSet() &&
            a.transactions.toSet() == b.transactions.toSet() && a.captureTraces.toSet() == b.captureTraces.toSet() &&
            a.merchantRules.toSet() == b.merchantRules.toSet() && a.recurringBills.toSet() == b.recurringBills.toSet() &&
            a.budgets.toSet() == b.budgets.toSet()

    fun snapshot(data: LedgerBackupPayload): String {
        LedgerBackupSerializer.validate(data)
        return json.encodeToString(data)
    }

    private fun rows(data: JsonObject, table: String): Map<Long, JsonElement> {
        val items = data[table]?.jsonArray ?: return emptyMap()
        return items.associateBy { it.jsonObject.getValue("id").jsonPrimitive.long }
            .also { require(it.size == items.size && it.keys.all { id -> id > 0 }) }
    }

    fun delta(from: LedgerBackupPayload, to: LedgerBackupPayload, base: Long): String {
        LedgerBackupSerializer.validate(to)
        val old = json.encodeToJsonElement(from).jsonObject
        val next = json.encodeToJsonElement(to).jsonObject
        val put = mutableMapOf<String, JsonElement>()
        val remove = mutableMapOf<String, JsonElement>()
        for (table in tables) {
            val before = rows(old, table)
            val after = rows(next, table)
            val changes = after.filter { (id, row) -> row != before[id] }
            if (changes.isNotEmpty()) put[table] = JsonArray(changes.values.toList())
            val gone = before.keys - after.keys
            if (gone.isNotEmpty()) remove[table] = JsonArray(gone.map { JsonPrimitive(it) })
        }
        return buildJsonObject {
            put("schemaVersion", 1)
            put("exportedAt", to.exportedAt)
            put("base", base)
            put("upserts", JsonObject(put))
            put("deletes", JsonObject(remove))
        }.toString()
    }

    fun apply(data: LedgerBackupPayload, patch: String, revision: Long): LedgerBackupPayload {
        val change = json.parseToJsonElement(patch).jsonObject
        require(change.getValue("schemaVersion").jsonPrimitive.int == 1 && change.getValue("base").jsonPrimitive.long == revision)
        val put = change.getValue("upserts").jsonObject
        val remove = change.getValue("deletes").jsonObject
        require(tables.containsAll(put.keys + remove.keys))
        val old = json.encodeToJsonElement(data).jsonObject
        val updated = old.toMutableMap()
        updated["exportedAt"] = change.getValue("exportedAt")
        for (table in put.keys + remove.keys) {
            val list = rows(old, table).toMutableMap()
            val changes = rows(put, table)
            for (element in remove[table]?.jsonArray.orEmpty()) {
                val id = element.jsonPrimitive.long
                require(id !in changes && list.remove(id) != null)
            }
            list.putAll(changes)
            updated[table] = JsonArray(list.values.toList())
        }
        return json.decodeFromJsonElement<LedgerBackupPayload>(JsonObject(updated)).also(LedgerBackupSerializer::validate)
    }

    // 先还原不含流水的余额，再按合并后的分录结算，防止同一账户的两笔修改互相抵消或重复入账。
    private fun postings(rows: List<BackupTransactionDto>): Map<Long, BigInteger> {
        val totals = mutableMapOf<Long, BigInteger>()
        for (row in rows) for ((id, amount) in BalancePosting.deltas(row.toDomainModel())) {
            totals[id] = (totals[id] ?: BigInteger.ZERO) + amount.toBigInteger()
        }
        return totals
    }

    private data class AccountBase(val row: BackupAccountDto, val opening: BigInteger)
    private fun openings(data: LedgerBackupPayload): List<AccountBase> {
        val totals = postings(data.transactions)
        return data.accounts.map {
            AccountBase(it.copy(balanceCents = 0), it.balanceCents.toBigInteger() - (totals[it.id] ?: BigInteger.ZERO))
        }
    }

    /** 两台 Android 离线新增时可能使用相同自增主键。只移动新建记录，并同步更新来源和退款关联。 */
    private fun remap(base: LedgerBackupPayload, local: LedgerBackupPayload, remote: LedgerBackupPayload): LedgerBackupPayload? {
        fun <T> collisions(b: List<T>, l: List<T>, r: List<T>, id: (T) -> Long): Map<Long, Long> {
            val before = b.map(id).toSet()
            val server = r.associateBy(id)
            val occupied = (before + server.keys + l.map(id)).toMutableSet()
            var next = occupied.maxOrNull() ?: 0L
            return buildMap {
                for (row in l) {
                    val key = id(row)
                    if (key !in before && key in server && server[key] != row) {
                        next = Math.addExact(next, 1)
                        put(key, next)
                    }
                }
            }
        }
        // 回执丢失时，两端可能是同一笔交易的不同修订。保留原键交给冲突确认，避免重复扣款。
        val candidates = collisions(base.transactions, local.transactions, remote.transactions) { it.id }
        val move = if (candidates.isEmpty()) candidates else {
            val left = local.transactions.associateBy { it.id }
            val right = remote.transactions.associateBy { it.id }
            candidates.filterKeys { id ->
                val x = left.getValue(id)
                val y = right.getValue(id)
                val sameSource = x.dedupFingerprint.isNotBlank() && x.dedupFingerprint == y.dedupFingerprint
                val samePayment = x.occurredAt == y.occurredAt && x.merchant == y.merchant
                !sameSource && !samePayment
            }
        }
        if (move.isNotEmpty()) {
            // 换号后若上传成功但回执丢失，重试仍会看到原键冲突。远端新增行可能已包含
            // 这笔交易，无法区分重试和独立消费时保留两端原账本，交由用户核对。
            val known = base.transactions.mapTo(mutableSetOf()) { it.id }
            val moving = local.transactions.asSequence().filter { it.id in move }
                .map { it.occurredAt to it.merchant }.toSet()
            if (remote.transactions.any { it.id !in known && (it.occurredAt to it.merchant) in moving }) {
                return null
            }
        }
        val traces = local.captureTraces.map { it.copy(transactionId = move[it.transactionId] ?: it.transactionId) }
        val renumber = collisions(base.captureTraces, traces, remote.captureTraces) { it.id }
        return local.copy(
            transactions = local.transactions.map { row ->
                row.copy(id = move[row.id] ?: row.id,
                    linkedTransactionId = row.linkedTransactionId?.let { move[it] ?: it })
            },
            captureTraces = traces.map { it.copy(id = renumber[it.id] ?: it.id) }
        )
    }

    fun merge(
        base: LedgerBackupPayload, local: LedgerBackupPayload, remote: LedgerBackupPayload,
        preferRemote: Boolean = false
    ): MergePreview {
        if (same(base, remote) || same(local, remote)) return MergePreview(local, emptyList())
        if (same(base, local)) return MergePreview(remote, emptyList())
        val conflicts = mutableListOf<String>()
        fun <T : Any> combine(name: String, b: List<T>, l: List<T>, r: List<T>, id: (T) -> Long): List<T> {
            val old = b.associateBy(id)
            val left = l.associateBy(id)
            val right = r.associateBy(id)
            return (old.keys + left.keys + right.keys).mapNotNull { key ->
                val x = left[key]
                val y = right[key]
                when {
                    x == y || y == old[key] -> x
                    x == old[key] -> y
                    else -> {
                        conflicts += "$name #$key"
                        if (preferRemote) y else x
                    }
                }
            }
        }
        fun fallback() = MergePreview(if (preferRemote) remote else local, listOf("关联数据存在分歧"), true)
        fun <T : Any> ambiguous(b: List<T>, l: List<T>, r: List<T>, id: (T) -> Long): Boolean {
            val known = b.mapTo(mutableSetOf(), id)
            val server = r.associateBy(id)
            return l.any { row -> id(row) !in known && server[id(row)]?.let { it != row } == true }
        }
        return try {
            // 新账户或分类的主键在两端被赋予了不同含义，不能将另一端的交易静默挂到选中的记录。
            if (ambiguous(openings(base), openings(local), openings(remote)) { it.row.id } ||
                ambiguous(base.categories, local.categories, remote.categories) { it.id }) return fallback()
            val adjusted = remap(base, local, remote) ?: return fallback()
            val tx = combine("交易", base.transactions, adjusted.transactions, remote.transactions) { it.id }
            val oldCounts = base.transactions.groupingBy { it.dedupFingerprint }.eachCount()
            if (tx.filter { it.dedupFingerprint.isNotBlank() }.groupingBy { it.dedupFingerprint }.eachCount()
                    .any { (key, count) -> count > maxOf(1, oldCounts[key] ?: 0) }) return fallback()
            val totals = postings(tx)
            val accounts = combine("账户", openings(base), openings(local), openings(remote)) { it.row.id }
                .map {
                    val balance = it.opening + (totals[it.row.id] ?: BigInteger.ZERO)
                    require(balance.bitLength() <= 63)
                    it.row.copy(balanceCents = balance.toLong())
                }
            val joined = LedgerBackupPayload(
                exportedAt = maxOf(local.exportedAt, remote.exportedAt),
                accounts = accounts, transactions = tx,
                categories = combine("分类", base.categories, local.categories, remote.categories) { it.id },
                budgets = combine("预算", base.budgets, local.budgets, remote.budgets) { it.id },
                captureTraces = combine("来源", base.captureTraces, adjusted.captureTraces, remote.captureTraces) { it.id },
                merchantRules = combine("规则", base.merchantRules, local.merchantRules, remote.merchantRules) { it.id },
                recurringBills = combine("周期账单", base.recurringBills, local.recurringBills, remote.recurringBills) { it.id }
            )
            LedgerBackupSerializer.validate(joined)
            MergePreview(joined, conflicts)
        } catch (_: IllegalArgumentException) {
            fallback()
        } catch (_: ArithmeticException) {
            fallback()
        }
    }
}
