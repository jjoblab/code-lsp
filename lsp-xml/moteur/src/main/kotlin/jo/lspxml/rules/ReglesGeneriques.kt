package jo.lspxml.rules

import jo.lspxml.api.CodesDiagnosticsXml
import jo.lspxml.api.DiagnosticXml
import jo.lspxml.api.SeverityXml
import jo.lspxml.parse.DocumentXml
import jo.lspxml.parse.XmlElement

/**
 * Règles GÉNÉRIQUES (tout genre de document, XE1 §4.4) — syntaxe XML
 * que le GENRE ne conditionne pas : attribut dupliqué, esperluette non
 * échappée (valeurs d'attribut + texte).
 */
internal object ReglesGeneriques {
    /**
     * `xml.attributDuplique` : le même nom d'attribut porté deux fois
     * par un même élément (XML interdit, aapt rejette) — marqueur sur
     * le nom du SECOND porteur (et suivants).
     */
    internal fun regleAttributeDuplicated(
        element: XmlElement,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val vus = mutableSetOf<String>()
        for (attribute in element.attributes) {
            if (!vus.add(attribute.name)) {
                diagnostics.add(
                    DiagnosticXml(
                        code = CodesDiagnosticsXml.ATTRIBUTE_DUPLICATED,
                        severity = SeverityXml.ERROR,
                        message = "attribut « ${attribute.name} » déjà posé sur « ${element.name} »",
                        start = attribute.rangeName.start,
                        end = attribute.rangeName.end,
                    ),
                )
            }
        }
    }

    /**
     * `xml.entiteInvalide` (valeurs d'attribut) : esperluette non
     * échappée dans une valeur — la même FORME légale que le parseur
     * ([jo.lspxml.parse.longueurEntiteLegale]), le registre exact
     * appartient à aapt.
     */
    internal fun regleEntitiesValues(
        element: XmlElement,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        for (attribute in element.attributes) {
            sonderValueAttribute(attribute, diagnostics)
        }
    }

    /** Sonne la valeur d'UN attribut (esperluettes non échappées). */
    private fun sonderValueAttribute(
        attribute: jo.lspxml.parse.XmlAttribute,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        val brute = attribute.valueBrute ?: return
        val range = attribute.rangeValue ?: return
        for (cursor in brute.indices) {
            val illegal = brute[cursor] == '&' && lengthEntity(brute, cursor) == 0
            if (illegal) {
                diagnostics.add(
                    DiagnosticXml(
                        code = CodesDiagnosticsXml.ENTITY_INVALID,
                        severity = SeverityXml.ERROR,
                        message = "esperluette non échappée dans la valeur de « ${attribute.name} »",
                        start = range.start + cursor,
                        end = range.start + cursor + 1,
                    ),
                )
            }
        }
    }

    /**
     * `xml.entiteInvalide` (texte) : les esperluettes non échappées des
     * sections textuelles — plages NOTÉES PAR LE PARSEUR (zéro re-scan,
     * le DOM porte déjà le verdict).
     */
    internal fun regleEntitiesText(
        document: DocumentXml,
        diagnostics: MutableList<DiagnosticXml>,
    ) {
        for (section in document.sectionsText) {
            for (esperluette in section.esperluettes) {
                diagnostics.add(
                    DiagnosticXml(
                        code = CodesDiagnosticsXml.ENTITY_INVALID,
                        severity = SeverityXml.ERROR,
                        message = "esperluette non échappée (écrire « &amp; »)",
                        start = esperluette.start,
                        end = esperluette.end,
                    ),
                )
            }
        }
    }

    /** Esperluette à [curseur] : entité LÉGALE ? (forme seule, X4). */
    private fun lengthEntity(
        brute: String,
        cursor: Int,
    ): Int = jo.lspxml.parse.lengthEntityLegale(brute, cursor)
}
