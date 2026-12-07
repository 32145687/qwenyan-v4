package com.qianyan.application.usecase.writing.planning

import com.qianyan.model.ActId
import com.qianyan.model.ArcId
import com.qianyan.model.CharacterId
import com.qianyan.model.ChapterPlanId
import com.qianyan.model.NovelId
import com.qianyan.model.StoryConflictId
import com.qianyan.model.VariantId
import com.qianyan.model.VariantScope
import com.qianyan.model.story.ChapterPlan
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * [ChapterPlan] 输出解析（P11.2）。
 *
 * 把 Planner 的 LLM 原始文本可靠映射为现有 [ChapterPlan]。
 * 规则：
 *  - 结构 ID（novelId / arcId / actId / variantId / scope / chapterPlanId）来自装配上下文，
 *    不由 LLM 生成 —— LLM 只负责创作性字段；
 *  - 空输出 / 非 JSON / 类型错误 / 拆包失败 → [PlanningException.InvalidOutput]（类型化，不经 String.contains）。
 */
object ChapterPlanParser {

    /** 解析 Planner 输出为 [ChapterPlan]。structure 提供结构 ID，raw 提供创作性字段。 */
    fun parse(raw: String, structure: ChapterPlanStructure): ChapterPlan {
        val dto = decode(unwrap(raw))
        return toPlan(dto, structure)
    }

    /**
     * O-114：模型偶尔把 Plan JSON 包进 `{"answer":"…"}` 协议字段、或加 Markdown 围栏——
     * 解析前做**有界解包**（answer 字符串 → 内层文本；围栏剥离；最多两层包裹）。
     * 解包条件从严：顶层对象含字符串 answer 且**不含 chapterGoal**（真 Plan 不会长这样）；
     * 无法识别包裹时原样返回，交给既有类型化错误路径。
     */
    internal fun unwrap(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            val fence = text.lastIndexOf("```")
            if (fence >= 0) text = text.take(fence).trim()
        }
        repeat(2) {
            if (!text.startsWith("{")) return@repeat
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return@repeat
            val answer = obj["answer"] ?: return@repeat
            if (obj["chapterGoal"] != null) return@repeat
            text = when (answer) {
                is JsonPrimitive -> if (answer.isString) answer.content.trim() else return@repeat
                is JsonObject -> answer.toString().trim()
                else -> return@repeat
            }
        }
        return text
    }

    private fun decode(raw: String): PlanDto {
        if (raw.isBlank()) {
            throw PlanningException.InvalidOutput("empty plan output")
        }
        return try {
            json.decodeFromString<PlanDto>(raw)
        } catch (e: Exception) {
            // M-14-FIX2：整段解码失败后，只多试一次「截取首个完整对象」这一种结构容错。
            // 截不出（不以 { 开头 / 对象不完整）或截出的对象仍解码失败 → 走原错误路径，不吞错。
            val candidate = firstCompleteObject(raw)
            if (candidate != null && candidate.length < raw.length) {
                try {
                    return json.decodeFromString<PlanDto>(candidate)
                } catch (inner: Exception) {
                    throw PlanningException.InvalidOutput(decodeFailureDetail(inner.message, raw))
                }
            }
            throw PlanningException.InvalidOutput(decodeFailureDetail(e.message, raw))
        }
    }

    /**
     * M-14-FIX2 步骤 5：decode 失败的诊断上下文（有界）。
     *
     * 既有信息前半段逐字保留；末尾追加「（原文长度 N 字符）」，能取到 offset 时再追加窗口原文。
     * offset 只从异常信息里的「at offset N:」解析，不依赖 kotlinx 内部包。detail 上限 600 字符。
     */
    private fun decodeFailureDetail(message: String?, text: String): String {
        val full = buildString {
            append("illegal json or wrong field type: ")
            append(message)
            append("（原文长度 ${text.length} 字符）")
            val offset = OFFSET_IN_MESSAGE.find(message ?: "")?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (offset != null) {
                val position = offset.coerceIn(0, text.length)
                val before = text.substring(maxOf(0, position - 60), position)
                val after = text.substring(position, minOf(text.length, position + 60))
                append("offset 附近原文：$before◆$after")
            }
        }
        return if (full.length <= DETAIL_MAX_CHARS) full else full.take(DETAIL_MAX_CHARS) + "…（已截断）"
    }

    /**
     * M-14-FIX2：按字符串感知的方式（处理 `\"` 与 `\\`）配对括号，返回**首个完整对象**的文本。
     *
     * 只在整段解码失败后调用；必须以 `{` 开头（不剥离引导语）。截不出完整对象 → null。
     */
    private fun firstCompleteObject(text: String): String? {
        if (!text.startsWith("{")) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in text.indices) {
            val c = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth += 1
                    '}', ']' -> {
                        depth -= 1
                        if (depth == 0 && c == '}') return text.substring(0, index + 1)
                    }
                }
            }
        }
        return null
    }

    private fun toPlan(dto: PlanDto, s: ChapterPlanStructure): ChapterPlan {
        // 空计划防护：chapterGoal 是 PlanDto 唯一必填创作字段，缺失或为空 → 类型化错误，
        // 避免 LLM 输出无关 JSON（如默认 Mock 词汇响应）被静默接受为"空计划"。
        if (dto.chapterGoal.isBlank()) {
            throw PlanningException.InvalidOutput("plan is empty: missing chapterGoal")
        }
        return ChapterPlan(
        chapterPlanId = ChapterPlanId(s.chapterPlanId),
        chapterId = null,
        arcId = s.arcId,
        actId = s.actId,
        novelId = s.novelId,
        variantId = s.variantId,
        scope = s.scope,
        chapterGoal = dto.chapterGoal,
        mainConflict = dto.mainConflict?.takeIf { it.isNotBlank() }?.let { StoryConflictId(it) },
        characterGoals = dto.characterGoals.mapKeys { (k, _) -> CharacterId(k) },
        expectedEvents = dto.expectedEvents,
        emotionalDirection = dto.emotionalDirection,
        endingHook = dto.endingHook,
        constraints = dto.constraints,
        forbiddenEvents = dto.forbiddenEvents,
        )
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** decode 失败 detail 的上限（含追加的诊断上下文）。 */
    private const val DETAIL_MAX_CHARS: Int = 600

    /** 只从异常信息解析 offset（不依赖 kotlinx.serialization.json.internal）。 */
    private val OFFSET_IN_MESSAGE = Regex("at offset (\\d+):")

    /** Planner JSON 的创作性字段 DTO。chapterGoal 必填（缺失 → 解码即失败）；其余可选。 */
    @Serializable
    private data class PlanDto(
        val chapterGoal: String,
        val mainConflict: String? = null,
        val characterGoals: Map<String, String> = emptyMap(),
        val expectedEvents: List<String> = emptyList(),
        val emotionalDirection: String = "",
        val endingHook: String = "",
        val constraints: List<String> = emptyList(),
        val forbiddenEvents: List<String> = emptyList(),
    )
}

/**
 * [ChapterPlan] 的结构 ID 载体：由 Planning 上下文提供（novelId / arcId / actId / variantId / scope / 新 chapterPlanId）。
 * 解析器据此把 LLM 创作性字段并合为完整 ChapterPlan，避免让 LLM 生产领域 ID。
 */
data class ChapterPlanStructure(
    val novelId: NovelId,
    val arcId: ArcId,
    val actId: ActId,
    val variantId: VariantId? = null,
    val scope: VariantScope = VariantScope.ORIGINAL,
    val chapterPlanId: String,
)