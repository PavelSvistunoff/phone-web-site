package ua.phonewebsite

object SiteHtml {
    const val COUNTER = "<!--site-view-count-->"

    fun css(draft: Draft): String {
        val style = draft.styles[draft.design]
        val accent = style?.accent?.takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) } ?: draft.design.accent
        val font = style?.font?.takeIf { it in listOf("system-ui", "Georgia", "monospace") } ?: draft.design.font
        val layout = when (draft.design) {
            Design.Minimal -> "main{max-width:44rem}h1{font-weight:650}"
            Design.Card -> "main{max-width:38rem;text-align:center;background:#fff;border-radius:2rem;padding:2rem}body{background:#f7efe3}"
            Design.Portfolio -> "main{max-width:70rem}.gallery{grid-template-columns:repeat(3,1fr)}h1{border-bottom:.2rem solid var(--accent)}"
            Design.Event -> "main{max-width:54rem}h1{background:var(--accent);color:white;padding:1.5rem;border-radius:.75rem}"
        }
        return """
            :root{--accent:$accent;font-family:$font;color:#18211d}
            body{margin:0;padding:1.25rem;line-height:1.6;background:#fcfcfa}
            main,nav,footer{margin:1rem auto;box-sizing:border-box}
            nav,footer{max-width:70rem}
            nav{display:flex;flex-wrap:wrap;gap:1rem}
            a{color:var(--accent)}img{max-width:100%;height:auto;border-radius:.6rem}
            .gallery{display:grid;grid-template-columns:repeat(2,1fr);gap:.6rem}
            .button{display:inline-block;padding:.6rem 1rem;border:1px solid currentColor;border-radius:.6rem}
            $layout
            @media(max-width:36rem){.gallery{grid-template-columns:repeat(2,1fr)}}
        """.trimIndent()
    }

    fun render(draft: Draft, page: Page, assets: String, preview: Boolean = false): String = buildString {
        append("<!doctype html><html lang=\"uk\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        append("<title>${escape(page.title)}</title>")
        if (preview) append("<style>${css(draft)}</style>")
        else append("<link rel=\"stylesheet\" href=\"${assets}site.css\">")
        append("<nav>")
        draft.pages.forEach { append("<a href=\"/${escape(it.slug)}\">${escape(it.title)}</a>") }
        append("</nav><main>")
        page.blocks.forEach { block ->
            val text = escape(block.text)
            when (block.kind) {
                Kind.Heading -> append("<h1>$text</h1>")
                Kind.Text -> append("<p>${formatted(text)}</p>")
                Kind.Link -> {
                    val href = block.url.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    if (href == null) append("<p>$text</p>")
                    else append("<a class=\"button\" href=\"${escape(href)}\">$text</a>")
                }
                Kind.Contacts -> append("<ul>${block.text.lineSequence().filter(String::isNotBlank).joinToString("") { "<li>${escape(it)}</li>" }}</ul>")
                Kind.Photo, Kind.Gallery -> {
                    append(if (block.kind == Kind.Gallery) "<div class=\"gallery\">" else "<div>")
                    block.images.filter(::isMediaName).forEach { append("<img src=\"${assets}${escape(it)}\" alt=\"$text\">") }
                    append("</div>")
                }
            }
        }
        append("</main>")
        if (draft.counter && !preview) append("<footer>Перегляди сторінок: $COUNTER</footer>")
        append("</html>")
    }

    private fun formatted(text: String): String = Regex("\\*\\*([^*\\n]+)\\*\\*|\\*([^*\\n]+)\\*")
        .replace(text) { match ->
            val strong = match.groups[1]?.value
            if (strong != null) "<strong>$strong</strong>" else "<em>${match.groupValues[2]}</em>"
        }.replace("\n", "<br>")

    private fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
}
