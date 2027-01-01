package io.github.nomadcxx.duck

/** What a release name says about the item, for people to read. */
data class ReleaseName(val title: String, val detail: String, val quality: String) {
    companion object {
        private val episode = Regex("""(?i)^(.+?)[ ._\-]+(S\d{1,3}(?:[ ._-]?E\d{1,4})*)(?![a-z0-9])""")
        private val daily = Regex("""^(.+?)[ ._\-]+((?:19|20)\d\d[ ._-]\d\d[ ._-]\d\d)(?!\d)""")
        private val movie = Regex("""^(.+)[ ._(\[\-]+((?:19|20)\d\d)(?=$|[ ._)\]\-])""")
        private val resolution = Regex("""(?i)(?<![a-z0-9])(2160p|1080p|720p|576p|480p)(?![a-z0-9])""")

        fun parse(raw: String): ReleaseName {
            val name = raw.trim().replace(Regex("""(?i)\.nzb$"""), "")
            val quality = resolution.find(name)?.value?.lowercase().orEmpty()
            episode.find(name)?.let {
                return ReleaseName(clean(it.groupValues[1]), it.groupValues[2].uppercase().replace(Regex("[ ._-]"), ""), quality)
            }
            daily.find(name)?.let {
                return ReleaseName(clean(it.groupValues[1]), it.groupValues[2].replace(Regex("[ ._]"), "-"), quality)
            }
            // A year inside the title ("2049") must not win, so look only before the quality.
            val head = resolution.find(name)?.let { name.substring(0, it.range.first) } ?: name
            movie.find(head)?.let { return ReleaseName(clean(it.groupValues[1]), it.groupValues[2], quality) }
            return ReleaseName(clean(head).ifEmpty { clean(name) }.ifEmpty { raw }, "", quality)
        }

        private fun clean(s: String) =
            (if (' ' in s.trim()) s else s.replace('.', ' ')).replace('_', ' ').replace(Regex("""\s+"""), " ").trim(' ', '-', '(', '[', '·')
    }
}

/** Splits "name{{password}}.nzb" into its name and password. */
fun splitPassword(file: String): Pair<String, String> {
    val plain = file.replace(Regex("\\.(nzb|torrent)$", RegexOption.IGNORE_CASE), "")
    val m = Regex("(.*?)\\{\\{(.+)\\}\\}").matchEntire(plain) ?: return plain to ""
    return m.groupValues[1].trim() to m.groupValues[2]
}
