package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.parse.XmlElement

/**
 * Règles de VALUES (XE1 §4.4, genre `res/values*`) — les entrées
 * nommées : `name` exigé, `name` unique par type dans le fichier.
 */
internal object ReglesValues {
    /**
     * Balises d'ENTRÉES de `res/values` exigeant un `name` (toutes les
     * ressources simples ; `item` n'est jamais de premier niveau et
     * vit sous style/plurals — exclu, conservatoire).
     */
    private val ENTRIES_NOMMEES: Set<String> =
        setOf(
            "string", "plurals", "color", "dimen", "style", "integer",
            "bool", "array", "string-array", "integer-array",
            "drawable", "mipmap", "font", "attr", "declare-styleable",
        )

    /**
     * `xml.entreeSansNom` : entrée de premier niveau de `res/values`
     * (enfant de `<resources>`) sans attribut `name`.
     */
    internal fun regleEntryWithoutName(
        element: XmlElement,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val exigee =
            element.parent?.name == "resources" &&
                element.name in ENTRIES_NOMMEES &&
                element.attribute("name") == null
        if (exigee) {
            diagnostics.add(
                DiagnosticXml(
                    code = CodesDiagnosticsXml.ENTRY_WITHOUT_NAME,
                    severity = SeverityXml.ERROR,
                    message = "entrée « ${element.name} » sans attribut name (ressource innommable)",
                    start = element.rangeName.start,
                    end = element.rangeName.end,
                ),
            )
        }
    }

    /**
     * `xml.nomDuplique` : deux entrées de PREMIER niveau du même TYPE
     * (balise) portant le même `name` dans le même fichier — la clé est
     * (balise, name) : `string/x` et `color/x` sont deux ressources
     * DISTINCTES pour aapt (conservatoire, jamais de faux positif).
     * Marqueur sur le nom de la SECONDE entrée.
     */
    internal fun regleNamesDupliques(
        contexts: List<Context>,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val vus = mutableMapOf<Pair<String, String>, XmlElement>()
        for (context in contexts) {
            val element = context.element
            val name = context.nameEntry
            if (element.parent?.name == "resources" && name != null) {
                val key = element.name to name
                if (vus.containsKey(key)) {
                    diagnostics.add(
                        DiagnosticXml(
                            code = CodesDiagnosticsXml.NAME_DUPLICATED,
                            severity = SeverityXml.ERROR,
                            message = "« ${element.name} » nommé « $name » déjà déclaré dans ce fichier",
                            start = element.rangeName.start,
                            end = element.rangeName.end,
                        ),
                    )
                } else {
                    vus[key] = element
                }
            }
        }
    }
}
