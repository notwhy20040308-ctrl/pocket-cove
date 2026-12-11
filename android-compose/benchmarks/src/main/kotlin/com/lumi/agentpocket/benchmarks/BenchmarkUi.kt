package com.lumi.agentpocket.benchmarks

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

internal val POCKET_PACKAGE: String
    get() = InstrumentationRegistry.getArguments()
        .getString("targetAppId")
        ?.takeIf { it.isNotBlank() }
        ?: InstrumentationRegistry.getInstrumentation().targetContext.packageName.removeSuffix(".test")

internal class BenchmarkUi(private val device: UiDevice) {
    private val demoEntry = text("Try Offline Demo", "先离线体验")
    private val demoActive = text("Demo", "示例")
    private val settings = By.desc(labels("Settings", "设置")).pkg(POCKET_PACKAGE)
    private val appearance = text("Appearance & Interaction", "外观与交互")
    private val feed = By.scrollable(true).pkg(POCKET_PACKAGE)
    private val session = text(
        "Refactor auth token refresh & add unit tests",
        "重构登录令牌刷新链路并补充单元测试",
    )
    private val composer = By.desc(labels("Message input", "消息输入框")).pkg(POCKET_PACKAGE)

    fun awaitHome() {
        await(settings)
    }

    fun enterOfflineDemo() {
        if (!device.hasObject(demoActive)) {
            reveal(demoEntry).click()
            await(demoActive)
        }
    }

    fun scrollFeed() {
        val viewport = await(feed).visibleBounds
        val x = viewport.centerX()
        val upper = viewport.top + viewport.height() / 4
        val lower = viewport.bottom - viewport.height() / 4
        repeat(2) {
            check(device.swipe(x, lower, x, upper, 30))
            device.waitForIdle(750)
            check(device.swipe(x, upper, x, lower, 30))
            device.waitForIdle(750)
        }
    }

    fun openSessionAndReturn() {
        reveal(session).click()
        await(composer)
        device.pressBack()
        awaitHome()
    }

    fun switchSkin() {
        await(settings).click()
        reveal(appearance)
        tapSkin(text("Paper Journal", "纸质手账"))
        tapSkin(text("Liquid Glass", "液态玻璃"))
        device.pressBack()
        awaitHome()
    }

    private fun tapSkin(selector: BySelector) {
        repeat(2) {
            try {
                reveal(selector).click()
                return
            } catch (_: StaleObjectException) {
                // Skin recomposition replaces the accessibility nodes.
            }
        }
        reveal(selector).click()
    }

    private fun reveal(selector: BySelector): UiObject2 {
        repeat(5) {
            device.wait(Until.findObject(selector), 1_000)?.let { return it }
            await(feed).scroll(Direction.DOWN, 0.65f)
        }
        return await(selector)
    }

    private fun await(selector: BySelector): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), 15_000)) {
            "AgentPocket did not expose $selector"
        }

    private fun text(vararg labels: String) = By.text(labels(*labels)).pkg(POCKET_PACKAGE)
    private fun labels(vararg values: String): Pattern =
        Pattern.compile(values.joinToString("|", transform = Pattern::quote))
}
