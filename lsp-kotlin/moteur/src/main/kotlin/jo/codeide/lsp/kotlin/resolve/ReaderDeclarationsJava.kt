// CodeIDE — lecteur conservateur de DÉCLARATIONS Java (module :kotlin, étage
// 2 vague 2a — socle de résolution). Code NEUF jjoblab (clean-room — contrat :
// fiche 022 du cahier : « les racines sources nourrissent le scan projet
// (Kotlin ET Java — le volet Java couvre les POJO) » ; le lecteur Java
// maison de l'ancien dépôt vit en zone NOYAU, lecture interdite R9.1 —
// celui-ci est écrit neuf, borné au besoin des preuves).
package jo.codeide.lsp.kotlin.resolve

/**
 * Lecteur CONSERVATEUR de déclarations Java pour le modèle du projet : il
 * extrait d'une source Java les classes (avec leur clause `extends`/
 * `implements` de NIVEAU CLASSE), leurs méthodes, leurs champs et les
 * PROPRIÉTÉS SYNTHÉTIQUES des accesseurs (ADR 0219 : `getTitre()` rend la
 * propriété `titre` accessible depuis Kotlin).
 *
 * ## Bornes assumées (sous-rapport D3, jamais faux)
 *
 * - les ANNOTATIONS et les génériques sont sautés balancés : la contrainte
 *   d'un paramètre de type (`class B<T extends Comparable<T>>`) n'est PAS
 *   un héritage — seule la clause de NIVEAU CLASSE compte (fiche 022) ;
 * - les énumérations et records Java portent un supertype IMPLICITE
 *   (`Enum`/`Record`) : leurs membres implicites ne sont jamais prouvables
 *   absents — le type entre au modèle NON absence-fiable ;
 * - les membres de CORPS de méthode ne sont jamais collectés (suivi de
 *   profondeur d'accolades) ;
 * - tout token inattendu est IGNORÉ : le lecteur avance, jamais ne lève —
 *   une source hostile rend une contribution VIDE ou partielle, honnête.
 */
internal object ReaderDeclarationsJava {

    /** Les modificateurs Java sautés avant un membre ou un type. */
    private val MODIFIERS: Set<String> = setOf(
        "public", "private", "protected", "static", "final", "abstract",
        "synchronized", "native", "transient", "volatile", "strictfp",
        "default", "sealed",
    )

    /** Les mots-clés d'ouverture d'une déclaration de type. */
    private val WORDS_KEY_TYPE: Set<String> = setOf("class", "interface", "enum", "record")

    /**
     * Lit la contribution d'une source Java.
     *
     * @param texte le contenu complet du fichier `.java` ;
     * @param uri l'identifiant du fichier ;
     * @return la contribution (package, types) — vide si rien de lisible ;
     * JAMAIS d'exception.
     */
    internal fun lire(text: String, uri: String): ContributionFile {
        val tokens = jetonner(nettoyer(text))
        val cursor = Cursor(tokens)

        // Le package du fichier (avant la première déclaration de type).
        var pkg = ""
        while (cursor.aUnFollowing()) {
            val token = cursor.current()
            if (token == "package") {
                cursor.avancer()
                val name = StringBuilder()
                while (cursor.aUnFollowing() && cursor.current() != ";") {
                    name.append(cursor.current())
                    cursor.avancer()
                }
                pkg = name.toString()
                continue
            }
            if (token == "@" && cursor.suitWordKeyType()) {
                // @interface (annotation) : lu comme un type ci-dessous.
                break
            }
            if (token in WORDS_KEY_TYPE) break
            cursor.avancer()
        }

        val types = mutableListOf<TypeProject>()
        lireBody(cursor, pkg, emptyList(), uri, types)
        return ContributionFile(uri, pkg, types, emptyList(), emptyList())
    }

