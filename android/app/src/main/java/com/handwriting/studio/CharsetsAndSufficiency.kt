package com.handwriting.studio

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.round

object CharsetsAndSufficiency {

    val CHOSEONG_LIST = listOf(
        "ㄱ", "ㄲ", "ㄴ", "ㄷ", "ㄸ", "ㄹ", "ㅁ", "ㅂ", "ㅃ", "ㅅ",
        "ㅆ", "ㅇ", "ㅈ", "ㅉ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ"
    )

    val JUNGSEONG_LIST = listOf(
        "ㅏ", "ㅐ", "ㅑ", "ㅒ", "ㅓ", "ㅔ", "ㅕ", "ㅖ", "ㅗ", "ㅘ",
        "ㅙ", "ㅚ", "ㅛ", "ㅜ", "ㅝ", "ㅞ", "ㅟ", "ㅠ", "ㅡ", "ㅢ", "ㅣ"
    )

    val JONGSEONG_LIST = listOf(
        "", "ㄱ", "ㄲ", "ㄳ", "ㄴ", "ㄵ", "ㄶ", "ㄷ", "ㄹ", "ㄺ",
        "ㄻ", "ㄼ", "ㄽ", "ㄾ", "ㄿ", "ㅀ", "ㅁ", "ㅂ", "ㅄ", "ㅅ",
        "ㅆ", "ㅇ", "ㅈ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ"
    )

    val COMPOUND_JONGSEONG = mapOf(
        "ㄳ" to ("ㄱ" to "ㅅ"),
        "ㄵ" to ("ㄴ" to "ㅈ"),
        "ㄶ" to ("ㄴ" to "ㅎ"),
        "ㄺ" to ("ㄹ" to "ㄱ"),
        "ㄻ" to ("ㄹ" to "ㅁ"),
        "ㄼ" to ("ㄹ" to "ㅂ"),
        "ㄽ" to ("ㄹ" to "ㅅ"),
        "ㄾ" to ("ㄹ" to "ㅌ"),
        "ㄿ" to ("ㄹ" to "ㅍ"),
        "ㅀ" to ("ㄹ" to "ㅎ"),
        "ㅄ" to ("ㅂ" to "ㅅ")
    )

    val RIGHT_VOWELS = setOf("ㅏ", "ㅐ", "ㅑ", "ㅒ", "ㅓ", "ㅔ", "ㅕ", "ㅖ", "ㅣ")
    val BOTTOM_VOWELS = setOf("ㅗ", "ㅛ", "ㅜ", "ㅠ", "ㅡ")

    private val KO_CORE_SYLLABLES = "가나다라마바사아자차카타파하한글과제문답번호이름날짜작성내용".map { it.toString() }
    private val KO_REC_SYLLABLES = "국영수학습풀기서술형정오렸겠습니다합력았었음를은는에서의으로".map { it.toString() }

    private val EN_LOWER = ('a'..'z').map { it.toString() }
    private val EN_UPPER = ('A'..'Z').map { it.toString() }
    private val EN_DIGITS = ('0'..'9').map { it.toString() }
    private val EN_PUNCT = ".,?!'\"()-:".map { it.toString() }

    private val KK_LOWER = "аәбвгғдеёжзийкқлмнңоөпрстуұүфхһцчшщъыіьэюя".map { it.toString() }
    private val KK_UPPER = "АӘБВГҒДЕЁЖЗИЙКҚЛМНҢОӨПРСТУҰҮФХҺЦЧШЩЪЫІЬЭЮЯ".map { it.toString() }

    data class LangSpec(
        val code: String,
        val name: String,
        val coreGroups: LinkedHashMap<String, List<String>>,
        val recGroups: LinkedHashMap<String, List<String>>
    ) {
        val coreChars: List<String> = coreGroups.values.flatten().distinct()
        val recChars: List<String> = recGroups.values.flatten().distinct().filterNot { it in coreChars }
    }

    val SPECS: LinkedHashMap<String, LangSpec> = linkedMapOf(
        "ko" to LangSpec(
            "ko",
            "한국어 (Korean)",
            linkedMapOf(
                "초성 (19자)" to CHOSEONG_LIST,
                "중성 (21자)" to JUNGSEONG_LIST,
                "필수 대표 음절 (30자)" to KO_CORE_SYLLABLES
            ),
            linkedMapOf("권장 음절 (28자)" to KO_REC_SYLLABLES)
        ),
        "en" to LangSpec(
            "en",
            "English",
            linkedMapOf(
                "소문자 (a-z)" to EN_LOWER,
                "대문자 (A-Z)" to EN_UPPER,
                "숫자 (0-9)" to EN_DIGITS,
                "기본 기호" to EN_PUNCT
            ),
            linkedMapOf()
        ),
        "kk" to LangSpec(
            "kk",
            "Қазақша (Kazakh Cyrillic)",
            linkedMapOf(
                "카자흐어 소문자 (42자)" to KK_LOWER,
                "카자흐어 대문자 (42자)" to KK_UPPER
            ),
            linkedMapOf()
        )
    )

    fun getCatalogJson(): JSONObject {
        val out = JSONObject()
        for ((code, spec) in SPECS) {
            val obj = JSONObject()
            obj.put("code", spec.code)
            obj.put("name", spec.name)
            obj.put("core_groups", groupsToJson(spec.coreGroups))
            obj.put("recommended_groups", groupsToJson(spec.recGroups))
            obj.put("core_total", spec.coreChars.size)
            obj.put("recommended_total", spec.recChars.size)
            out.put(code, obj)
        }
        return out
    }

