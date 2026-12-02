"""Language character sets and handwriting sufficiency evaluation for Korean, English, and Kazakh."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, List, Any

# Unicode Hangul tables
CHOSEONG_LIST = [
    "ㄱ", "ㄲ", "ㄴ", "ㄷ", "ㄸ", "ㄹ", "ㅁ", "ㅂ", "ㅃ", "ㅅ",
    "ㅆ", "ㅇ", "ㅈ", "ㅉ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ",
]

JUNGSEONG_LIST = [
    "ㅏ", "ㅐ", "ㅑ", "ㅒ", "ㅓ", "ㅔ", "ㅕ", "ㅖ", "ㅗ", "ㅘ",
    "ㅙ", "ㅚ", "ㅛ", "ㅜ", "ㅝ", "ㅞ", "ㅟ", "ㅠ", "ㅡ", "ㅢ", "ㅣ",
]

JONGSEONG_LIST = [
    "", "ㄱ", "ㄲ", "ㄳ", "ㄴ", "ㄵ", "ㄶ", "ㄷ", "ㄹ", "ㄺ",
    "ㄻ", "ㄼ", "ㄽ", "ㄾ", "ㄿ", "ㅀ", "ㅁ", "ㅂ", "ㅄ", "ㅅ",
    "ㅆ", "ㅇ", "ㅈ", "ㅊ", "ㅋ", "ㅌ", "ㅍ", "ㅎ",
]

# Compound jongseong decomposition so users don't have to draw 11 rare double-batchims manually
COMPOUND_JONGSEONG = {
    "ㄳ": ("ㄱ", "ㅅ"),
    "ㄵ": ("ㄴ", "ㅈ"),
    "ㄶ": ("ㄴ", "ㅎ"),
    "ㄺ": ("ㄹ", "ㄱ"),
    "ㄻ": ("ㄹ", "ㅁ"),
    "ㄼ": ("ㄹ", "ㅂ"),
    "ㄽ": ("ㄹ", "ㅅ"),
    "ㄾ": ("ㄹ", "ㅌ"),
    "ㄿ": ("ㄹ", "ㅍ"),
    "ㅀ": ("ㄹ", "ㅎ"),
    "ㅄ": ("ㅂ", "ㅅ"),
}

# Hangul vowel layout classification
RIGHT_VOWELS = {"ㅏ", "ㅐ", "ㅑ", "ㅒ", "ㅓ", "ㅔ", "ㅕ", "ㅖ", "ㅣ"}
BOTTOM_VOWELS = {"ㅗ", "ㅛ", "ㅜ", "ㅠ", "ㅡ"}
MIXED_VOWELS = {"ㅘ", "ㅙ", "ㅚ", "ㅝ", "ㅞ", "ㅟ", "ㅢ"}

KO_CORE_SYLLABLES = list("가나다라마바사아자차카타파하한글과제문답번호이름날짜작성내용")
KO_RECOMMENDED_SYLLABLES = list("국영수학습풀기서술형정오렸겠습니다합력았었음를은는에서의으로")

EN_LOWER = list("abcdefghijklmnopqrstuvwxyz")
EN_UPPER = list("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
EN_DIGITS = list("0123456789")
EN_PUNCT = list(".,?!'\"()-:")

# Kazakh Cyrillic 42 letters (lower & upper)
KK_LOWER = list("аәбвгғдеёжзийкқлмнңоөпрстуұүфхһцчшщъыіьэюя")
KK_UPPER = list("АӘБВГҒДЕЁЖЗИЙКҚЛМНҢОӨПРСТУҰҮФХҺЦЧШЩЪЫІЬЭЮЯ")


@dataclass(frozen=True)
class LanguageSpec:
    code: str
    name: str
    core_groups: Dict[str, List[str]]
    recommended_groups: Dict[str, List[str]]

    @property
    def core_chars(self) -> List[str]:
        seen = set()
        result = []
        for chars in self.core_groups.values():
            for ch in chars:
                if ch not in seen:
                    seen.add(ch)
                    result.append(ch)
        return result

    @property
    def recommended_chars(self) -> List[str]:
        core_set = set(self.core_chars)
        seen = set()
        result = []
        for chars in self.recommended_groups.values():
            for ch in chars:
                if ch not in core_set and ch not in seen:
                    seen.add(ch)
                    result.append(ch)
        return result


LANGUAGE_SPECS: Dict[str, LanguageSpec] = {
    "ko": LanguageSpec(
        code="ko",
        name="한국어 (Korean)",
        core_groups={
            "초성 (19자)": CHOSEONG_LIST,
            "중성 (21자)": JUNGSEONG_LIST,
            "필수 대표 음절 (30자)": KO_CORE_SYLLABLES,
        },
        recommended_groups={
            "권장 음절 (28자)": KO_RECOMMENDED_SYLLABLES,
        },
    ),
    "en": LanguageSpec(
        code="en",
        name="English",
        core_groups={
            "소문자 (a-z)": EN_LOWER,
            "대문자 (A-Z)": EN_UPPER,
            "숫자 (0-9)": EN_DIGITS,
            "기본 기호": EN_PUNCT,
        },
        recommended_groups={},
    ),
    "kk": LanguageSpec(
        code="kk",
        name="Қазақша (Kazakh Cyrillic)",
        core_groups={
            "카자흐어 소문자 (42자)": KK_LOWER,
            "카자흐어 대문자 (42자)": KK_UPPER,
        },
        recommended_groups={},
    ),
}


def get_charset_catalog() -> Dict[str, Any]:
    """Return all language character sets grouped for the frontend."""
    catalog: Dict[str, Any] = {}
    for code, spec in LANGUAGE_SPECS.items():
        catalog[code] = {
            "code": spec.code,
            "name": spec.name,
            "core_groups": spec.core_groups,
            "recommended_groups": spec.recommended_groups,
            "core_total": len(spec.core_chars),
            "recommended_total": len(spec.recommended_chars),
        }
    return catalog


def evaluate_language_sufficiency(code: str, sample_counts: Dict[str, int]) -> Dict[str, Any]:
    """Evaluate whether enough handwriting samples have been collected for a language."""
    spec = LANGUAGE_SPECS[code]
    core = spec.core_chars
    rec = spec.recommended_chars

    collected_core = [ch for ch in core if sample_counts.get(ch, 0) >= 1]
    multi_core = [ch for ch in core if sample_counts.get(ch, 0) >= 2]
    missing_core = [ch for ch in core if sample_counts.get(ch, 0) < 1]

    collected_rec = [ch for ch in rec if sample_counts.get(ch, 0) >= 1]
    missing_rec = [ch for ch in rec if sample_counts.get(ch, 0) < 1]

    core_total = len(core)
    core_count = len(collected_core)
    core_pct = round((core_count / core_total) * 100, 1) if core_total else 100.0
    multi_pct = round((len(multi_core) / core_total) * 100, 1) if core_total else 100.0

    rec_total = len(rec)
    rec_count = len(collected_rec)
    rec_pct = round((rec_count / rec_total) * 100, 1) if rec_total else 100.0

    if core_count == 0:
        status = "empty"
        status_label = "미수집"
        guidance = f"{spec.name} 필기체가 아직 없습니다. 필수 글자를 입력해 주세요."
    elif core_pct < 60.0:
        status = "insufficient"
        status_label = "자료 부족"
        needed_for_min = max(1, int(core_total * 0.6 + 0.999) - core_count)
        guidance = (
            f"필수 글자 {core_count}/{core_total}자({core_pct}%) 수집됨. "
            f"최소 작성을 위해 {needed_for_min}자 이상 더 필요합니다."
        )
    elif core_pct < 100.0:
        status = "minimal"
        status_label = "최소 가능 (보완 권장)"
        guidance = (
            f"기본 작성은 가능하지만, 누락된 필수 글자 {len(missing_core)}자를 추가하면 "
            "어색한 대체 글자 없이 자연스럽게 출력됩니다."
        )
    elif multi_pct < 40.0 or (rec_total > 0 and rec_pct < 50.0):
        status = "sufficient"
        status_label = "충분함"
        guidance = (
            f"필수 글자 {core_total}자를 모두 수집했습니다! 과제 작성에 충분합니다. "
            "(같은 글자를 2회 이상 입력하면 매번 조금씩 다른 손글씨 느낌이 살아납니다.)"
        )
    else:
        status = "optimal"
        status_label = "최적화 완료"
        guidance = f"{spec.name} 필기체 데이터가 매우 풍부합니다. 높은 자연스러움으로 과제를 작성할 수 있습니다."

    return {
        "code": code,
        "name": spec.name,
        "core_total": core_total,
        "core_collected": core_count,
        "core_pct": core_pct,
        "multi_sample_count": len(multi_core),
        "multi_sample_pct": multi_pct,
        "recommended_total": rec_total,
        "recommended_collected": rec_count,
        "recommended_pct": rec_pct,
        "status": status,
        "status_label": status_label,
        "can_generate": core_pct >= 60.0,
        "missing_core": missing_core,
        "missing_recommended": missing_rec,
        "guidance": guidance,
    }


def evaluate_profile_sufficiency(sample_counts: Dict[str, int]) -> Dict[str, Any]:
    """Evaluate sufficiency across Korean, English, and Kazakh."""
    languages = {
        code: evaluate_language_sufficiency(code, sample_counts)
        for code in LANGUAGE_SPECS
    }
    ready_langs = [code for code, info in languages.items() if info["can_generate"]]
    sufficient_langs = [
        code for code, info in languages.items() if info["status"] in ("sufficient", "optimal")
    ]
    total_samples = sum(sample_counts.values())

    if len(sufficient_langs) == len(LANGUAGE_SPECS):
        overall_status = "optimal"
        overall_label = "3개 언어 모두 충분함"
        overall_guidance = "한국어, 영어, 카자흐어 필기체가 모두 충분히 수집되었습니다!"
    elif len(ready_langs) > 0:
        overall_status = "partial"
        overall_label = f"{len(ready_langs)}/3 언어 작성 가능"
        ready_names = ", ".join(languages[c]["name"] for c in ready_langs)
        overall_guidance = f"현재 {ready_names} 작성 가능. 나머지 언어도 필수 글자 60% 이상을 채워주세요."
    else:
        overall_status = "insufficient"
        overall_label = "필기체 수집 필요"
        overall_guidance = "아직 작성 가능한 언어가 없습니다. 최소 1개 언어의 필수 글자 60% 이상을 수집해 주세요."

    return {
        "total_samples": total_samples,
        "unique_chars": len([k for k, v in sample_counts.items() if v > 0]),
        "overall_status": overall_status,
        "overall_label": overall_label,
        "overall_guidance": overall_guidance,
        "ready_languages": ready_langs,
        "languages": languages,
    }