    /**
     * Lit le corps d'un contexte (fichier ou classe) jusqu'à sa fermeture :
     * types déclarés (récursifs) et membres solitaires consommés.
     *
     * @param curseur les jetons ;
     * @param paquet le package du fichier ;
     * @param chemin les noms des types englobants (vide au fichier) ;
     * @param uri l'identifiant du fichier ;
     * @param types l'accumulateur des types lus.
     */
    private fun lireBody(
        cursor: Cursor,
        pkg: String,
        path: List<String>,
        uri: String,
        types: MutableList<TypeProject>,
    ) {
        while (cursor.aUnFollowing()) {
            val token = cursor.current()
            when {
                token == "}" && path.isNotEmpty() -> return

                token == ";" || token == "," || token == "." -> cursor.avancer()

                token == "{" -> cursor.sauterBalances("{", "}") // bloc statique ou d'instance

                token == "@" -> {
                    if (cursor.suitWordKeyType()) {
                        lireType(cursor, pkg, path, uri, types)?.let(types::add)
                    } else {
                        cursor.avancer()
                        cursor.sauterAnnotations()
                    }
                }

                token in WORDS_KEY_TYPE -> lireType(cursor, pkg, path, uri, types)?.let(types::add)

                else -> lireMember(cursor, members = null, nameClass = "")
            }
        }
    }

    /**
     * Lit une déclaration de type Java : nom, clause `extends`/`implements`
     * de NIVEAU CLASSE, puis son corps (récursif — les types imbriqués
     * entrent au modèle sur leur nom simple).
     *
     * @return le type lu ; `null` si la déclaration est illisible (le
     * curseur a alors avancé au mieux — tolérant).
     */
    private fun lireType(
        cursor: Cursor,
        pkg: String,
        path: List<String>,
        uri: String,
        types: MutableList<TypeProject>,
    ): TypeProject? {
        val kindEcrit = cursor.current()
        cursor.avancer()
        if (!cursor.aUnFollowing() || !isIdentifiant(cursor.current())) return null
        val name = cursor.current()
        cursor.avancer()

        // Génériques de la déclaration SAUTÉS balancés : la contrainte d'un
        // paramètre de type n'est PAS un héritage (fiche 022).
        cursor.sauterGeneriques()

        val supertypes = lireClauseSupertypes(cursor, kindEcrit)

        // Les énumérations et records Java portent des membres IMPLICITS
        // (values/valueOf/name/ordinal, accesseurs de composants) : le
        // supertype marqueur rend le type non absence-fiable (jamais faux).
        if (kindEcrit == "enum") supertypes.add("Enum")
        if (kindEcrit == "record") supertypes.add("Record")

        if (!cursor.aUnFollowing() || cursor.current() != "{") {
            // Source tronquée avant le corps : type déclaré, sans membres.
            return TypeProject(
                uri = uri,
                fqcn = fqcn(pkg, path, name),
                nameSimple = name,
                kind = KindTypeProject.JAVA,
                supertypesEcrits = supertypes,
                members = emptyList(),
                isData = false,
                entriesEnum = emptyList(),
            )
        }

        cursor.avancer()
        val members = mutableListOf<MemberProject>()
        lireMembersClass(cursor, pkg, path + name, uri, types, members)
        return TypeProject(
            uri = uri,
            fqcn = fqcn(pkg, path, name),
            nameSimple = name,
            kind = KindTypeProject.JAVA,
            supertypesEcrits = supertypes,
            members = members,
            isData = false,
            entriesEnum = emptyList(),
        )
    }

    /**
     * Lit la clause `extends`/`implements` de niveau classe (jusqu'à
     * l'accolade ouvrante).
     */
    private fun lireClauseSupertypes(cursor: Cursor, kindEcrit: String): MutableList<String> {
        val supertypes = mutableListOf<String>()
        while (cursor.aUnFollowing()) {
            when (cursor.current()) {
                "extends", "implements" -> {
                    val word = cursor.current()
                    cursor.avancer()
                    while (cursor.aUnFollowing()) {
                        if (isIdentifiant(cursor.current())) {
                            val nameLu = lireNameType(cursor)
                            if (nameLu != null) supertypes.add(nameLu)
                            if (word == "extends" && kindEcrit != "interface") break
                        } else if (cursor.current() == ",") {
                            cursor.avancer()
                        } else {
                            break
                        }
                    }
                }
                "permits" -> {
                    cursor.avancer()
                    while (cursor.aUnFollowing() && cursor.current() != "{") cursor.avancer()
                }
                "{" -> return supertypes
                else -> cursor.avancer()
            }
        }
        return supertypes
    }