    private fun groupsToJson(groups: Map<String, List<String>>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in groups) {
            obj.put(k, JSONArray(v))
        }
        return obj
    }

    fun evaluateProfileSufficiency(sampleCounts: Map<String, Int>, profileId: String = "default"): JSONObject {
        val langsObj = JSONObject()
        val readyLangs = mutableListOf<String>()
        val suffLangs = mutableListOf<String>()

        for ((code, spec) in SPECS) {
            val langJson = evaluateLang(spec, sampleCounts)
            langsObj.put(code, langJson)
            if (langJson.getBoolean("can_generate")) readyLangs.add(code)
            val st = langJson.getString("status")
            if (st == "sufficient" || st == "optimal") suffLangs.add(code)
        }

        val (overallStatus, overallLabel, overallGuidance) = when {
            suffLangs.size == SPECS.size -> Triple(
                "optimal",
                "3개 언어 모두 충분함",
                "한국어, 영어, 카자흐어 필기체가 모두 충분히 수집되었습니다!"
            )
            readyLangs.isNotEmpty() -> Triple(
                "partial",
                "${readyLangs.size}/3 언어 작성 가능",
                "현재 ${readyLangs.joinToString(", ") { SPECS[it]!!.name }} 작성 가능. 나머지 언어도 필수 글자 60% 이상을 채워주세요."
            )
            else -> Triple(
                "insufficient",
                "필기체 수집 필요",
                "아직 작성 가능한 언어가 없습니다. 최소 1개 언어의 필수 글자 60% 이상을 수집해 주세요."
            )
        }

        val countsJson = JSONObject()
        for ((k, v) in sampleCounts) {
            if (v > 0) countsJson.put(k, v)
        }

        return JSONObject().apply {
            put("profile_id", profileId)
            put("total_samples", sampleCounts.values.sum())
            put("unique_chars", sampleCounts.count { it.value > 0 })
            put("overall_status", overallStatus)
            put("overall_label", overallLabel)
            put("overall_guidance", overallGuidance)
            put("ready_languages", JSONArray(readyLangs))
            put("languages", langsObj)
            put("sample_counts", countsJson)
        }
    }

    private fun evaluateLang(spec: LangSpec, counts: Map<String, Int>): JSONObject {
        val core = spec.coreChars
        val rec = spec.recChars
        val collectedCore = core.filter { (counts[it] ?: 0) >= 1 }
        val multiCore = core.filter { (counts[it] ?: 0) >= 2 }
        val missingCore = core.filter { (counts[it] ?: 0) < 1 }
        val collectedRec = rec.filter { (counts[it] ?: 0) >= 1 }
        val missingRec = rec.filter { (counts[it] ?: 0) < 1 }

        val coreTotal = core.size
        val coreCount = collectedCore.size
        val corePct = if (coreTotal > 0) round((coreCount.toDouble() / coreTotal) * 1000.0) / 10.0 else 100.0
        val multiPct = if (coreTotal > 0) round((multiCore.size.toDouble() / coreTotal) * 1000.0) / 10.0 else 100.0
        val recTotal = rec.size
        val recCount = collectedRec.size
        val recPct = if (recTotal > 0) round((recCount.toDouble() / recTotal) * 1000.0) / 10.0 else 100.0

        val (status, label, guidance) = when {
            coreCount == 0 -> Triple(
                "empty", "미수집",
                "${spec.name} 필기체가 아직 없습니다. 필수 글자를 입력해 주세요."
            )
            corePct < 60.0 -> {
                val needed = maxOf(1, ceil(coreTotal * 0.6).toInt() - coreCount)
                Triple(
                    "insufficient", "자료 부족",
                    "필수 글자 $coreCount/${coreTotal}자(${corePct}%) 수집됨. 최소 작성을 위해 ${needed}자 이상 더 필요합니다."
                )
            }
            corePct < 100.0 -> Triple(
                "minimal", "최소 가능 (보완 권장)",
                "기본 작성은 가능하지만, 누락된 필수 글자 ${missingCore.size}자를 추가하면 자연스럽게 출력됩니다."
            )
            multiPct < 40.0 || (recTotal > 0 && recPct < 50.0) -> Triple(
                "sufficient", "충분함",
                "필수 글자 ${coreTotal}자를 모두 수집했습니다! 과제 작성에 충분합니다."
            )
            else -> Triple(
                "optimal", "최적화 완료",
                "${spec.name} 필기체 데이터가 매우 풍부합니다. 높은 자연스러움으로 과제를 작성할 수 있습니다."
            )
        }

        return JSONObject().apply {
            put("code", spec.code)
            put("name", spec.name)
            put("core_total", coreTotal)
            put("core_collected", coreCount)
            put("core_pct", corePct)
            put("multi_sample_count", multiCore.size)
            put("multi_sample_pct", multiPct)
            put("recommended_total", recTotal)
            put("recommended_collected", recCount)
            put("recommended_pct", recPct)
            put("status", status)
            put("status_label", label)
            put("can_generate", corePct >= 60.0)
            put("missing_core", JSONArray(missingCore))
            put("missing_recommended", JSONArray(missingRec))
            put("guidance", guidance)
        }
    }
}
