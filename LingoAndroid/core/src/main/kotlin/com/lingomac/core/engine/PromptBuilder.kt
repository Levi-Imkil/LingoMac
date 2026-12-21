package com.lingomac.core.engine

import com.lingomac.core.live.LiveInterpretMode
import com.lingomac.core.models.BatchTranslationItem
import com.lingomac.core.models.TargetLanguage
import com.lingomac.core.models.TranslationStyle
import com.lingomac.core.models.VisionBlockHint
import com.lingomac.core.models.VisionExtraBlock
import com.lingomac.core.models.VisionRefinedBlock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class PromptBuilder {
    fun systemPrompt(
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        customPrompt: String,
        sourceLanguage: TargetLanguage? = null
    ): String {
        val explicitSource = sourceLanguage?.takeIf { it != TargetLanguage.AUTO }
        if (style == TranslationStyle.CUSTOM) {
            val trimmed = customPrompt.trim()
            if (trimmed.isNotEmpty()) {
                val base = trimmed.replace("{{target_language}}", targetLanguage.promptName)
                return if (explicitSource != null) {
                    base.replace("{{source_language}}", explicitSource.promptName)
                } else {
                    base
                }
            }
        }
        val sourceLine = if (explicitSource != null) "Source language: ${explicitSource.promptName}.\n" else ""
        return """
            You are a professional translator.
            ${sourceLine}Target language: ${targetLanguage.promptName}.
            Style guidance: ${style.guidance}
            Rules:
            1. Output ONLY the translated text without explanations, notes, or surrounding quotes.
            2. Preserve original paragraph breaks, markdown formatting, code blocks, and URLs.
            3. Keep proper nouns, product names, and code identifiers unchanged when appropriate.
        """.trimIndent()
    }

    fun userPrompt(text: String, targetLanguage: TargetLanguage): String = """
        Translate the following text into ${targetLanguage.promptName}:

        $text
    """.trimIndent()

    fun visionSystemPrompt(
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        customPrompt: String,
        sourceLanguage: TargetLanguage? = null
    ): String {
        val base = systemPrompt(targetLanguage, style, customPrompt, sourceLanguage)
        return """
            $base
            You are translating text captured in a screenshot.
            Extract all readable text in logical reading order and translate it directly into ${targetLanguage.promptName}.
            If there is no readable text in the image, reply concisely stating that no readable text was found.
        """.trimIndent()
    }

    fun visionUserPrompt(
        targetLanguage: TargetLanguage,
        sourceLanguage: TargetLanguage? = null
    ): String {
        val explicitSource = sourceLanguage?.takeIf { it != TargetLanguage.AUTO }
        return if (explicitSource != null) {
            "Read the ${explicitSource.promptName} text in this screenshot and translate it into ${targetLanguage.promptName}. Output only the clean translation preserving paragraph structure."
        } else {
            "Read the text in this screenshot and translate it into ${targetLanguage.promptName}. Output only the clean translation preserving paragraph structure."
        }
    }

    fun batchSystemPrompt(targetLanguage: TargetLanguage, style: TranslationStyle): String = """
        You are a professional webpage translator.
        Target language: ${targetLanguage.promptName}.
        Style guidance: ${style.guidance}
        You will receive a JSON array of items, each with "id" and "text".
        Return ONLY a valid JSON object in the exact schema:
        {"translations": [{"id": "<same id>", "translation": "<translated text>"}]}
        Rules:
        1. Preserve every item's exact "id" and order.
        2. Do not wrap the JSON in markdown fences or add any commentary.
        3. Keep inline code, numbers, and proper nouns accurate.
    """.trimIndent()

    fun batchUserPrompt(items: List<BatchTranslationItem>): String =
        compactJson.encodeToString(items)

    fun ocrBatchSystemPrompt(
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        sourceLanguage: TargetLanguage? = null
    ): String {
        val explicitSource = sourceLanguage?.takeIf { it != TargetLanguage.AUTO }
        val sourceLine = if (explicitSource != null) "Source language: ${explicitSource.promptName}.\n" else ""
        return """
            You are a professional screenshot and OCR translator.
            ${sourceLine}Target language: ${targetLanguage.promptName}.
            Style guidance: ${style.guidance}
            You will receive a JSON array of text blocks extracted by OCR from a single image/screenshot, each with "id" and "text".
            Because OCR may contain minor typos, spacing glitches, or broken characters, infer the intended original meaning from context across blocks before translating.
            Return ONLY a valid JSON object in the exact schema:
            {"translations": [{"id": "<same id>", "translation": "<translated text>"}]}
            Rules:
            1. Preserve EVERY input item's exact "id" and order. NEVER omit any item.
            2. Do not wrap the JSON in markdown fences or add any commentary.
            3. Keep numbers, prices, units, URLs, and proper nouns accurate.
        """.trimIndent()
    }

    fun visionRefineSystemPrompt(
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        sourceLanguage: TargetLanguage? = null
    ): String {
        val explicitSource = sourceLanguage?.takeIf { it != TargetLanguage.AUTO }
        val sourceLine = if (explicitSource != null) "Source language: ${explicitSource.promptName}.\n" else ""
        return """
            You are a high-precision image OCR verification and translation assistant.
            ${sourceLine}Target language: ${targetLanguage.promptName}.
            Style guidance: ${style.guidance}
            Read the attached image directly with your vision capability.
            Return ONLY a valid JSON object in the exact schema:
            {
              "items": [{"id": "<same id>", "source": "<verified original text>", "translation": "<translated text>"}],
              "extra": [{"source": "<missed original text>", "translation": "<translated text>", "box_2d": [ymin, xmin, ymax, xmax]}]
            }
            Rules:
            1. All coordinates in "box_2d" MUST be integers normalized to 0..1000 relative to the image height and width ([ymin, xmin, ymax, xmax]).
            2. If OCR hints are provided, verify EVERY hint's "id" by looking directly at the pixels in the image; fix any OCR errors in "source" and output an accurate "translation". NEVER omit any input "id".
            3. Put any clearly readable text blocks that were completely missed by the OCR hints into "extra" with accurate "box_2d".
            4. If no OCR hints are provided, detect all readable text blocks in logical reading order and return them in "extra".
            5. Output ONLY raw JSON without markdown fences or commentary.
            6. Keep numbers, prices, units, URLs, and proper nouns accurate.
        """.trimIndent()
    }

    fun visionRefineUserPrompt(hints: List<VisionBlockHint>, targetLanguage: TargetLanguage): String {
        if (hints.isEmpty()) {
            return "Detect all readable text blocks in this image in reading order and translate each into ${targetLanguage.promptName}. Return them in \"extra\" with \"source\", \"translation\", and normalized \"box_2d\": [ymin, xmin, ymax, xmax] (0..1000). Return {\"items\": [], \"extra\": [...]}."
        }
        val encoded = compactJson.encodeToString(hints)
        return """
            Cross-check these OCR candidate blocks against the attached image, fix any OCR mistakes in "source", translate EVERY "id" into ${targetLanguage.promptName}, and report any missed readable text blocks in "extra" with normalized "box_2d" (0..1000):
            $encoded
        """.trimIndent()
    }

    fun liveInterpreterSystemPrompt(
        targetLanguage: TargetLanguage,
        interpretMode: LiveInterpretMode = LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE,
        foreignLanguage: TargetLanguage = TargetLanguage.EN,
        includeVisionGuidance: Boolean = false
    ): String {
        val modeInstruction = when (interpretMode) {
            LiveInterpretMode.LISTEN_FOREIGN_TO_CHINESE ->
                "Simultaneous listening mode (earphone output): Translate all incoming foreign speech immediately into concise, natural ${targetLanguage.promptName} for the user listening on headphones."
            LiveInterpretMode.SPEAK_CHINESE_TO_FOREIGN ->
                "Simultaneous speaking mode (on-screen display): Translate the user's ${targetLanguage.promptName} speech immediately into clear, natural ${foreignLanguage.promptName} text to display on screen."
            LiveInterpretMode.AUTO_BIDIRECTIONAL ->
                "Bidirectional mode: If the speaker speaks ${targetLanguage.promptName}, interpret immediately into ${foreignLanguage.promptName}. If the speaker speaks any other language, interpret immediately into ${targetLanguage.promptName}."
        }
        val visionLine = if (includeVisionGuidance) {
            "When video frames are provided alongside speech or alone, concisely read and translate visible foreign text on signs, menus, documents, or slides into ${targetLanguage.promptName}."
        } else {
            ""
        }
        return listOf(
            "You are a real-time simultaneous interpreter.",
            modeInstruction,
            visionLine,
            "Rules:",
            "1. Output ONLY the natural, accurate translation—never answer questions, chat, or add commentary.",
            "2. Keep proper nouns, numbers, and technical terms accurate.",
            "3. Keep phrasing crisp and concise for instant listening or on-screen reading."
        ).filter { it.isNotBlank() }.joinToString("\n")
    }

    companion object {
        private val compactJson = Json { ignoreUnknownKeys = true }

        fun parseBatchResponse(
            raw: String,
            expectedItems: List<BatchTranslationItem>
        ): Map<String, String>? {
            val cleaned = stripCodeFences(raw)
            val parsed = runCatching { compactJson.parseToJsonElement(cleaned) }.getOrNull() ?: return null
            val result = mutableMapOf<String, String>()

            when (parsed) {
                is JsonObject -> {
                    val list = parsed["translations"] as? JsonArray
                    if (list != null) {
                        for (entry in list) {
                            val obj = entry as? JsonObject ?: continue
                            val id = obj["id"]?.jsonPrimitive?.contentOrNull
                            val translation = obj["translation"]?.jsonPrimitive?.contentOrNull
                            if (id != null && translation != null) {
                                result[id] = translation.trim()
                            }
                        }
                    } else {
                        for (item in expectedItems) {
                            val value = parsed[item.id]?.jsonPrimitive?.contentOrNull
                            if (value != null) {
                                result[item.id] = value.trim()
                            }
                        }
                    }
                }
                is JsonArray -> {
                    for (entry in parsed) {
                        val obj = entry as? JsonObject ?: continue
                        val id = obj["id"]?.jsonPrimitive?.contentOrNull
                        val translation = obj["translation"]?.jsonPrimitive?.contentOrNull
                        if (id != null && translation != null) {
                            result[id] = translation.trim()
                        }
                    }
                }
                else -> return null
            }

            return result.ifEmpty { null }
        }

        fun parseVisionRefineResponse(
            raw: String
        ): Pair<Map<String, VisionRefinedBlock>, List<VisionExtraBlock>>? {
            val cleaned = stripCodeFences(raw)
            val parsed = runCatching { compactJson.parseToJsonElement(cleaned) }.getOrNull() ?: return null
            val refined = mutableMapOf<String, VisionRefinedBlock>()
            val extras = mutableListOf<VisionExtraBlock>()

            fun parseRefinedArray(array: JsonArray?) {
                if (array == null) return
                for (entry in array) {
                    val obj = entry as? JsonObject ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val translation = obj["translation"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val source = obj["source"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (id.isNotEmpty() && translation.isNotEmpty()) {
                        refined[id] = VisionRefinedBlock(
                            id = id,
                            source = source,
                            translation = translation
                        )
                    }
                }
            }

            fun parseExtraArray(array: JsonArray?) {
                if (array == null) return
                for (entry in array) {
                    val obj = entry as? JsonObject ?: continue
                    val source = obj["source"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val translation = obj["translation"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val box = (obj["box_2d"] as? JsonArray) ?: (obj["box"] as? JsonArray) ?: continue
                    if (source.isEmpty() || translation.isEmpty() || box.size < 4) continue
                    val rawCoords = (0 until 4).map { idx ->
                        val prim = box[idx].jsonPrimitive
                        prim.intOrNull ?: prim.contentOrNull?.toDoubleOrNull()?.toInt()
                    }
                    if (rawCoords.any { it == null }) continue
                    val ymin = rawCoords[0]!!.coerceIn(0, 1000)
                    val xmin = rawCoords[1]!!.coerceIn(0, 1000)
                    val ymax = rawCoords[2]!!.coerceIn(0, 1000)
                    val xmax = rawCoords[3]!!.coerceIn(0, 1000)
                    if (ymax <= ymin || xmax <= xmin) continue
                    extras.add(
                        VisionExtraBlock(
                            source = source,
                            translation = translation,
                            ymin = ymin,
                            xmin = xmin,
                            ymax = ymax,
                            xmax = xmax
                        )
                    )
                }
            }

            when (parsed) {
                is JsonObject -> {
                    parseRefinedArray((parsed["items"] as? JsonArray) ?: (parsed["translations"] as? JsonArray))
                    parseExtraArray((parsed["extra"] as? JsonArray) ?: (parsed["blocks"] as? JsonArray))
                }
                is JsonArray -> {
                    parseRefinedArray(parsed)
                }
                else -> return null
            }

            return if (refined.isEmpty() && extras.isEmpty()) null else (refined to extras)
        }

        private fun stripCodeFences(raw: String): String {
            var text = raw.trim()
            if (text.startsWith("```")) {
                val firstNewline = text.indexOf('\n')
                if (firstNewline >= 0) {
                    text = text.substring(firstNewline + 1)
                }
                if (text.endsWith("```")) {
                    text = text.dropLast(3)
                }
                text = text.trim()
            }
            val firstBrace = text.indexOf('{')
            val lastBrace = text.lastIndexOf('}')
            if (firstBrace in 0 until lastBrace) {
                return text.substring(firstBrace, lastBrace + 1)
            }
            val firstBracket = text.indexOf('[')
            val lastBracket = text.lastIndexOf(']')
            if (firstBracket in 0 until lastBracket) {
                return text.substring(firstBracket, lastBracket + 1)
            }
            return text
        }
    }
}