    /**
     * Lit les membres d'un corps de classe : méthodes (avec les propriétés
     * synthétiques de leurs accesseurs), champs, types imbriqués (récursifs).
     */
    private fun lireMembersClass(
        cursor: Cursor,
        pkg: String,
        path: List<String>,
        uri: String,
        types: MutableList<TypeProject>,
        members: MutableList<MemberProject>,
    ) {
        val nameClass = path.lastOrNull().orEmpty()
        while (cursor.aUnFollowing()) {
            val token = cursor.current()
            when {
                token == "}" -> {
                    cursor.avancer()
                    return
                }

                token == ";" || token == "," || token == "." -> cursor.avancer()

                token == "{" -> cursor.sauterBalances("{", "}")

                token == "@" -> {
                    if (cursor.suitWordKeyType()) {
                        lireType(cursor, pkg, path, uri, types)?.let { type ->
                            types.add(type)
                            // L'imbriquée est AUSSI une DÉCLARATION MEMBRE du
                            // conteneur (vague 2c — fiche 029 : la voie du
                            // sélecteur `Aquarium.Bac` résout par `Bac`).
                            members.add(MemberProject(type.nameSimple, KindMemberProject.TYPE_NESTED, null))
                        }
                    } else {
                        cursor.avancer()
                        cursor.sauterAnnotations()
                    }
                }

                token in WORDS_KEY_TYPE -> lireType(cursor, pkg, path, uri, types)?.let { type ->
                    types.add(type)
                    members.add(MemberProject(type.nameSimple, KindMemberProject.TYPE_NESTED, null))
                }

                token in MODIFIERS -> cursor.avancer()

                else -> lireMember(cursor, members, nameClass)
            }
        }
    }

    /**
     * Lit un MEMBRE : méthode (accesseurs compris) ou champ — les corps de
     * méthode sont consommés balancés (leurs variables ne comptent pas).
     *
     * @param curseur les jetons ;
     * @param membres la collecte (`null` = juste consommer) ;
     * @param nomClasse le nom de la classe englobante (constructeurs écartés).
     */
    private fun lireMember(cursor: Cursor, members: MutableList<MemberProject>?, nameClass: String) {
        if (!cursor.aUnFollowing() || !isIdentifiant(cursor.current())) {
            if (cursor.aUnFollowing()) cursor.avancer()
            return
        }

        // Le TYPE du membre (éventuellement qualifié/générique/tableau) —
        // le nom SIMPLE tête est retenu comme type écrit (vague 2c : le
        // typage d'un sélecteur sur récepteur Java projet s'en sert,
        // `bac.capacite` type `Int`).
        val typeEcrit = nameKotlinOfTypeJava(lireNameType(cursor))
        while (cursor.aUnFollowing() && (cursor.current() == "." || cursor.current() == "<" || cursor.current() == "[")) {
            when (cursor.current()) {
                "." -> {
                    cursor.avancer()
                    if (cursor.aUnFollowing()) lireNameType(cursor)
                }
                "<" -> cursor.sauterBalances("<", ">")
                else -> {
                    cursor.avancer()
                    if (cursor.aUnFollowing() && cursor.current() == "]") cursor.avancer()
                }
            }
        }

        // Le NOM du membre.
        if (!cursor.aUnFollowing() || !isIdentifiant(cursor.current())) return
        val name = cursor.current()
        cursor.avancer()
        if (!cursor.aUnFollowing()) return

        when (cursor.current()) {
            "(" -> {
                // Méthode (ou constructeur — écarté) : paramètres, `throws`,
                // puis corps OU point-virgule.
                cursor.sauterBalances("(", ")")
                while (cursor.aUnFollowing() && cursor.current() != "{" && cursor.current() != ";") {
                    cursor.avancer()
                }
                if (cursor.aUnFollowing() && cursor.current() == "{") {
                    cursor.sauterBalances("{", "}")
                } else if (cursor.aUnFollowing() && cursor.current() == ";") {
                    cursor.avancer()
                }
                if (members != null && name != nameClass) {
                    members.add(MemberProject(name, KindMemberProject.FUNCTION, typeEcrit))
                    // Propriété synthétique d'accesseur (ADR 0219) :
                    // `getTitre()` → `titre` ; `estValide()` → `valide` ;
                    // `setStyle(...)` → `style` (vague 2c — le SETTER
                    // aussi, l'affectation `style = 1` résout par lui).
                    val property = propertySynthetic(name)
                    if (property != null && members.none { it.name == property }) {
                        members.add(MemberProject(property, KindMemberProject.PROPERTY, typeEcrit))
                    }
                }
            }
            "=", ";" -> {
                // Champ : une propriété Kotlin voit le champ Java.
                if (cursor.current() == "=") {
                    while (cursor.aUnFollowing() && cursor.current() != ";") {
                        if (cursor.current() == "{") {
                            cursor.sauterBalances("{", "}")
                        } else {
                            cursor.avancer()
                        }
                    }
                }
                if (cursor.aUnFollowing() && cursor.current() == ";") cursor.avancer()
                if (members != null && name != nameClass) {
                    members.add(MemberProject(name, KindMemberProject.PROPERTY, typeEcrit))
                }
            }
            else -> Unit // forme inattendue : le tour suivant avance
        }
    }

