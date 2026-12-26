package com.example.skydive.lily

import android.app.UiAutomation
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anthropic.client.AnthropicClientImpl
import com.anthropic.core.ClientOptions
import com.anthropic.core.RequestOptions
import com.anthropic.core.http.Headers
import com.anthropic.core.http.HttpClient
import com.anthropic.core.http.HttpRequest
import com.anthropic.core.http.HttpResponse
import com.example.skydive.control.SkydiveAccessibilityService
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture

/**
 * Drives the phone's real Settings app with the real SDK and a scripted stand-in for Claude, so it costs nothing.
 * Runs on emulators only, because it turns Skydive phone control on.
 */
@RunWith(AndroidJUnit4::class)
class LilyOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val asked = mutableListOf<Approval>()

    @Before fun waitForPhoneControl() = runBlocking {
        assumeTrue("emulator only", Build.HARDWARE in listOf("ranchu", "goldfish"))
        val shell = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun sh(command: String) = ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand(command)).use { it.readBytes() }
        // Starting a test run stops the app, and Android then turns its accessibility service off.
        // The setting can still say on, so switch it off first to make Android connect it again.
        if (SkydiveAccessibilityService.instance == null) {
            sh("settings delete secure enabled_accessibility_services")
            delay(500)
            sh("settings put secure enabled_accessibility_services ${context.packageName}/${SkydiveAccessibilityService::class.java.name}")
            sh("settings put secure accessibility_enabled 1")
        }
        // Each test starts from the first page of Settings.
        sh("am force-stop com.android.settings")
        sh("am force-stop com.google.android.settings.intelligence")
        repeat(100) { if (SkydiveAccessibilityService.instance == null) delay(100) }
        assertTrue("phone control didn't connect", SkydiveAccessibilityService.instance != null)
    }

    /** Replies with each script entry in turn. An entry sees the request, so it can pick item numbers off the screen. */
    private class FakeClaude(private val script: List<(JSONObject) -> JSONObject>) : HttpClient {
        val requests = mutableListOf<JSONObject>()
        override fun execute(request: HttpRequest, requestOptions: RequestOptions): HttpResponse {
            val body = ByteArrayOutputStream().also { request.body().get().writeTo(it) }.toString("UTF-8")
            val json = JSONObject(body)
            requests += json
            val reply = script[requests.size - 1](json).toString().toByteArray()
            return object : HttpResponse {
                override fun statusCode() = 200
                override fun headers() = Headers.builder().put("content-type", "application/json").build()
                override fun body() = reply.inputStream()
                override fun close() = Unit
            }
        }
        override fun executeAsync(request: HttpRequest, requestOptions: RequestOptions): CompletableFuture<HttpResponse> =
            throw UnsupportedOperationException()
        override fun close() = Unit
    }

    private fun message(stop: String, vararg blocks: JSONObject) = JSONObject()
        .put("id", "msg_1").put("type", "message").put("role", "assistant").put("model", ClaudeBrain.MODEL)
        .put("content", JSONArray(blocks.toList())).put("stop_reason", stop).put("stop_sequence", JSONObject.NULL)
        .put("usage", JSONObject().put("input_tokens", 10).put("output_tokens", 5))

    private var calls = 0
    private fun use(name: String, vararg input: Pair<String, Any>) = JSONObject()
        .put("type", "tool_use").put("id", "toolu_${++calls}").put("name", name).put("input", JSONObject(input.toMap()))
    private fun say(text: String) = message("end_turn", JSONObject().put("type", "text").put("text", text))

    private fun lastResults(request: JSONObject): List<JSONObject> {
        val messages = request.getJSONArray("messages")
        val content = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
        return (0 until content.length()).map { content.getJSONObject(it) }
    }
    private fun textOf(result: JSONObject) = result.getJSONArray("content").getJSONObject(0).getString("text")
    private fun itemNamed(screen: String, words: String) =
        Regex("\\[(\\d+)] [^\\n]*$words").find(screen)?.groupValues?.get(1)?.toInt() ?: error("no '$words' in:\n$screen")

    private fun tools(allow: Boolean) = LilyTools(context, ask = { asked += it; allow })
    private fun brain(fake: FakeClaude) = ClaudeBrain(AnthropicClientImpl(ClientOptions.builder().httpClient(fake).build()))

    @Test fun carriesOutARequestInAnotherApp() = runBlocking {
        val tools = tools(allow = false)
        val fake = FakeClaude(listOf(
            { _ -> message("tool_use", use("open_app", "name" to "settings")) },
            { r ->
                val screen = textOf(lastResults(r).single())
                assertTrue(screen, "App: Settings" in screen)
                message("tool_use", use("scroll", "direction" to "down"), use("screenshot"), use("calculate", "expression" to "450+99.5"))
            },
            { r ->
                val results = lastResults(r)
                assertEquals(3, results.size)
                assertEquals("image", results[1].getJSONArray("content").getJSONObject(1).getString("type"))
                assertEquals("549.5", textOf(results[2]))
                message("tool_use", use("press", "item" to 999_999), use("key", "name" to "home"))
            },
            { r ->
                val results = lastResults(r)
                assertTrue(results.all { it.getBoolean("is_error") })
                assertTrue(textOf(results[1]).startsWith("Not done"))
                say("All set.")
            },
            { _ -> say("Second.") },
        ))
        val brain = brain(fake)
        assertEquals("All set.", brain.carryOut("open settings", {}, tools::run))
        assertEquals("Second.", brain.carryOut("and again", {}, tools::run))
        // The earlier conversation goes back unchanged, or Claude's thinking blocks stop being valid.
        val first = fake.requests[3].getJSONArray("messages")
        val later = fake.requests[4].getJSONArray("messages")
        for (i in 0 until first.length()) assertEquals(first.getJSONObject(i).toString(), later.getJSONObject(i).toString())
        assertTrue(asked.isEmpty())
    }

    @Test fun typesAndSearchesWithoutAsking() = runBlocking {
        val tools = tools(allow = false)
        tools.run("open_app", mapOf("name" to "Settings"))
        var screen = tools.run("read_screen", emptyMap<String, Any>()).text
        repeat(4) { if (!Regex("(?i)search").containsMatchIn(screen)) screen = tools.run("scroll", mapOf("direction" to "up")).text }
        screen = tools.run("press", mapOf("item" to itemNamed(screen, "(?i:search)"))).text
        val field = Regex("\\[(\\d+)] [^\\n]*text field").find(screen)?.groupValues?.get(1)?.toInt() ?: error("no field in:\n$screen")
        screen = tools.run("type_text", mapOf("text" to "battery", "item" to field)).text
        assertTrue(screen, "Typed it." in screen && "battery" in screen.lowercase())
        assertTrue(asked.isEmpty())
    }

    @Test fun goesStraightToSettingsPagesAndSearchesFromTheButton() = runBlocking {
        val tools = tools(allow = false)
        // Slow emulators can need another look, as a model would take.
        suspend fun page(expected: String, vararg input: Pair<String, String>): String {
            var seen = tools.run("open_settings", mapOf(*input)).text
            repeat(3) { if (!seen.contains(expected, ignoreCase = true)) seen = tools.run("wait", mapOf("seconds" to 2)).text }
            assertTrue(seen, seen.contains(expected, ignoreCase = true))
            return seen
        }
        page("Device name", "page" to "about_phone")
        page("Dark theme", "page" to "dark_theme")
        page("Force stop", "page" to "app_info", "app" to "Chrome")
        val main = page("Search", "page" to "main")
        // Typing into the search button opens the field behind it, and Enter there asks nothing.
        val typed = tools.run("type_text", mapOf("item" to itemNamed(main, "Search"), "text" to "Battery", "enter" to true)).text
        assertTrue(typed, "Typed it" in typed)
    }

    @Test fun decliningStopsARiskyPress() = runBlocking {
        val tools = tools(allow = false)
        // The system's own uninstall-style screen for this test app; nothing is pressed because the answer is no.
        SkydiveAccessibilityService.instance!!.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:com.android.chrome"))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val screen = tools.run("wait", mapOf("seconds" to 4)).text
        val problem = runCatching { tools.run("press", mapOf("item" to itemNamed(screen, "(Disable|Uninstall|Force stop)"))) }.exceptionOrNull()
        assertTrue("$problem on\n$screen", problem is StepProblem && "declined" in problem.message!!)
        assertEquals(1, asked.size)
    }

    @Test fun allowCardOverAnotherAppStopsTheTask() = runBlocking {
        val service = SkydiveAccessibilityService.instance!!
        val fake = FakeClaude(listOf(
            { _ -> message("tool_use", use("open_link", "url" to "smsto:5550100?body=hello"), use("wait", "seconds" to 5)) },
            { r -> message("tool_use", use("press", "item" to itemNamed(textOf(lastResults(r).last()), "Send "))) },
            { r ->
                assertTrue(textOf(lastResults(r).single()), "declined" in textOf(lastResults(r).single()))
                say("I didn't send it.")
            },
        ))
        lateinit var agent: LilyAgent
        InstrumentationRegistry.getInstrumentation().runOnMainSync { agent = LilyAgent(context, { false }) { brain(fake) } }
        agent.saveKey("sk-ant-test")
        agent.setSpeaks(false)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { agent.run("text 5550100 hello") }
        repeat(200) { if (agent.state.value.approval == null && agent.state.value.phase == LilyState.Phase.WORKING) delay(100) }
        assertTrue("${agent.state.value}", agent.state.value.approval != null)
        assertTrue("card says: ${agent.state.value.approval!!.detail}\n${fake.requests.last()}", "hello" in agent.state.value.approval!!.detail)
        assertTrue("card says: ${agent.state.value.approval!!.detail}", Regex("goes to: .*555").containsMatchIn(agent.state.value.approval!!.detail))
        delay(700)
        val picture = java.io.File(context.getExternalFilesDir(null), "card.png")
        picture.outputStream().use { service.screenshot()!!.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val no = service.windows.firstNotNullOf { w -> w.root?.findAccessibilityNodeInfosByText("Don't allow")?.firstOrNull() }
        assertTrue(no.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
        repeat(100) { if (agent.state.value.phase == LilyState.Phase.WORKING) delay(100) }
        assertEquals("I didn't send it.", agent.state.value.reply)
        agent.removeKey()
        agent.setSpeaks(true)
    }

    @Test fun stopLeavesACleanConversation() = runBlocking {
        val main = InstrumentationRegistry.getInstrumentation()
        val fake = FakeClaude(listOf(
            { _ -> message("tool_use", use("tap", "x" to 1, "y" to 1)) },
            { _ -> say("Hello.") },
        ))
        lateinit var agent: LilyAgent
        main.runOnMainSync { agent = LilyAgent(context, { false }) { brain(fake) } }
        agent.saveKey("sk-ant-test")
        agent.setSpeaks(false)
        main.runOnMainSync { agent.run("do something risky") }
        repeat(100) { if (agent.state.value.approval == null) delay(100) }
        main.runOnMainSync { agent.stop() }
        assertEquals("Stopped.", agent.state.value.reply)
        delay(500)
        main.runOnMainSync { agent.run("say hello") }
        repeat(100) { if (agent.state.value.phase == LilyState.Phase.WORKING) delay(100) }
        assertEquals("Hello.", agent.state.value.reply)
        val messages = fake.requests[1].getJSONArray("messages")
        assertEquals(1, messages.length())
        assertTrue(messages.toString(), "stopped partway" in messages.toString())
        agent.removeKey()
        agent.setSpeaks(true)
    }

    @Test fun geminiCarriesOutARequestToo() = runBlocking {
        val tools = tools(allow = false)
        val requests = mutableListOf<JSONObject>()
        fun turn(vararg parts: JSONObject) = 200 to JSONObject().put("candidates", JSONArray().put(JSONObject().put("finishReason", "STOP")
            .put("content", JSONObject().put("role", "model").put("parts", JSONArray(parts.toList()))))).toString()
        fun call(name: String, args: JSONObject = JSONObject()) = JSONObject().put("thoughtSignature", "sig-$name")
            .put("functionCall", JSONObject().put("id", "id-$name").put("name", name).put("args", args))
        fun results(r: JSONObject) = r.getJSONArray("contents").run { getJSONObject(length() - 1) }.getJSONArray("parts")
            .run { (0 until length()).map { getJSONObject(it).getJSONObject("functionResponse") } }
        val brain = GeminiBrain { body ->
            requests += JSONObject(body)
            when (requests.size) {
                1 -> turn(call("open_app", JSONObject().put("name", "settings")))
                2 -> 429 to """{"error":{"code":429,"details":[{"retryDelay":"0s"}]}}"""
                3 -> {
                    val screen = results(requests.last()).single().getJSONObject("response").getString("output")
                    assertTrue(screen, "App: Settings" in screen)
                    turn(call("press", JSONObject().put("item", itemNamed(screen, "Display"))), call("screenshot"), call("press", JSONObject().put("item", 999_999)))
                }
                4 -> {
                    val (pressed, shot, missing) = results(requests.last())
                    assertEquals("id-press", pressed.getString("id"))
                    assertTrue("$pressed", "Pressed" in pressed.getJSONObject("response").getString("output"))
                    assertEquals("image/jpeg", shot.getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData").getString("mimeType"))
                    assertTrue(missing.getJSONObject("response").has("error"))
                    // Signatures go back untouched.
                    assertTrue("sig-open_app" in requests.last().getJSONArray("contents").getJSONObject(1).toString())
                    turn(JSONObject().put("text", "All set."))
                }
                else -> 429 to """{"error":{"details":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}}"""
            }
        }
        val steps = mutableListOf<String>()
        assertEquals("All set.", brain.carryOut("open display settings", { steps += it }, tools::run))
        assertTrue("$steps", steps.any { "Waiting" in it && "free limit" in it })
        val problem = runCatching { brain.carryOut("again", {}, tools::run) }.exceptionOrNull()
        assertTrue("$problem", problem is LilyProblem && "free Gemini limit" in problem.message!!)
        // Google itself turns down a made-up key, which shows the request reaches it.
        val refused = runCatching { GeminiBrain.connect("AIza" + "x".repeat(35)).carryOut("hi", {}, tools::run) }.exceptionOrNull()
        assertTrue("$refused", refused is LilyProblem && "isn't accepted" in refused.message!!)
    }
}
