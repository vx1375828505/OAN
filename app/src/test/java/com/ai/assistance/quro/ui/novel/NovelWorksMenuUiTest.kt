package com.ai.assistance.quro.ui.novel

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import com.ai.assistance.quro.core.novel.NovelRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [T-novel-ui-test] 作品页第一屏：绑定状态必须在列表上看得见。
 *
 * 只钉一件小事（先有回归网，不追求覆盖整页）：作品绑定会话后，行副标题出现「已绑定会话」徽标；
 * 没绑定就不出现。Robolectric + Compose 语义树，跑在 JVM，不连网络不碰真机。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NovelWorksMenuUiTest {

    @get:Rule
    val compose: ComposeContentTestRule = createComposeRule()

    private fun seedWork(title: String, bound: Boolean) {
        // RuntimeEnvironment 直接拿 Robolectric 的 Application，避免为测试再引 androidx.test:core
        val context = RuntimeEnvironment.getApplication()
        val repository = NovelRepository.fromContext(context)
        val work = repository.createWork(title, "xianxia", "Volume 1")
        if (bound) repository.bindSession(work.id, "session-ui-test")
    }

    private fun renderWorks() {
        compose.setContent {
            NovelWorksScreen(onBack = {}, onOpenWork = {}, onOpenSession = {})
        }
        compose.waitForIdle()
    }

    /** 徽标文案从资源里取，测试不写死任何一种语言。 */
    private fun badgeText(): String =
        RuntimeEnvironment.getApplication().getString(com.ai.assistance.quro.R.string.novel_session_bound)

    private fun badgeVisible(): Boolean =
        compose.onAllNodesWithText(badgeText()).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a bound work shows the bound badge in the row`() {
        seedWork("Bound Book", bound = true)
        renderWorks()
        assertTrue("a bound work must show the bound-session badge", badgeVisible())
    }

    @Test
    fun `an unbound work shows no bound badge`() {
        seedWork("Plain Book", bound = false)
        renderWorks()
        assertFalse("an unbound work must not show the bound-session badge", badgeVisible())
    }
}