    /**
     * Le nom de type KOTLIN d'un type Java écrit (vague 2c — le typage des
     * membres Java : `int` → `Int`, `String` → `String` ; `null` si absent).
     */
    private fun nameKotlinOfTypeJava(nameJava: String?): String? {
        if (nameJava == null) return null
        return when (nameJava) {
            "int" -> "Int"; "long" -> "Long"; "short" -> "Short"; "byte" -> "Byte"
            "double" -> "Double"; "float" -> "Float"; "char" -> "Char"; "boolean" -> "Boolean"
            "void" -> "Unit"
            else -> nameJava
        }
    }

    /** Le nom de propriété synthétique d'un accesseur (`getTitre` → `titre`). */
    private fun propertySynthetic(nameMethod: String): String? {
        when {
            nameMethod.length > 3 && nameMethod.startsWith("get") -> {
                val reste = nameMethod.substring(3)
                return if (reste.length > 1 && reste[1].isUpperCase()) reste
                else reste.replaceFirstChar { it.lowercaseChar() }
            }
            nameMethod.length > 2 && nameMethod.startsWith("is") -> {
                val reste = nameMethod.substring(2)
                return if (reste.length > 1 && reste[0].isUpperCase() && reste[1].isUpperCase()) reste
                else reste.replaceFirstChar { it.lowercaseChar() }
            }
            nameMethod.length > 3 && nameMethod.startsWith("set") -> {
                // Vague 2c : le SETTER synthétise AUSSI sa propriété
                // (`setTitle` → `title`) — l'AFFECTATION nue y résout
                // (ADR 0219, miroir de la vue JVM).
                val reste = nameMethod.substring(3)
                return if (reste.length > 1 && reste[1].isUpperCase()) reste
                else reste.replaceFirstChar { it.lowercaseChar() }
            }
            else -> return null
        }
    }

    /** Lit un nom de type (identifiant simple, génériques exclus). */
    private fun lireNameType(cursor: Cursor): String? {
        if (!cursor.aUnFollowing() || !isIdentifiant(cursor.current())) return null
        val name = cursor.current()
        cursor.avancer()
        cursor.sauterGeneriques()
        return name
    }

    /** Le FQCN d'un type Java (package + chemin d'englobants + nom — le SÉPARATEUR compte, fiche 029 : `Aquarium.Bac`). */
    private fun fqcn(pkg: String, path: List<String>, name: String): String {
        val base = if (pkg.isEmpty()) "" else "$pkg."
        val englobants = if (path.isEmpty()) "" else path.joinToString(".") + "."
        return base + englobants + name
    }

    /** Un identifiant Java : lettres, chiffres, `_`, `$` (ni mot-clé). */
    private fun isIdentifiant(token: String): Boolean {
        if (token.isEmpty()) return false
        if (token[0].isDigit()) return false
        if (token in WORDS_KEY_TYPE) return false
        return token.all { it.isLetterOrDigit() || it == '_' || it == '$' }
    }

