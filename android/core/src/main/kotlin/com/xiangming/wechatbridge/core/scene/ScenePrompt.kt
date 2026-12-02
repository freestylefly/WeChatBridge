package com.xiangming.wechatbridge.core.scene

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object ScenePrompt {
    private val boundaryFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    /**
     * The prompt sent along with a delivery, or null when the scene has
     * neither an instruction nor an output spec.
     *
     * The continuation paragraph is added only when this batch ends after
     * [previousSummaryAt]; with no [currentEnd] it is left out.
     *
     * @param skills Resolves each `{{skill:id}}` for the destination. Null
     *   (no skill library, as on Android today) still renders every
     *   reference, naming skills by id.
     */
    fun render(
        scene: WeChatScene,
        previousSummaryAt: Instant?,
        currentEnd: Instant? = null,
        skills: SkillRenderContext? = null,
        zone: ZoneId = ZoneId.systemDefault(),
        text: SceneText = SceneText.ZhHans,
    ): String? {
        val context = skills ?: SkillRenderContext(agent = null) { id ->
            SkillResolution(id = id, displayName = id, mode = SkillRenderMode.MISSING)
        }
        val phrase = { id: String -> context.phrase(id, text) }
        val instruction = SkillReference.replace(scene.instruction, phrase).trimFoundationWhitespace()
        val output = SkillReference.replace(scene.outputSpec, phrase).trimFoundationWhitespace()
        if (instruction.isEmpty() && output.isEmpty()) return null

        val parts = mutableListOf<String>()
        if (instruction.isNotEmpty()) parts += instruction
        if (output.isNotEmpty()) parts += text.outputSpec(output)
        // Inline references already carry their phrase; declared-only skills
        // get listed under the requirements header. An all-inline scene
        // emits no section at all.
        val inline = (SkillReference.parse(scene.instruction) + SkillReference.parse(scene.outputSpec)).toSet()
        val listed = scene.requiredSkillIDs.filter { it !in inline }.distinct().map { text.skillBullet(phrase(it)) }
        if (listed.isNotEmpty()) {
            parts += (listOf(text.skillRequirementsHeader) + listed).joinToString("\n")
        }
        if (previousSummaryAt != null && currentEnd != null && currentEnd > previousSummaryAt) {
            parts += text.continuation(boundaryFormat.withZone(zone).format(previousSummaryAt))
        }
        return parts.joinToString("\n\n")
    }
}
