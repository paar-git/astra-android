package com.paar.astra.road

/**
 * Recognizes a spoken or typed request to check the road, so it goes to the road check (which may
 * use one fresh location) instead of the chat. The whole sentence has to be that request: "remind
 * me to check the road tomorrow" is not one, because a match reads his location.
 */
object RoadPhrase {
    private const val VOID = """(?:(?:hey|ok|okay|היי|הי)[ ,]+)?(?:(?:void|וויד)[ ,]+)?"""
    private const val PLEASE = """(?:(?:please|can you|could you|אתה יכול|תוכל|בבקשה)[ ,]+)?"""
    private const val POLICE = """police|cops|police reports|speed cameras?"""
    private const val OTHER = """hazards?|accidents?|crash(?:es)?|closures?|road closures?|road reports?|reports"""
    private const val POLICE_HE = """משטרה|שוטרים|ניידת|ניידות|מצלמות|מצלמה"""
    private const val OTHER_HE = """תאונה|תאונות|מפגע|מפגעים|חסימה|חסימות|דיווחים"""
    private const val WHERE = """ahead|ahead of me|on the road|on (?:the|my) way|on (?:the|my) route|near me|nearby"""
    private const val WHERE_HE = """בדרך|בדרך שלי|בכביש|לפניי|לפני|בהמשך|בהמשך הדרך|באזור|קדימה"""

    private val asks = listOf(
        """$VOID$PLEASE(?:check|scan) (?:the |my )?(?:road|route)(?: (?:$WHERE))?(?: (?:please|for me|now))?""",
        """${VOID}road check""",
        """$VOID(?:(?:is|are) there )?(?:any )?(?:$POLICE|$OTHER)(?: reports?)? (?:$WHERE)""",
        """$VOID$PLEASE(?:תבדוק|בדוק|לבדוק)(?: לי)?(?: את)? (?:הדרך|הכביש|המסלול)(?: (?:$WHERE_HE))?(?: (?:בבקשה|עכשיו))?""",
        """${VOID}בדיקת (?:דרך|כביש)""",
        """$VOID(?:האם )?(?:יש )?(?:$POLICE_HE|$OTHER_HE)(?: (?:$WHERE_HE))""",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }
    private val police = Regex("""\b(?:$POLICE)\b|$POLICE_HE""", RegexOption.IGNORE_CASE)

    /** What to ask the server, or null when this is ordinary conversation. */
    fun parse(text: String): RoadCheckRequest? {
        val clean = text.trim().trimEnd('.', '?', '!', ' ').replace(Regex("\\s+"), " ")
        if (clean.length > 80 || asks.none { it.matches(clean) }) return null
        return RoadCheckRequest(
            lang = if (clean.any { it in '\u05D0'..'\u05EA' }) "he" else "en",
            focus = if (police.containsMatchIn(clean)) "police" else "all",
        )
    }
}
