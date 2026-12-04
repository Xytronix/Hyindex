// Copyright 2026 Xytronix
// SPDX-License-Identifier: Apache-2.0
package com.hyindex.knowledge.core.source

object JavaDocSource {

    fun htmlToText(html: String): String {
        val noScript = html.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        val noTags = noScript.replace(Regex("(?s)<[^>]+>"), " ")
        val decoded = noTags
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        return decoded.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n\\s*\\n+"), "\n").trim()
    }
}