    /**
     * Nettoie la source : commentaires et contenu des chaînes/caractères
     * remplacés par des espaces (les fins de ligne restent) — le lecteur ne
     * se laisse pas piéger par un `class` écrit dans un texte.
     */
    private fun nettoyer(text: String): String {
        val caracteres = text.toCharArray()
        var i = 0
        while (i < caracteres.size) {
            val c = caracteres[i]
            when {
                c == '/' && i + 1 < caracteres.size && caracteres[i + 1] == '/' -> {
                    while (i < caracteres.size && caracteres[i] != '\n') {
                        caracteres[i] = ' '
                        i++
                    }
                }
                c == '/' && i + 1 < caracteres.size && caracteres[i + 1] == '*' -> {
                    caracteres[i] = ' '
                    caracteres[i + 1] = ' '
                    i += 2
                    while (i < caracteres.size &&
                        !(caracteres[i] == '*' && i + 1 < caracteres.size && caracteres[i + 1] == '/')
                    ) {
                        if (caracteres[i] != '\n') caracteres[i] = ' '
                        i++
                    }
                    if (i < caracteres.size) {
                        caracteres[i] = ' '
                        if (i + 1 < caracteres.size) caracteres[i + 1] = ' '
                        i += 2
                    }
                }
                c == '"' -> {
                    caracteres[i] = ' '
                    i++
                    while (i < caracteres.size && caracteres[i] != '"') {
                        if (caracteres[i] != '\n') caracteres[i] = ' '
                        i++
                    }
                    if (i < caracteres.size) {
                        caracteres[i] = ' '
                        i++
                    }
                }
                c == '\'' -> {
                    caracteres[i] = ' '
                    i++
                    while (i < caracteres.size && caracteres[i] != '\'') {
                        caracteres[i] = ' '
                        i++
                    }
                    if (i < caracteres.size) {
                        caracteres[i] = ' '
                        i++
                    }
                }
                else -> i++
            }
        }
        return String(caracteres)
    }

    /**
     * Jetonne la source nettoyée : les identifiants/mots en un jeton, TOUT
     * autre caractère significatif (symboles `{`, `;`, `(`, `=`, `<`…) en un
     * jeton à lui seul — les blancs séparent.
     */
    private fun jetonner(text: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        fun pousser() {
            if (current.isNotEmpty()) {
                tokens.add(current.toString())
                current.setLength(0)
            }
        }
        for (c in text) {
            when {
                c.isLetterOrDigit() || c == '_' || c == '$' -> current.append(c)
                c.isWhitespace() -> pousser()
                else -> {
                    pousser()
                    tokens.add(c.toString())
                }
            }
        }
        pousser()
        return tokens
    }

    /** Le curseur de jetons (avance-only, tolérant). */
    private class Cursor(private val tokens: List<String>) {
        private var position: Int = 0

        /** Y a-t-il un jeton courant ? */
        fun aUnFollowing(): Boolean = position < tokens.size

        /** Le jeton courant. */
        fun current(): String = tokens[position]

        /** Avance d'un jeton. */
        fun avancer() {
            position++
        }

        /** Le jeton courant est-il `@` suivi d'un mot-clé de type (`@interface`) ? */
        fun suitWordKeyType(): Boolean {
            if (current() != "@") return false
            val following = tokens.getOrNull(position + 1) ?: return false
            return following == "interface"
        }

        /** Saute une séquence équilibrée ouvrante/fermante déjà OUVERTE. */
        fun sauterBalances(opening: String, fermant: String) {
            var depth = 0
            while (aUnFollowing()) {
                val token = current()
                avancer()
                if (token == opening) depth++
                if (token == fermant) {
                    depth--
                    if (depth <= 0) return
                }
            }
        }

        /** Saute les génériques `<...>` s'ouvrant au jeton courant. */
        fun sauterGeneriques() {
            if (aUnFollowing() && current() == "<") sauterBalances("<", ">")
        }

        /** Saute une annotation (`@Nom(...)` ou `@paquet.Nom`) — le `@` est consommé. */
        fun sauterAnnotations() {
            while (aUnFollowing() && current() == "@") avancer()
            if (aUnFollowing() && isIdentifiant(current())) {
                avancer()
                if (aUnFollowing() && current() == "(") sauterBalances("(", ")")
                if (aUnFollowing() && current() == ".") {
                    avancer()
                    if (aUnFollowing() && isIdentifiant(current())) {
                        avancer()
                        if (aUnFollowing() && current() == "(") sauterBalances("(", ")")
                    }
                }
            }
        }
    }
}
