package com.paar.astra.tools

import java.net.URLEncoder

/** Pure URL building for the `web_search` fallback (no search app on the device). */
object WebSearchUrls {
    const val METHOD_SEARCH_INTENT = "web_search_intent"
    const val METHOD_BROWSER = "browser"

    /** `https://www.google.com/search?q=<query>`, UTF-8 form-encoded (Hebrew and `&`/`#` safe). */
    fun google(query: String): String = "https://www.google.com/search?q=" + URLEncoder.encode(query, "UTF-8")
}
