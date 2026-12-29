package com.traceledger.app.domain.privacy

/** 使用单调时钟，仅由本应用发起且已收到结果的文件选择流程可延长一次宽限期。 */
class LockWindow {
    private var started: Long? = null
    private var returned: Long? = null

    fun startDocument(now: Long) {
        started = now
        returned = null
    }

    fun documentReturned(now: Long) {
        if (started != null) returned = now
    }

    fun shouldLock(stoppedAt: Long, now: Long, deviceLocked: Boolean): Boolean {
        val start = started
        val end = returned
        started = null
        returned = null
        val validReturn = start != null && end != null && start <= stoppedAt &&
            now - start in 0L..120_000L && now - end in 0L..5_000L
        return deviceLocked || (stoppedAt > 0L && now - stoppedAt > 30_000L && !validReturn)
    }
}
