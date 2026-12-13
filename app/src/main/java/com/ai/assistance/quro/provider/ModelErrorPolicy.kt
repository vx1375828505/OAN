package com.ai.assistance.quro.provider

import com.ai.assistance.quro.data.model.FallbackStrategy
import com.ai.assistance.quro.data.model.LLMError
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

/**
 * [T-model-error-policy] What a failed model request does next (OAN, 12-13).
 *
 * The owner's rule (12-09, scheduled 12-13): write without the app quietly
 * hopping between models. Concretely, under the group's `default` strategy:
 *
 *  - 429: wait on the SAME model first. The service's `Retry-After` wins
 *    when it gives one (up to [MAX_RETRY_AFTER_SEC]); otherwise 2s / 6s / 15s.
 *    Only after that ladder does the group move to its next model. A
 *    `Retry-After` longer than the cap skips the waiting: sitting a minute
 *    or more on one model is worse than trying the next.
 *  - 401 / 403: the key is wrong or lacks permission. Never switch to a
 *    DIFFERENT model for that; the only move allowed is the same model id
 *    through another endpoint of the group (e.g. the same DeepSeek model via
 *    the official API after a dead relay key), which is not a model change.
 *    With none, stop and say plainly that the key is invalid or lacks access.
 *  - 400 / 413 / 415 / 422: the request itself was rejected. Another model
 *    gets the same request, so stop with the provider's message. (The cases
 *    that can be repaired are already repaired in place and only once:
 *    context-length overflow offloads the largest part, Gemini resends with
 *    the other thinking format.) 402 / 404 / 410 still move on: an empty
 *    balance or a model that no longer exists is that model's problem.
 *  - 5xx and everything else keep the behaviour they had.
 *
 * `always` keeps meaning "switch on any error": the user picked it on purpose.
 */
object ModelErrorPolicy {

    /** Same-model waits for a 429 without `Retry-After`. */
    val RATE_LIMIT_DELAYS_SEC = intArrayOf(2, 6, 15)

    /** A `Retry-After` above this is not waited out on the same model. */
    const val MAX_RETRY_AFTER_SEC = 60

    /** Request-shape rejections: the same request fails on any model. */
    private val REQUEST_REJECTED = setOf(400, 413, 415, 422)

    enum class Switch {
        /** Any other member of the group may take the turn. */
        ANY_MODEL,
        /** Only a member serving the same model id (another endpoint). */
        SAME_MODEL_ONLY,
        /** Stop here and show the error. */
        NONE,
    }

    /**
     * Seconds to wait before the [attempt]-th (0-based) same-model retry of a
     * 429, or null when the turn should not wait on this model any more.
     */
    fun rateLimitDelaySec(attempt: Int, retryAfterSec: Int?): Int? {
        if (attempt !in RATE_LIMIT_DELAYS_SEC.indices) return null
        if (retryAfterSec != null) {
            if (retryAfterSec > MAX_RETRY_AFTER_SEC) return null
            return retryAfterSec.coerceAtLeast(1)
        }
        return RATE_LIMIT_DELAYS_SEC[attempt]
    }

    /** Whether, and where, a failed request may move to another group member. */
    fun switchFor(error: Throwable, strategy: FallbackStrategy): Switch {
        if (strategy == FallbackStrategy.always) return Switch.ANY_MODEL
        val e = error as? LLMError ?: return Switch.NONE
        return when {
            e is LLMError.RateLimited -> Switch.ANY_MODEL
            e.isHttpServerError -> Switch.ANY_MODEL
            e is LLMError.InvalidApiKey -> Switch.SAME_MODEL_ONLY
            e is LLMError.ProviderError && isRequestRejected(e) -> Switch.NONE
            e.isFallbackable -> Switch.ANY_MODEL
            else -> Switch.NONE
        }
    }

    /** True for a 400 / 413 / 415 / 422 the provider answered. */
    fun isRequestRejected(e: LLMError.ProviderError): Boolean {
        val status = e.httpStatus ?: LEADING_STATUS.find(e.detail)?.groupValues?.get(1)?.toIntOrNull()
        return status != null && status in REQUEST_REJECTED
    }

    /** True when [candidateModelId] may take over a turn that failed with [switch]. */
    fun allows(switch: Switch, failedModelId: String, candidateModelId: String): Boolean = when (switch) {
        Switch.ANY_MODEL -> true
        Switch.SAME_MODEL_ONLY -> candidateModelId == failedModelId
        Switch.NONE -> false
    }

    private val LEADING_STATUS = Regex("""^\[(\d{3})]""")
}

/**
 * [T-model-error-policy] `Retry-After` header → whole seconds from now.
 * Accepts delta-seconds ("7", "1.5") and an HTTP-date; anything else is null.
 */
object RetryAfter {
    fun parseSeconds(value: String?, nowMs: Long = System.currentTimeMillis()): Int? {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) return null
        v.toLongOrNull()?.let { return if (it < 0) null else it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
        v.toDoubleOrNull()?.let { return if (it < 0 || it.isNaN()) null else ceil(it).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt() }
        return try {
            val at = ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            ceil((at - nowMs) / 1000.0).toLong().coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        } catch (_: Exception) {
            null
        }
    }
}
