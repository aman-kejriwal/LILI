package com.example.skydive.lily

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.PaymentRequiredException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.ToolUseBlock
import com.anthropic.models.messages.WebSearchTool20260318
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.time.Duration

/** Lily thinking with Claude, through a key from the Claude Console. */
class ClaudeBrain(private val client: AnthropicClient) : LilyBrain {
    /** Only ever added to: Claude's thinking blocks are valid only while everything before them is unchanged. */
    private val history = mutableListOf<MessageParam>()
    private var lastUsedMs = 0L
    private var lastPromptTokens = 0L

    override suspend fun carryOut(
        request: String,
        onStep: (String) -> Unit,
        runTool: suspend (name: String, input: Map<*, *>) -> StepResult,
    ): String {
        val now = System.currentTimeMillis()
        // A stale or long conversation costs more than it helps.
        if (now - lastUsedMs > LilyBrain.FORGET_AFTER_MS || lastPromptTokens > LilyBrain.FORGET_ABOVE_TOKENS) history.clear()
        val before = history.size
        var finished = false
        try {
            history += MessageParam.ofUserOfContentBlockParams(listOf(text(request)))
            repeat(LilyBrain.MAX_TURNS) {
                val message = send()
                val stop = message.stopReason().orElse(null)
                val said = message.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("").trim()
                when (stop) {
                    StopReason.TOOL_USE -> {
                        history += message.toParam()
                        history += MessageParam.ofUserOfContentBlockParams(runAll(message, onStep, runTool))
                    }
                    StopReason.PAUSE_TURN -> history += message.toParam()
                    StopReason.END_TURN, StopReason.STOP_SEQUENCE -> {
                        history += message.toParam()
                        finished = true
                        return said.ifEmpty { "Done." }
                    }
                    StopReason.REFUSAL -> throw LilyProblem("Claude declined that request.")
                    StopReason.MAX_TOKENS, StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED -> throw LilyProblem("That got too long to finish. Try a smaller request.")
                    else -> throw LilyProblem("Claude stopped unexpectedly. Try again.")
                }
            }
            throw LilyProblem("Stopped after ${LilyBrain.MAX_TURNS} steps without finishing. Try a smaller request.")
        } finally {
            lastUsedMs = System.currentTimeMillis()
            // Half a request can't stay: the API rejects tool calls that have no results.
            if (!finished) while (history.size > before) history.removeAt(history.lastIndex)
        }
    }

    private suspend fun runAll(
        message: Message,
        onStep: (String) -> Unit,
        runTool: suspend (String, Map<*, *>) -> StepResult,
    ): List<ContentBlockParam> {
        var failed = false
        return message.content().mapNotNull { it.toolUse().orElse(null) }.map { call ->
            // Later steps were planned on the earlier ones working.
            if (failed) return@map result(call, StepResult("Not done, because the step before it failed."), isError = true)
            try {
                val input = call._input().convert(Map::class.java) ?: emptyMap<String, Any>()
                onStep(LilyTools.describe(call.name(), input))
                result(call, runTool(call.name(), input), isError = false)
            } catch (e: StepProblem) {
                failed = true
                result(call, StepResult(e.message.orEmpty()), isError = true)
            }
        }
    }

    private fun result(call: ToolUseBlock, r: StepResult, isError: Boolean): ContentBlockParam {
        val blocks = buildList {
            add(ToolResultBlockParam.Content.Block.ofText(r.text))
            r.jpeg?.let {
                add(ToolResultBlockParam.Content.Block.ofImage(
                    Base64ImageSource.builder().mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).data(it).build(),
                ))
            }
        }
        return ContentBlockParam.ofToolResult(
            ToolResultBlockParam.builder().toolUseId(call.id()).contentOfBlocks(blocks).isError(isError).build(),
        )
    }

    private fun text(s: String) = ContentBlockParam.ofText(TextBlockParam.builder().text(s).build())

    private fun tool(t: LilyTools.Declared): Tool = Tool.builder().name(t.name).description(t.about).inputSchema(
        Tool.InputSchema.builder()
            .properties(Tool.InputSchema.Properties.builder().apply {
                t.fields.forEach { (key, schema) -> putAdditionalProperty(key, JsonValue.from(schema)) }
            }.build())
            .required(t.required).build(),
    ).build()

    private suspend fun send(): Message {
        val params = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(16_000)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .cacheControl(CacheControlEphemeral.builder().build())
            .system(LilyBrain.instructions(SEARCH))
            .apply { LilyTools.declared.forEach { addTool(tool(it)) } }
            .addTool(WebSearchTool20260318.builder().maxUses(5L).addAllowedCaller(WebSearchTool20260318.AllowedCaller.DIRECT).build())
            .messages(history.toList())
            .build()
        val message = try {
            // Interruptible, so Stop doesn't wait for the reply.
            runInterruptible(Dispatchers.IO) { client.messages().create(params) }
        } catch (_: UnauthorizedException) {
            throw LilyProblem("That API key isn't accepted. Check it in Lily's settings.")
        } catch (_: PaymentRequiredException) {
            throw LilyProblem(NO_CREDIT)
        } catch (_: PermissionDeniedException) {
            throw LilyProblem("That API key isn't allowed to use Claude Haiku 5.5.")
        } catch (_: RateLimitException) {
            throw LilyProblem("Claude's usage limit was reached. Wait a minute and try again.")
        } catch (e: AnthropicServiceException) {
            val why = e.message.orEmpty()
            throw LilyProblem(if ("credit balance" in why) NO_CREDIT else "Claude couldn't answer (error ${e.statusCode()}). Try again.")
        } catch (_: AnthropicIoException) {
            throw LilyProblem("Can't reach Claude. Check the internet connection.")
        }
        val used = message.usage()
        lastPromptTokens = used.inputTokens() + used.cacheReadInputTokens().orElse(0L) + used.cacheCreationInputTokens().orElse(0L)
        return message
    }

    companion object {
        /** The same model and effort as Lily on the Mac. */
        const val MODEL = "claude-haiku-5-5"
        private const val SEARCH = "use web_search with the owner's region in mind, even if you feel sure"
        private const val NO_CREDIT = "Your Claude Console account has no credit left. Add some under Billing."

        fun connect(apiKey: String) = ClaudeBrain(
            AnthropicOkHttpClient.builder().apiKey(apiKey).timeout(Duration.ofSeconds(90)).build(),
        )
    }
}
