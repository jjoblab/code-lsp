package jo.codeide.lsp.java.codeactions

import jo.codeide.lsp.java.diagnostics.Diagnostic

/**
 * Le correcteur « Ajouter les paramètres manquants » (complément de
 * catalogue — ADR 0032, reste consigné du PV V-D3 : « ajout/
 * réordonnancement de paramètres ») : le miroir moteur du quickfix
 * « Change Signature » de la référence — un appel qui passe PLUS
 * d'arguments que la signature n'en prend ÉTEND la signature, les
 * AUTRES appelants recevant la valeur PAR DÉFAUT du type ajouté
 * (`0`/`false`/`null` — miroir du préremplissage du dialogue Change
 * Signature de la référence).
 *
 * Découvertes figées (sonde du 01/11 sur le jar ecj 3.40.0, R5 —
 * jamais de mémoire ; structure CONFIRMÉE par instrumentation du
 * correcteur au banc) :
 *  - un appel MÉTHODE fautif (`calcul(3, "x", 4L)` sur `calcul(int)`)
 *    émet **ParameterMismatch (67108979)** avec QUATRE arguments
 *    `[déclarant, sélecteur, typesExistantsJOINTS,
 *    typesArgumentsJOINTS]` — les deux listes de types sont des chaînes
 *    JOINTES par « , » (miroir des jetons du message : « The method
 *    {1}({2}) in the type {0} is not applicable for the arguments
 *    ({3}) ») ; la liste existante est VIDE sans paramètre ;
 *  - un `new X(…)` fautif (`new Main(1, "y")` sur `Main(int)`) émet
 *    **UndefinedConstructor (134217858)** (« The constructor Main(int,
 *    String) is undefined » — il n'existe PAS de variante « not
 *    applicable » pour les constructeurs, mesuré) avec arguments
 *    `[déclarant, typesArgumentsJOINTS]`.
 *
 * La LISTE est TEXTE pur (arithmétique sur les arguments structurés du
 * diagnostic — aucune résolution) ; les gardes multi-fichiers
 * (surcharge, varargs, hiérarchie, référence de méthode, type binaire)
 * et les ÉDITIONS vivent au RESOLVE ([MoteurJava.resoudreActionProjet],
 * ADR 0027 (f) : rien d'eager).
 *
 * **Refus honnêtes à la liste (R1)** :
 *  - l'appel ne passe PAS d'arguments excédentaires (pur mismatch de
 *    types : changer la signature ne relève pas de l'ajout) ;
 *  - un argument excédentaire est le littéral `null` (type inconnu —
 *    le paramètre ajouté ne serait pas typable honnêtement).
 */
internal object FixerAdditionParameters {

    /** La clé du générateur différé (resolve multi-fichiers). */
    internal const val KEY_ADD_PARAMETERS: String = "quickfix.ajouterParametres"

    /** L'ID ecj de ParameterMismatch (mesuré — sonde 01/11). */
    private const val ID_PARAMETER_MISMATCH: Long = 67108979L

    /** L'ID ecj d'UndefinedConstructor (mesuré — sonde 01/11). */
    private const val ID_UNDEFINED_CONSTRUCTOR: Long = 134217858L

    /**
     * L'action « Ajouter les paramètres manquants » d'un diagnostic
     * PARAMETRES_INAPPLICABLES (l'appel fautif).
     *
     * @param diagnostic le diagnostic ParameterMismatch/UndefinedConstructor
     *   RÉEL du moteur (la plage couvre le sélecteur de l'envoi pour une
     *   méthode, l'allocation ENTIÈRE pour un constructeur — mesuré).
     * @return l'action différée (clé + offset du site), ou null (aucun
     *   argument excédentaire, ou type illisible).
     */
    internal fun action(diagnostic: Diagnostic): ActionCode? {
        return when (diagnostic.code?.removePrefix("ecj:")?.toLongOrNull()) {
            ID_PARAMETER_MISMATCH -> actionMethod(diagnostic)
            ID_UNDEFINED_CONSTRUCTOR -> actionConstructor(diagnostic)
            else -> null
        }
    }

    /** Le cas MÉTHODE : args [déclarant, sélecteur, existantsJOINTS, argumentsJOINTS] (mesuré). */
    private fun actionMethod(diagnostic: Diagnostic): ActionCode? {
        val arguments = diagnostic.arguments
        if (arguments.size < 4) return null
        val selector = arguments[1]
        if (selector.isEmpty() || !selector[0].isJavaIdentifierStart()) return null
        val arityExisting = split(arguments[2]).size
        val typesArguments = split(arguments[3])
        val excédent = typesArguments.size - arityExisting
        if (excédent <= 0) return null // pur mismatch de types : pas un ajout
        if (typesArguments.drop(arityExisting).any { it.isEmpty() || it == "null" }) return null
        return differee(diagnostic, titleMethod(selector, excédent))
    }

    /** Le cas CONSTRUCTEUR : args [déclarant, argumentsJOINTS] (mesuré — arité existante inconnue à la liste). */
    private fun actionConstructor(diagnostic: Diagnostic): ActionCode? {
        val arguments = diagnostic.arguments
        if (arguments.size < 2) return null
        val nameType = arguments[0].substringAfterLast('.')
        if (nameType.isEmpty()) return null
        if (split(arguments[1]).isEmpty()) return null
        return differee(diagnostic, "Étendre le constructeur « $nameType »")
    }

    /** L'action différée commune (clé + offset du site fautif). */
    private fun differee(diagnostic: Diagnostic, title: String): ActionCode =
        ActionCode(
            kind = "quickfix",
            title = title,
            commande = ModCommande.Differee(KEY_ADD_PARAMETERS, listOf(diagnostic.range.startOffset.toString())),
            diagnostic = diagnostic,
        )

    /** Le titre pluriel correct (« paramètre manquant » / « N paramètres manquants »). */
    private fun titleMethod(selector: String, excédent: Int): String =
        if (excédent == 1) {
            "Ajouter le paramètre manquant à « $selector »"
        } else {
            "Ajouter les $excédent paramètres manquants à « $selector »"
        }

    /**
     * Le découpage profondeur-aware d'une chaîne JOINTE de types (miroir
     * de [CorrecteurCreationMethode.decouperTypesParametres] — les
     * virgules INTERNES aux génériques ne comptent pas).
     */
    private fun split(jointe: String): List<String> {
        val types = ArrayList<String>()
        val buffer = StringBuilder()
        var depth = 0
        for (c in jointe) {
            when {
                c == '<' -> {
                    depth++
                    buffer.append(c)
                }
                c == '>' -> {
                    depth--
                    buffer.append(c)
                }
                c == ',' && depth == 0 -> {
                    types.add(buffer.toString().trim())
                    buffer.setLength(0)
                }
                else -> buffer.append(c)
            }
        }
        val last = buffer.toString().trim()
        if (last.isNotEmpty()) types.add(last)
        return types
    }
}
