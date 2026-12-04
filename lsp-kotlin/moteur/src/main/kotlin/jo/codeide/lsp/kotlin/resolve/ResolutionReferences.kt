// CodeIDE — résolution de références du socle (module :kotlin, étage 2 vague
// 2a). Code NEUF jjoblab (clean-room — contrat : fiches 017/022/006/042 du
// cahier lsp-kotlin/docs/cahier-specifications-kotlin/ + ADR 0106 (hiérarchie de
// portées : locales → membres → englobantes → paquet → imports exact/joker/
// alias → défauts kotlin.*/java.lang.*) + ADR 0223 (sélection par types
// complets : jamais de résolution devinée). L'ancien `resolve/` est en
// lecture interdite R9.1 — cette implémentation est écrite cahier en main.
package jo.codeide.lsp.kotlin.resolve

import jo.codeide.lsp.kotlin.api.NatureProposalKotlin
import jo.codeide.lsp.kotlin.index.ViewCallables
import jo.codeide.lsp.kotlin.parse.NodeTree
import jo.codeide.lsp.kotlin.parse.kt.KtDirectiveImport
import jo.codeide.lsp.kotlin.parse.kt.KtFile

/**
 * L'univers des preuves d'une requête de diagnostics sémantiques : le
 * document courant, le modèle du projet (scan + document), l'état de
 * l'index des appelables (guichet de la fiche 042) et le régime du
 * document.
 *
 * ## Régimes (la preuve ou le silence — D3)
 *
 * - **Guichet muet** ([index] `null` — classpath non posé ou passe non
 *   publiée) : AUCUNE absence n'est prouvable, `kt.unresolved` se tait
 *   (fiche 046 : « sans classpath, jamais signalé ») ;
 * - **Scan PARTIEL** : l'univers projet n'est pas complet — les preuves
 *   d'absence se taisent (miroir du correctif H1 du rapport faux positifs,
 *   fiche 036 à venir) ;
 * - **Joker non énumérable** : un import joker d'un package que le modèle
 *   ne connaît pas OUVRIRAIT l'univers — les noms nus non résolus se
 *   taisent (un `import java.util.*` sans vue JVM ne permet pas de prouver
 *   qu'un nom n'y vit pas).
 *
 * @property arbre la racine du document diagnostiqué ;
 * @property paquet le package ÉCRIT du document (`""` si aucun) ;
 * @property modele le modèle du projet (document courant PRIMÉ sur son
 * doublon périmé du scan) ;
 * @property index la vue des appelables du classpath si le guichet couvre
 * le classpath posé ; `null` sinon (régime dégradé — silence) ;
 * @property etatScan l'état du scan des racines ;
 * @property script le document est-il un script `.kts` (les récepteurs
 * implicites du DSL y sont inconnus : noms nus muets, ADR 0106) ;
 * @property vueJvm la vue JVM des MEMBRES du classpath (vague 2b — ADR
 * 0223) si le guichet couvre le classpath posé ; `null` sinon (les
 * sélecteurs sur récepteurs de bibliothèque restent muets).
 */
internal class UniversPreuves(
    internal val tree: KtFile,
    internal val pkg: String,
    internal val model: ModelProject,
    internal val index: ViewCallables?,
    internal val stateScan: StateScan,
    internal val script: Boolean,
    internal val viewJvm: ViewJvmMembers? = null,
) {

    /** Les imports du document (calculés une fois). */
    private val imports: List<KtDirectiveImport> = tree.imports()

    /**
     * V-A — un IMPORT du document amorce-t-il ce segment racine (un FQCN
     * importé commence par `racine.`) ? La racine d'un tel chemin qualifié
     * est un nom de PAQUET, jamais un récepteur inconnu signalable.
     */
    internal fun importPrimer(root: String): Boolean =
        imports.any { it.nameQualifie()?.startsWith("$root.") == true }

    /**
     * V-B — les EXTENSIONS de l'index applicables à un récepteur FQCN (le
     * récepteur EXACT puis sa CHAÎNE de supertypes — miroir de
     * [verdictExtensions]) portant ce nom : la matière de l'ATTENTE des
     * lambdas d'extension (`List<Client>.map { … }` — le paramètre
     * fonctionnel `(T) -> R` substitué par les arguments écrits du
     * récepteur).
     *
     * @param fqcn le FQCN Kotlin du récepteur ;
     * @param nom le nom de l'extension appelée ;
     * @return les extensions candidates (l'ordre de la chaîne — la plus
     * dérivée d'abord) ; liste vide sans candidate.
     */
    internal fun extensionsApplicables(
        fqcn: String,
        name: String,
    ): List<jo.codeide.lsp.kotlin.index.CallableKotlin> {
        if (index == null) return emptyList()
        return receiversExtension(fqcn).flatMap { receiver ->
            index.extensionsOn(receiver).filter { it.name == name }
        }
    }

    /** Le cache des CLÔTURES d'héritage par FQCN projet (vague 2c). */
    private val clotures = HashMap<String, ClotureInheritance?>()

    /**
     * La CLÔTURE D'HÉRITAGE d'un type du projet (vague 2c — fiches
     * 044/028/040) : mémoïsée par FQCN ; `null` quand la chaîne ne se
     * ferme pas (univers ouvert, D3).
     *
     * @param type le type du projet à clore ;
     * @return la clôture (membres déclarés + hérités de la chaîne mixte
     * projet/classpath) ; `null` si ouverte.
     */
    internal fun clotureOf(type: TypeProject): ClotureInheritance? {
        synchronized(clotures) {
            if (clotures.containsKey(type.fqcn)) return clotures[type.fqcn]
            val cloture = Clotures.clotureOfType(this, type)
            clotures[type.fqcn] = cloture
            return cloture
        }
    }

    /**
     * Le FQCN JVM d'un type Kotlin écrit (les MAPPÉS — `kotlin.String` se
     * lit `java.lang.String` dans les entrées ; identité sinon).
     */
    internal fun mapeJvm(fqcn: String): String = MAPPES_JVM[fqcn] ?: fqcn

    /**
     * Résout un SUPERTYPE ÉCRIT (vague 2c — la clôture mixte) : le modèle
     * du projet D'ABORD (même package, puis nom globalement unique), puis
     * les imports EXACTS (le FQCN écrit — un type du projet y prime, sinon
     * le lien classpath), puis le catalogue KP8. AUCUNE résolution devinée
     * par nom simple du classpath (ADR 0223) : un supertype introuvable
     * par ces voies rend `null` — la chaîne est OUVERTE (muet, D3).
     *
     * @param nomEcrit le nom écrit dans la clause (`Base`, `Activity`) ;
     * @return le maillon résolu (projet ou bibliothèque) ; `null` sinon.
     */
    internal fun supertypeResolved(nameEcrit: String): TypeValue? {
        // 0. V-E — le nom écrit peut être un FQCN COMPLET (le supertype
        // INJECTÉ `android.os.Parcelable` de Parcelize, ou une clause
        // écrite qualifiée) : le modèle le porte par type(fqcn).
        if ('.' in nameEcrit) {
            model.type(nameEcrit)?.let { return TypeValue.Project(it) }
            return TypeValue.Jvm(nameEcrit)
        }
        // 1. Le modèle du projet (package courant d'abord, unique ensuite).
        model.typePerNameSimple(nameEcrit, pkg)?.let { return TypeValue.Project(it) }

        // 2. Les imports EXACTS : le nom effectif (alias compris).
        for (directive in imports) {
            if (directive.isJoker()) continue
            if (directive.nameEffectifImport() != nameEcrit) continue
            val path = directive.nameQualifie() ?: continue
            model.type(path)?.let { return TypeValue.Project(it) }
            return TypeValue.Jvm(path)
        }

        // 3. Le catalogue KP8 (les types bien connus des paquets par défaut).
        NAMES_FQCN_DEFAUT[nameEcrit]?.let { return TypeValue.Jvm(it) }
        return null
    }

    /**
     * Le verdict d'une résolution de nom.
     */
    internal enum class Verdict {
        /** Le nom résout (une preuve de présence existe). */
        RESOLVED,

        /** La preuve d'absence est IMPOSSIBLE (univers ouvert — silence D3). */
        MUET,

        /** L'absence est PROUVÉE : le nom est introuvable partout (émission). */
        SIGNALABLE,
    }

    /**
     * Interroge si l'univers permet des preuves d'absence de NOMS NUS.
     *
     * @return `true` si les conditions sont réunies (guichet portant, scan
     * non partiel, aucun joker non énumérable).
     */
    internal val namesNusProuvables: Boolean
        get() = index != null && stateScan != StateScan.PARTIAL && !aUnJokerNonEnumerable

    /** Le document porte-t-il un import joker d'un package non énumérable ? */
    private val aUnJokerNonEnumerable: Boolean by lazy {
        imports.any { directive ->
            directive.isJoker() && directive.nameQualifie()?.let { !isPackageProject(it) } ?: false
        }
    }

    /**
     * Résout un NOM NU du document (appel, référence d'expression).
     *
     * L'ordre de la hiérarchie de portées (ADR 0106) : déclarés du document
     * (la garde de la fiche 017 : un nom déclaré n'importe où n'est JAMAIS
     * signalé) → types du projet (un nom de classe/objet en position
     * d'expression) → imports exacts (nom effectif, alias compris) →
     * package courant (types + appelables projet) → paquets par défaut
     * (catalogue de types KP8 + appelables de l'index).
     *
     * La vague 2c y insère la PILE DES THIS (fiches 044/028/040) : les
     * MEMBRES HÉRITÉS des couches englobantes (clôture mixte
     * projet/classpath — la voie 2-ter d'ADR 0216) précèdent les imports,
     * miroir de la portée des membres de la spécification.
     *
     * @param nom le nom nu cherché ;
     * @param nomsDeclares les noms déclarés du document (garde fiche 017) ;
     * @param liaison la liaison nom → type ÉCRIT des portées locales
     * (paramètres, locales, membres — rend `null` sans liaison) ;
     * @param pile la pile des this de la position (vague 2c — vide au
     * niveau du document).
     * @return le verdict (RESOLU / MUET / SIGNALABLE).
     */
    internal fun resolveNameNu(
        name: String,
        namesDeclares: Set<String>,
        link: MarcheTypee.Link,
        stack: StackThis = StackThis.VIDE,
    ): Verdict {
        // 1. La garde du document : un nom DÉCLARÉ n'importe où n'est jamais
        //    signalé (fiche 017 — déclaration en cours de frappe comprise).
        if (name in namesDeclares) return Verdict.RESOLVED

        // 2. Les portées locales typées (paramètres, locales, membres) : la
        //    liaison rend le type écrit — sa simple existence résout (les
        //    composants DÉSTRUCTURÉS lient sans type — étage 3d, fiche 038).
        if (link.isLie(name)) return Verdict.RESOLVED

        // 2-ter. Les MEMBRES HÉRITÉS des couches englobantes (vague 2c —
        //    ADR 0216 : `setContentView(…)` nu dans une classe qui étend
        //    `Activity` résout par la clôture de la chaîne).
        if (stack.containsMember(name)) return Verdict.RESOLVED

        // 3. Un type du projet en position d'expression (objet, accès
        //    statique : `Calculatrice.somme(…)`).
        if (model.typePerNameSimple(name, pkg) != null) return Verdict.RESOLVED

        // 4. Les imports exacts : le nom effectif (alias compris) résout.
        if (imports.any { it.nameEffectif() == name }) return Verdict.RESOLVED

        // 5. Le package courant : appelables de premier niveau du projet.
        if (model.callables(name, pkg).isNotEmpty()) return Verdict.RESOLVED

        // 6. Les appelables du CLASSPATH visibles : package courant et
        //    paquets par DÉFAUT (voie 6 — ADR 0203 : la preuve exige la
        //    visibilité, la seule présence dans l'index ne suffit pas).
        if (index != null) {
            if (index.topPerName(name).any { it.pkg == pkg || it.pkg in PKGS_DEFAUT }) {
                return Verdict.RESOLVED
            }
        }

        // 6-bis. Les INTRINSÈQUES RÉPUTÉES du module par défaut (vague 2d
        //    — fiche 023 : `arrayOf` et la famille des constructeurs de
        //    tableaux vivent dans la RESSOURCE `kotlin.kotlin_builtins`,
        //    AUCUNE facade `*Kt` ne les porte — le décodeur @Metadata ne
        //    les verra JAMAIS, par conception D4) : le plancher documenté
        //    des appelables, miroir du catalogue KP8 pour les types.
        if (name in BUILTINS_REPUTES_MUETS) return Verdict.RESOLVED

        // 6-ter. Les CONVENTIONS DE SOURCES GÉNÉRÉES (vague 2e — fiche
        //    035 : la marche du scan EXCLUT `build` — ADR 0212 —, les
        //    classes KSP/Hilt (`Hilt_` préfixé), Room (`_Impl` suffixé)
        //    et DataBinding (`BindingImpl` suffixé) y vivent : leurs
        //    sources sont invisibles PAR CONCEPTION, leur absence n'est
        //    JAMAIS prouvable.
        //    V-E2 (ADR 0127 : levée de H2, miroir Java 0021 R1) : la
        //    convention est BORNÉE PAR PREUVE — le scan DÉDIÉ post-build
        //    LIT `build/generated` : un nom généré dont la SOURCE est
        //    LUE (le modèle projet la porte) RÉSOUT (généré réel >
        //    synthétique) ; la convention ne rend plus MUET qu'un nom
        //    dont la source générée reste INVISIBLE.
        if (isNameGenerated(name) && model.typePerNameSimple(name, pkg) == null) {
            return Verdict.MUET
        }

        // 7. Le catalogue KP8 : les types des paquets par défaut (positions
        //    de types ET d'expressions — un accès statique y est légal).
        if (name in CATALOG_TYPES_DEFAUT) return Verdict.RESOLVED

        // L'univers est-il seulement prouvable ?
        return if (namesNusProuvables && !script) Verdict.SIGNALABLE else Verdict.MUET
    }

    /**
     * Résout un TYPE ÉCRIT du document (position de type, constructeur).
     *
     * @param nom le nom simple du type (`Boite`, `Int`) ;
     * @return le type du PROJET portant ce nom ; `null` si le nom résout
     * ailleurs (classpath, défauts) — la distinction importe pour la
     * preuve d'absence des sélecteurs (seuls les récepteurs PROJET sont
     * prouvables à cet étage).
     */
    internal fun typeProjectEcrit(name: String): TypeProject? {
        return model.typePerNameSimple(name, pkg)
    }

    /**
     * Résout un TYPE ÉCRIT du document en type VALEUR (vague 2b — fiche
     * 046) : le modèle du projet D'ABORD (un type du projet prime), puis
     * les imports EXACTS (le FQCN importé — un doublon du projet y prime
     * aussi), puis le catalogue KP8 (les types bien connus des paquets par
     * défaut, avec leur FQCN Kotlin).
     *
     * @param nomEcrit le nom ÉCRIT (`String`, `String?`, `Boite`,
     * `List<Int>` — nullabilité et arguments sont DÉPOUILLÉS) ;
     * @return le type ; `null` si le nom ne désigne ni un type du projet,
     * ni un import, ni un type par défaut connu (récepteur non typable,
     * sélecteur muet — D3).
     */
    internal fun resolveTypeEcrit(nameEcrit: String?): TypeValue? {
        if (nameEcrit == null) return null
        val name = nameEcrit.trim()
            .removeSuffix("?")
            .substringBefore('<')
            .trim()
        if (name.isEmpty()) return null

        // V-B — les ARGUMENTS DE TYPE écrits (`List<Client>`, `Map<K, V>`)
        // : portés par le type rendu (la matière de la substitution des
        // paramètres de type — SPECIFICATION-TYPES.md). Imbrication
        // tolérée par PROFONDEUR de chevrons (`Map<String, List<Int>>`).
        val arguments = argumentsOfTypeEcrits(nameEcrit.trim())

        // Un nom QUALIFIÉ (round-trip de la liaison typée — `kotlin.String`
        // rendu par l'initialisateur d'une propriété ; type écrit QUALIFIÉ
        // `Aquarium.Bac` — vague 2c, fiche 029) : FQCN direct du modèle,
        // puis le CHEMIN de segments (projet imbriqué, import + `$`
        // classpath, classe de packages), puis le FQCN brut en repli muet.
        if ('.' in name) {
            model.type(name)?.let { return TypeValue.Project(it) }
            val segments = name.split('.')
            if (segments.size > 1 && segments.all { it.isNotEmpty() }) {
                pathClass(segments)?.let { path ->
                    model.type(path)?.let { return TypeValue.Project(it) }
                    return TypeValue.Jvm(path, arguments)
                }
            }
            return TypeValue.Jvm(name, arguments)
        }

        // Le PROJET d'abord (même nom simple, même package ou unique).
        model.typePerNameSimple(name, pkg)?.let { return TypeValue.Project(it) }

        // Les imports EXACTS : le FQCN écrit — un type DU PROJET sous ce
        // FQCN y prime (l'import d'un type projet est légal).
        for (directive in imports) {
            if (directive.isJoker()) continue
            val path = directive.nameQualifie() ?: continue
            if (path.substringAfterLast('.') != name && directive.alias() != name) continue
            model.type(path)?.let { return TypeValue.Project(it) }
            return TypeValue.Jvm(path, arguments)
        }

        // Le catalogue KP8 : les types bien connus des paquets par défaut.
        NAMES_FQCN_DEFAUT[name]?.let { return TypeValue.Jvm(it, arguments) }
        return null
    }

    /**
     * V-B — les ARGUMENTS DE TYPE écrits d'un type (`List<Client>` →
     * `["Client"]`, `Map<String, List<Int>>` → `["String", "List<Int>"]`)
     * : TEXTES ÉCRITS sans trivia, imbriqués tolérés par profondeur de
     * chevrons, `*` et `out`/`in` conservés tels quels (jamais une
     * inférence — les textes servent la substitution, D3 aux frontières).
     */
    private fun argumentsOfTypeEcrits(nameEcrit: String): List<String> {
        val opening = nameEcrit.indexOf('<')
        if (opening < 0 || !nameEcrit.endsWith(">")) return emptyList()
        val body = nameEcrit.substring(opening + 1, nameEcrit.length - 1)
        val arguments = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (c in body) {
            when {
                c == '<' -> {
                    depth++
                    current.append(c)
                }
                c == '>' -> {
                    if (depth == 0) return emptyList() // chevron déséquilibré : rien.
                    depth--
                    current.append(c)
                }
                c == ',' && depth == 0 -> {
                    arguments.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(c)
            }
        }
        if (depth != 0) return emptyList()
        arguments.add(current.toString().trim())
        return arguments.filter { it.isNotEmpty() }
    }

    /**
     * Le document déclare-t-il ce nom n'importe où (garde documentaire —
     * la forme paresseuse de la fiche 017, consultée par le typage de
     * l'implicite `it`) ?
     */
    internal fun possedeNameDeclare(name: String): Boolean {
        val declares = namesDeclaresOfDocument
        return name in declares
    }

    /** Les noms DÉCLARÉS du document (paresseux — garde de l'implicit `it`). */
    private val namesDeclaresOfDocument: Set<String> by lazy {
        val names = mutableSetOf<String>()
        fun collect(node: jo.codeide.lsp.kotlin.parse.NodeTree) {
            if (node.kind in KINDS_DECLARATION) {
                node.tokensPropres
                    .firstOrNull { it.kind == org.jetbrains.kotlin.kmp.lexer.KtTokens.IDENTIFIER }
                    ?.text?.let { names.add(it) }
            }
            node.children.forEach(::collect)
        }
        collect(tree.node)
        names
    }

    /**
     * Résout un nom de TYPE (position `USER_TYPE` ou appel de constructeur) :
     * le verdict dit si l'absence est prouvable. La vague 2c y insère les
     * TYPES IMBRIQUÉS des SUPERTYPES par nom simple (fiche 028 : hériter
     * met les imbriqués en portée — `Resultats` nu de `Base$Resultats`).
     *
     * @param nom le nom simple écrit ;
     * @param pile la pile des this de la position (vague 2c) ;
     * @return RESOLU (projet/import/défaut/alias/hérité), MUET (univers
     * ouvert) ou SIGNALABLE (type introuvable partout).
     */
    internal fun resolveNameType(name: String, stack: StackThis = StackThis.VIDE): Verdict {
        // Le projet (document primé, package courant, nom globalement unique).
        if (model.typePerNameSimple(name, pkg) != null) return Verdict.RESOLVED

        // Les imports exacts : le nom effectif (alias compris) résout.
        if (imports.any { it.nameEffectif() == name }) return Verdict.RESOLVED

        // Les IMBRIQUÉS des couches englobantes (vague 2c — fiche 028 :
        // la clôture porte les imbriquées des supertypes).
        if (stack.containsMember(name)) return Verdict.RESOLVED

        // Le catalogue KP8 (types des paquets par défaut).
        if (name in CATALOG_TYPES_DEFAUT) return Verdict.RESOLVED

        // Les TYPEALIAS du classpath visibles : paquets par défaut et
        // package courant (kotlin.collections.ArrayList et compagnie).
        if (index != null) {
            if (index.aliasTopPerName(name).any { it.pkg == pkg || it.pkg in PKGS_DEFAUT }) {
                return Verdict.RESOLVED
            }
        }

        // Les CONVENTIONS DE SOURCES GÉNÉRÉES (vague 2e — fiche 035) : un
        // type de `build/generated` est invisible du scan par conception —
        // son absence n'est jamais prouvable.
        // V-E2 (ADR 0127 : levée de H2) : BORNÉ PAR PREUVE — le scan
        // dédié post-build LIT `build/generated` : un type généré dont la
        // SOURCE est LUE résout ; la convention ne rend muet qu'un nom
        // généré à la source invisible.
        if (isNameGenerated(name) && model.typePerNameSimple(name, pkg) == null) {
            return Verdict.MUET
        }

        return if (namesNusProuvables) Verdict.SIGNALABLE else Verdict.MUET
    }

    /**
     * Vérifie un SÉLECTEUR sur un récepteur TYPAÉ (ADR 0223 : la sélection
     * par types complets — le jeu de membres complet décide) — du PROJET
     * (vague 2a) ou de BIBLIOTHÈQUE (vague 2b : la vue JVM des membres du
     * classpath, chaîne de supertypes comprise).
     *
     * Le jeu complet d'un type du PROJET sans héritage écrit : les membres
     * DÉCLARÉS (paramètres `val`/`var` du constructeur compris), les
     * SYNTHÉTISÉS des data classes (`copy`, `componentN`), les IMPLICITES
     * de Any/Object et les EXTENSIONS connues (projet par récepteur écrit,
     * classpath par FQCN — plus les extensions génériques `<T> T.…` et
     * celles de `Any`, qui atteignent tout récepteur : leur présence dans
     * l'index MUET la preuve, fiche 026).
     *
     * Le jeu complet d'un type de BIBLIOTHÈQUE : les membres DECLARÉS de
     * toute la chaîne de supertypes lue des ENTRÉES (vue JVM — un maillon
     * manquant rend la preuve muette), les PROPRIÉTÉS DÉRIVÉES des
     * accesseurs (ADR 0219) et les implicites ; les types MAPPÉS à membres
     * numériques (kotlin.Int…) restent MUETS (leurs membres attendus ne
     * vivent pas dans le bytecode de la classe encadrante — sous-rapport
     * assumé, jamais un faux positif).
     *
     * @param recepteur le type du récepteur (projet ou classpath) ;
     * @param nom le nom du sélecteur ;
     * @return RESOLU (membre/extension connu), MUET (univers ouvert —
     * héritage écrit, enum, extensions non résolues, chaîne illisible) ou
     * SIGNALABLE (ABSENCE PROUVÉE — émission).
     */
    internal fun verifySelector(receiver: TypeValue, name: String, stack: StackThis = StackThis.VIDE): Verdict {
        if (receiver is TypeValue.Project) {
            return verifySelectorProject(receiver.type, name, stack)
        }
        val fqcn = (receiver as TypeValue.Jvm).fqcn

        // Les types mappés NUMÉRIQUES : leurs membres Kotlin (plus, inv…)
        // ne vivent pas dans le bytecode des classes encadrantes — muets.
        if (fqcn in MAPPES_NON_FIABLES) return Verdict.MUET

        // Scan partiel ou extensions non résolues : univers ouvert (D3).
        if (stateScan == StateScan.PARTIAL) return Verdict.MUET
        if (model.extensionsNonResolved) return Verdict.MUET

        // La vue JVM : le jeu complet de la chaîne (déclarés + dérivés +
        // implicites) — guichet muet ou maillon manquant = silence ; les
        // IMBRIQUÉES `$` du récepteur résolvent aussi (vague 2c — fiche
        // 028 : `Peinture.Capitaine.ROND` traverse `Peinture$Capitaine`).
        val set = viewJvm?.setComplet(MAPPES_JVM[fqcn] ?: fqcn) ?: return Verdict.MUET
        if (set.contains(name)) return Verdict.RESOLVED
        // Les PROPRIÉTÉS BUILTINS des collections (étage 3 vague 3d —
        // fiche 038 : `entries`/`keys`/`values` de kotlin.collections.Map
        // vivent dans les accesseurs entrySet()/keySet()/values() du
        // maillon binaire — la convention des builtins Kotlin, pas une
        // dérivation générique).
        BUILTINS_PROPERTIES[MAPPES_JVM[fqcn] ?: fqcn]?.forEach { (nameJvm, nameKotlin) ->
            if (nameKotlin == name && set.contains(nameJvm)) return Verdict.RESOLVED
        }
        if (viewJvm.possedeNested(MAPPES_JVM[fqcn] ?: fqcn, name)) return Verdict.RESOLVED

        // Les implicites de Any/Object (le socle commun de tout récepteur).
        if (name in MEMBERS_IMPLICITS) return Verdict.RESOLVED

        // Le COMPAGNON du classpath (vague 2d — fiche 024 : `Regex.escape`
        // vit sur `kotlin.text.Regex$Companion`) : l'entrée compagnon
        // PRÉSENTE et LISIBLE rend ses noms (la classe est close, l'absence
        // y reste prouvable) ; PRÉSENTE mais ILLISIBLE = univers ouvert.
        val compagnon = viewJvm?.compagnonOf(fqcn)
        if (compagnon != null) {
            if (compagnon.illisible) return Verdict.MUET
            if (name in compagnon.names) return Verdict.RESOLVED
        }

        return verdictExtensions(fqcn, name)
    }

    /** La suite des EXTENSIONS du verdict classpath (récepteur FQCN Kotlin). */
    private fun verdictExtensions(fqcn: String, name: String): Verdict {
        if (index == null) return Verdict.MUET
        // Les extensions sur le récepteur EXACT puis sur toute sa CHAÎNE de
        // supertypes (vague 2d — fiche 033 : `collect` sur `SharedFlow` vit
        // sur le maillon DISTANCIÉ `Flow`) — les maillons lus du bytecode
        // portent des noms JVM, les clés de l'index des noms KOTLIN : le
        // miroir inverse des types MAPPÉS est consulté aussi.
        if (receiversExtension(fqcn).any { receiver ->
                index.extensionsOn(receiver).any { it.name == name }
            }
        ) {
            return Verdict.RESOLVED
        }
        // Les extensions GÉNÉRIQUES (`<T> T.…`) atteignent TOUT récepteur —
        // leur présence MUET la preuve (fiche 026 : let/also/apply/run…).
        if (index.topPerName(name).any { it.receiver == null && it.kind == jo.codeide.lsp.kotlin.index.KindCallable.FUNCTION }) {
            return Verdict.MUET
        }
        // Les extensions de `kotlin.Any` atteignent tout récepteur.
        if (index.extensionsOn("kotlin.Any").any { it.name == name }) return Verdict.MUET
        return Verdict.SIGNALABLE
    }

    /**
     * Les RÉCEPTEURS d'extension à consulter pour un FQCN (vague 2d —
     * fiche 033) : le récepteur EXACT, puis chaque MAILLON de sa chaîne
     * de supertypes lue des entrées (nom JVM + miroir KOTLIN des types
     * mappés) ; liste vide si la chaîne ne se lit pas (le jeu complet a
     * déjà fait foi — appelée après lui, jamais seule).
     */
    private fun receiversExtension(fqcn: String): List<String> {
        val receivers = LinkedHashSet<String>()
        receivers.add(fqcn)
        // V-B — la chaîne se lit du nom MAPPÉ JVM (java.util.List → sa
        // hiérarchie), du nom KOTLIN lui-même (kotlin.collections.List →
        // les interfaces du stdlib) ET de la HIÉRARCHIE DES INTÉGRÉES
        // (HIERARCHIE_BUILTINS — les facades sans class-file, D4) ; les
        // maillons lus portent des noms JVM, le miroir KOTLIN des types
        // mappés est consulté aussi.
        val maillons = viewJvm?.chainsOf(MAPPES_JVM[fqcn] ?: fqcn).orEmpty() +
            viewJvm?.chainsOf(fqcn).orEmpty() +
            HIERARCHY_BUILTINS[fqcn].orEmpty()
        for (maillon in maillons) {
            receivers.add(maillon)
            MAPPES_JVM_INVERSE[maillon]?.let { receivers.add(it) }
        }
        return receivers.toList()
    }

    /**
     * Vérifie un SÉLECTEUR sur un récepteur typé du PROJET (vague 2a —
     * ADR 0223 ; vague 2c — la CLÔTURE d'héritage : un récepteur à clause
     * écrite dont la chaîne SE FERME porte un jeu de membres complet —
     * déclarés + hérités de la chaîne mixte projet/classpath — l'absence
     * s'y PROUVE, fiches 044/028 ; une chaîne OUVERTE reste muette, D3).
     *
     * @param recepteur le type du projet du récepteur ;
     * @param nom le nom du sélecteur ;
     * @return RESOLU (membre/extension connu), MUET (univers ouvert) ou
     * SIGNALABLE (ABSENCE PROUVÉE — émission).
     */
    internal fun verifySelectorProject(receiver: TypeProject, name: String, stack: StackThis = StackThis.VIDE): Verdict {
        // Scan partiel : le modèle du projet n'est pas complet.
        if (stateScan == StateScan.PARTIAL) return Verdict.MUET

        // Les membres SOUS-REPORTÉS (vague 2f — fiche 047 : `BuildConfig`)
        // : le jeu n'est PAS complet, l'absence ne se prouve JAMAIS.
        if (receiver.membersSubRapportes) return Verdict.MUET

        // Une extension à récepteur NON résolu (alias, qualifié) pourrait
        // viser CE récepteur : l'univers est ouvert.
        if (model.extensionsNonResolved) return Verdict.MUET

        // Le jeu de membres : DÉCLARÉS seuls sans clause écrite (le socle
        // 2a — absence-fiable), CLÔTURE complète avec une clause écrite
        // dont la chaîne se ferme (vague 2c) — MUET si la chaîne est
        // ouverte (enum, supertype introuvable, maillon illisible).
        val cloture: ClotureInheritance? =
            if (receiver.absenceFiable) {
                ClotureInheritance(
                    receiver.members.associate { m -> m.name to MemberInherited(m.name, kindInherited(m.kind), m.typeResultNomme, null, null, receiver.fqcn) },
                )
            } else {
                clotureOf(receiver)
            }
        if (cloture == null) return Verdict.MUET
        if (cloture.contains(name)) return Verdict.RESOLVED

        // Les implicites de Any/Object (le socle commun de tout récepteur).
        if (name in MEMBERS_IMPLICITS) return Verdict.RESOLVED

        // Les membres du COMPAGNON du type (vague 2d — fiche 024 :
        // `Boite.creer()` appelle le membre du compagnon par le NOM de la
        // classe) — portée STATIQUE du conteneur, énumérable : l'absence
        // d'un autre nom reste PROUVABLE (garde D3 de la fiche).
        if (receiver.membersCompagnon.any { it.name == name }) return Verdict.RESOLVED

        // Les extensions du PROJET sur ce récepteur (résolues par FQCN à
        // l'assemblage du modèle — deuxième passe).
        if (model.extensionsOn(receiver.fqcn).any { it.name == name }) return Verdict.RESOLVED

        // Les extensions du CLASSPATH sur ce FQCN (l'index porte).
        if (index != null) {
            if (index.extensionsOn(receiver.fqcn).any { it.name == name }) return Verdict.RESOLVED

            // Les extensions GÉNÉRIQUES (`<T> T.…`) sont indexées SANS
            // récepteur de classe : elles atteignent TOUT récepteur — leur
            // présence MUET la preuve (fiche 026 : let/also/apply/run…).
            if (index.topPerName(name).any { it.receiver == null && it.kind == jo.codeide.lsp.kotlin.index.KindCallable.FUNCTION }) {
                return Verdict.MUET
            }

            // Les extensions de `kotlin.Any` atteignent tout récepteur.
            if (index.extensionsOn("kotlin.Any").any { it.name == name }) return Verdict.MUET
        }

        // Les MEMBER-EXTENSIONS des couches de la pile (étage 3 vague 3d
        // — fiche 038 : `fun Maison.orner()` déclarée DANS PorteeMaison —
        // le sélecteur `Maison().orner()` résout dans la portée du scope
        // prêté par la lambda `PorteeMaison.() -> Unit`) : un membre
        // DÉCLARÉ d'une couche PROJET dont le RÉCEPTEUR ÉCRIT résout au
        // type du sélecteur.
        for (layer in stack.typesSomeCouches) {
            val typeLayer = layer as? TypeValue.Project ?: continue
            for (member in typeLayer.type.members) {
                if (member.name != name) continue
                val receiverEcrit = member.receiverNomme ?: continue
                val typeEcrit = resolveTypeEcrit(receiverEcrit)
                if (typeEcrit is TypeValue.Project && typeEcrit.type.fqcn == receiver.fqcn) {
                    return Verdict.RESOLVED
                }
            }
        }

        // L'index ne porte pas (guichet muet) : les extensions classpath
        // sont inconnues — l'absence n'est pas prouvable.
        if (index == null) return Verdict.MUET

        return Verdict.SIGNALABLE
    }

    /**
     * Le type du projet d'un NOM lié par les portées locales (paramètre,
     * locale, membre) : la liaison donne le nom ÉCRIT du type, résolu en
     * type projet (classpath → `null`, récepteur non typable à cet étage).
     *
     * @param typeNomme le nom ÉCRIT du type (`Boite`, `String`) ;
     * @return le type du projet ; `null` si le nom n'en désigne aucun.
     */
    internal fun typeProjectOfNameEcrit(typeNomme: String?): TypeProject? {
        if (typeNomme == null) return null
        return model.typePerNameSimple(typeNomme, pkg)
    }

    /**
     * Les propositions de COMPLÉTION MEMBRE d'un récepteur TYPÉ (fiche
     * 022 — `copy` proposé après `p.` ; fiche 046 — récepteurs de
     * bibliothèque, smart casts et attentes de lambda en 2b ; vague 2c —
     * fiches 044/040 : les membres HÉRITÉS de la clôture s'offrent aussi,
     * `this.` dans une Activity propose `layoutInflater`) : membres
     * déclarés et synthétisés (ou jeu JVM complet — chaîne de supertypes,
     * propriétés dérivées) + implicites + extensions connues, en ordre de
     * rencontre.
     *
     * @param recepteur le type du récepteur (projet ou classpath) ;
     * @return les libellés proposés (noms nus) ; liste vide si rien.
     */
    internal fun proposalsMembers(receiver: TypeValue): List<String> {
        val proposals = LinkedHashSet<String>()
        if (receiver is TypeValue.Project) {
            // La clôture d'abord : les DÉCLARÉS puis les HÉRITÉS de la
            // chaîne mixte (vague 2c) — une chaîne ouverte retombe sur les
            // déclarés seuls (honnête, jamais faux).
            val cloture = if (receiver.type.absenceFiable) null else clotureOf(receiver.type)
            if (cloture != null) {
                proposals.addAll(cloture.members.keys)
            } else {
                for (member in receiver.type.members) {
                    proposals.add(member.name)
                }
            }
            if (receiver.type.kind == KindTypeProject.ENUM) {
                proposals.addAll(receiver.type.entriesEnum)
            }
            proposals.addAll(MEMBERS_IMPLICITS)
            // Les membres du COMPAGNON (vague 2d — fiche 024 : `Boite.`
            // propose `creer` — la portée STATIQUE du conteneur).
            for (member in receiver.type.membersCompagnon) {
                proposals.add(member.name)
            }
            for (extension in model.extensionsOn(receiver.type.fqcn)) {
                proposals.add(extension.name)
            }
            if (index != null) {
                for (extension in index.extensionsOn(receiver.type.fqcn)) {
                    proposals.add(extension.name)
                }
            }
            return proposals.toList()
        }
        val fqcn = (receiver as TypeValue.Jvm).fqcn
        // Le jeu JVM complet de la chaîne (déclarés + dérivés + implicites)
        // — une chaîne illisible rend la complétion VIDE d'entrées (les
        // EXTENSIONS de l'index se proposent encore, D3) ; les IMBRIQUÉES
        // `$` s'offrent aussi (vague 2c).
        viewJvm?.setComplet(MAPPES_JVM[fqcn] ?: fqcn)?.let { proposals.addAll(it.names) }
        viewJvm?.let { proposals.addAll(it.imbriquesOf(MAPPES_JVM[fqcn] ?: fqcn)) }
        proposals.addAll(MEMBERS_IMPLICITS)
        // Les membres du COMPAGNON du classpath (vague 2d — fiche 024 :
        // `Regex.` propose `escape`) — l'illisible ne propose RIEN (D3).
        viewJvm?.compagnonOf(fqcn)?.takeIf { !it.illisible }?.let { proposals.addAll(it.names) }
        if (index != null) {
            for (extension in index.extensionsOn(fqcn)) {
                proposals.add(extension.name)
            }
        }
        return proposals.toList()
    }

    /**
     * Les propositions de complétion membre DÉTAILLÉES d'un récepteur TYPÉ
     * (étage 3 vague 3a — fiche 045 : « champ et méthode le long de la
     * chaîne de supertypes ») : les MÊMES sources que
     * [propositionsMembres], dans le MÊME ordre de rencontre — chaque nom
     * emporte sa NATURE (fonction, propriété, constante d'enum, type
     * imbriqué) et son DÉTAIL de présentation (le type écrit d'une
     * propriété, le type du champ JVM, le type de retour d'une extension).
     *
     * @param recepteur le type du récepteur (projet ou classpath) ;
     * @return les propositions détaillées ; liste vide si rien.
     */
    internal fun proposalsMembersDetaillees(receiver: TypeValue): List<ProposalDetaillee> {
        val proposals = LinkedHashMap<String, ProposalDetaillee>()

        fun place(name: String, nature: NatureProposalKotlin, detail: String? = null) {
            if (name.isNotEmpty() && name !in proposals) {
                proposals[name] = ProposalDetaillee(name, nature, detail)
            }
        }

        fun placeMemberProject(member: MemberProject) {
            when (member.kind) {
                KindMemberProject.FUNCTION -> place(member.name, NatureProposalKotlin.FUNCTION)
                KindMemberProject.PROPERTY ->
                    place(member.name, NatureProposalKotlin.PROPERTY, member.typeResultNomme)
                KindMemberProject.TYPE_NESTED -> place(member.name, NatureProposalKotlin.CLASSE)
            }
        }

        if (receiver is TypeValue.Project) {
            // La clôture d'abord : les DÉCLARÉS puis les HÉRITÉS de la
            // chaîne mixte — une chaîne ouverte retombe sur les déclarés
            // seuls (miroir exact de propositionsMembres).
            val cloture = if (receiver.type.absenceFiable) null else clotureOf(receiver.type)
            if (cloture != null) {
                for ((name, member) in cloture.members) {
                    when (member.kind) {
                        KindMemberInherited.FUNCTION -> place(name, NatureProposalKotlin.FUNCTION)
                        KindMemberInherited.PROPERTY ->
                            place(name, NatureProposalKotlin.PROPERTY, member.typeEcrit)
                        KindMemberInherited.TYPE_NESTED -> place(name, NatureProposalKotlin.CLASSE)
                    }
                }
            } else {
                for (member in receiver.type.members) placeMemberProject(member)
            }
            if (receiver.type.kind == KindTypeProject.ENUM) {
                for (entry in receiver.type.entriesEnum) {
                    place(entry, NatureProposalKotlin.ENUM, receiver.type.nameSimple)
                }
            }
            MEMBERS_IMPLICITS.forEach { place(it, NatureProposalKotlin.FUNCTION) }
            // Les membres du COMPAGNON (portée STATIQUE du conteneur).
            for (member in receiver.type.membersCompagnon) placeMemberProject(member)
            for (extension in model.extensionsOn(receiver.type.fqcn)) {
                place(extension.name, NatureProposalKotlin.FUNCTION, extension.typeResultNomme)
            }
            if (index != null) {
                for (extension in index.extensionsOn(receiver.type.fqcn)) {
                    place(extension.name, NatureProposalKotlin.FUNCTION, extension.typeResult)
                }
            }
            return proposals.values.toList()
        }
        val fqcn = (receiver as TypeValue.Jvm).fqcn
        val mappes = MAPPES_JVM[fqcn] ?: fqcn
        // Le jeu DÉTAILLÉ de la chaîne (déclarés + dérivés + implicites) ;
        // une chaîne illISIBLE rend la complétion vide d'entrées membres
        // (les extensions de l'index se proposent encore — D3).
        val detailles = viewJvm?.setDetaille(mappes)
        if (detailles != null) {
            for (member in detailles) {
                when (member.kind) {
                    KindMemberInherited.FUNCTION -> place(member.name, NatureProposalKotlin.FUNCTION)
                    KindMemberInherited.PROPERTY ->
                        place(member.name, NatureProposalKotlin.PROPERTY, member.typeDetail)
                    KindMemberInherited.TYPE_NESTED -> place(member.name, NatureProposalKotlin.CLASSE)
                }
            }
            // Les PROPRIÉTÉS BUILTINS des collections (étage 3d — fiche 038 :
            // `entries`/`keys`/`values` de Map) : proposées sous leur nom
            // KOTLIN quand l'accesseur JVM vit dans le jeu.
            BUILTINS_PROPERTIES[mappes]?.forEach { (nameJvm, nameKotlin) ->
                if (detailles.any { it.name == nameJvm }) {
                    place(nameKotlin, NatureProposalKotlin.PROPERTY)
                }
            }
        } else {
            viewJvm?.setComplet(mappes)?.names?.forEach { place(it, NatureProposalKotlin.FUNCTION) }
        }
        // Les IMBRIQUÉES `$` du conteneur et de sa chaîne (vague 2c).
        viewJvm?.imbriquesOf(mappes)?.forEach { place(it, NatureProposalKotlin.CLASSE) }
        MEMBERS_IMPLICITS.forEach { place(it, NatureProposalKotlin.FUNCTION) }
        // Les membres du COMPAGNON du classpath — l'illisible ne propose
        // RIEN (D3) ; les natures se lisent du jeu détaillé du compagnon.
        val compagnon = viewJvm?.compagnonOf(fqcn)
        if (compagnon != null && !compagnon.illisible) {
            val detailsCompagnon = viewJvm?.setDetaille(fqcn + "$Companion")
                ?.associateBy { it.name }.orEmpty()
            for (name in compagnon.names) {
                val detail = detailsCompagnon[name]
                when (detail?.kind) {
                    KindMemberInherited.PROPERTY ->
                        place(name, NatureProposalKotlin.PROPERTY, detail.typeDetail)
                    KindMemberInherited.TYPE_NESTED -> place(name, NatureProposalKotlin.CLASSE)
                    else -> place(name, NatureProposalKotlin.FUNCTION)
                }
            }
        }
        if (index != null) {
            for (extension in index.extensionsOn(fqcn)) {
                place(extension.name, NatureProposalKotlin.FUNCTION, extension.typeResult)
            }
        }
        return proposals.values.toList()
    }

    /**
     * Résout un CHEMIN DE SEGMENTS en classe (vague 2c — fiches 044 E4/
     * E4bis, 028/029 : les types QUALIFIÉS et les FQN d'expression) :
     * (a) le chemin complet comme FQCN ABSOLU du projet
     * (`com.ex.app.Aquarium.Bac` importé tel quel) ; (b) le premier
     * segment par le MODÈLE (package courant, nom unique) puis les
     * suivants comme IMBRIQUÉES du modèle (`Aquarium.Bac` — FQCN pointé) ;
     * (c) le premier segment par IMPORT exact puis les suivants comme
     * IMBRIQUÉES `$` du classpath (`Conteneur.Fabrique` →
     * `exo.conteneur.Conteneur$Fabrique`) ; (d) le chemin complet comme
     * classe CLASSPATH (`android.os.Bundle` — les segments amont y sont
     * des PACKAGES, jamais vérifiés).
     *
     * @param segments les segments écrites (`[android, os, Bundle]`) ;
     * @return le FQCN RÉSOLU (forme interne : pointée pour le projet, `$`
     * pour l'imbriquée classpath) ; `null` si le chemin ne résout pas.
     */
    internal fun pathClass(segments: List<String>): String? {
        if (segments.isEmpty()) return null

        // (a) Le chemin ABSOLU du projet.
        val absolu = segments.joinToString(".")
        model.type(absolu)?.let { return it.fqcn }

        // (b) Le premier segment dans le MODÈLE, les suivants en imbriquées
        // du modèle (FQCN pointé — `Aquarium.Bac.Couloir` imbriquée de
        // niveau 3, fiche 029 : l'extraction RÉCURSIVE bornée s'y lit).
        model.typePerNameSimple(segments.first(), pkg)?.let { root ->
            var current = root
            for (i in 1 until segments.size) {
                current = model.imbriquesOf(current.fqcn)
                    .firstOrNull { it.nameSimple == segments[i] } ?: return null
            }
            return current.fqcn
        }

        // (c) Le premier segment par IMPORT exact, les suivants en
        // IMBRIQUÉES du modèle (projet) ou `$` du classpath.
        for (directive in imports) {
            if (directive.isJoker()) continue
            val path = directive.nameQualifie() ?: continue
            if (directive.nameEffectifImport() != segments.first()) continue

            // Racine PROJET : les marches se suivent dans le modèle.
            model.type(path)?.let { root ->
                var current = root
                for (i in 1 until segments.size) {
                    current = model.imbriquesOf(current.fqcn)
                        .firstOrNull { it.nameSimple == segments[i] } ?: return null
                }
                return current.fqcn
            }

            // Racine CLASSPATH : la tête doit exister, chaque marche `$`
            // se vérifie (vue JVM — une classe inconnue rend le chemin
            // non résolu).
            val view = viewJvm ?: return null
            var parent = mapeJvm(path)
            if (!view.possedeClass(parent)) return null
            for (i in 1 until segments.size) {
                if (!view.possedeNested(parent, segments[i])) return null
                parent = "$parent\$${segments[i]}"
            }
            return parent
        }

        // (d) Le chemin complet comme classe CLASSPATH (les amont sont des
        // packages — `android.os.Bundle`, fiche 044 E4).
        val viewJvmLocale = viewJvm ?: return null
        if (viewJvmLocale.possedeClass(absolu)) return absolu

        // (d-bis) Le chemin complet comme TYPEALIAS PUBLIC du classpath
        // (vague 2d — fiche 037 : `kotlinx.datetime.DayOfWeek` — AUCUN
        // miroir bytecode, la facade `*Kt` est sa seule existence) : le
        // dernier segment reste MUET en type qualifié.
        if (index?.isTypeAliasKnown(absolu) == true) return absolu
        return null
    }

    /**
     * Le type d'un NOM DE TYPE en position d'EXPRESSION (vague 2c — le
     * typage des références de classe : `Peinture` importé type
     * `exo.peint.Peinture`, `String` type `kotlin.String`) : le modèle
     * d'abord, puis les imports EXACTS, puis le catalogue KP8.
     *
     * @param nom le nom écrit (`Peinture`, `String`) ;
     * @return le type ; `null` si le nom n'y désigne aucune classe.
     */
    internal fun typeImportedOrDefaut(name: String): TypeValue? {
        model.typePerNameSimple(name, pkg)?.let { return TypeValue.Project(it) }
        for (directive in imports) {
            if (directive.isJoker()) continue
            if (directive.nameEffectifImport() != name) continue
            val path = directive.nameQualifie() ?: continue
            model.type(path)?.let { return TypeValue.Project(it) }
            return TypeValue.Jvm(path)
        }
        NAMES_FQCN_DEFAUT[name]?.let { return TypeValue.Jvm(it) }
        return null
    }

    /** Le genre de clôture d'un genre de membre projet. */
    private fun kindInherited(kind: KindMemberProject): KindMemberInherited = when (kind) {
        KindMemberProject.FUNCTION -> KindMemberInherited.FUNCTION
        KindMemberProject.PROPERTY -> KindMemberInherited.PROPERTY
        KindMemberProject.TYPE_NESTED -> KindMemberInherited.TYPE_NESTED
    }

    /** Le package importé est-il un package du PROJET (énumérable) ? */
    private fun isPackageProject(namePackage: String): Boolean {
        return namePackage in model.pkgsKnown()
    }

    internal companion object {
        /**
         * Les paquets IMPORTÉS PAR DÉFAUT (spécification Kotlin — les
         * déclarations y sont en portée sans import écrit).
         */
        internal val PKGS_DEFAUT: Set<String> = setOf(
            "kotlin",
            "kotlin.annotation",
            "kotlin.collections",
            "kotlin.comparisons",
            "kotlin.io",
            "kotlin.ranges",
            "kotlin.sequences",
            "kotlin.text",
            "kotlin.jvm",
            "java.lang",
        )

        /**
         * Le catalogue KP8 : les TYPES bien connus des paquets par défaut —
         * conservateur par construction (un type absent du catalogue et du
         * classpath est SIGNALÉ : la garde KP8 de la fiche 046 l'exige).
         * Les APPELABLES (`println`, `emptyList`…) n'y vivent PAS : ils
         * relèvent de l'index du classpath réel (voie 6, ADR 0203).
         */
        internal val CATALOG_TYPES_DEFAUT: Set<String> = setOf(
            // kotlin — basiques et exceptions.
            "Any", "Nothing", "Unit", "Int", "Long", "Short", "Byte", "Double", "Float",
            "Char", "Boolean", "String", "Array", "Number", "CharSequence", "Enum",
            "Comparable", "Iterable", "Throwable", "Exception", "Error", "RuntimeException",
            "IllegalArgumentException", "IllegalStateException", "UnsupportedOperationException",
            "IndexOutOfBoundsException", "NullPointerException", "ClassCastException",
            "ArithmeticException", "NoSuchElementException", "ConcurrentModificationException",
            "AssertionError", "NumberFormatException",
            // kotlin.collections.
            "Collection", "List", "MutableList", "Set", "MutableSet", "Map", "MutableMap",
            "ArrayList", "HashMap", "HashSet", "LinkedHashMap", "LinkedHashSet",
            "MutableCollection", "MutableIterable", "Map.Entry",
            // kotlin — les PAIRES (étage 3 vague 3d — fiche 038 : le type
            // ÉCRIT `Pair<A, B>` des destructurations
            // `sortedByDescending { (_, total) -> … }`).
            "Pair", "Triple",
            // kotlin.ranges.
            "IntRange", "LongRange", "CharRange", "IntProgression", "LongProgression",
            "CharProgression",
            // kotlin.text.
            "StringBuilder", "Regex", "MatchResult", "MatchGroup",
            // kotlin / kotlin.collections — les TABLEAUX primitifs et les
            // types des PAQUETS PAR DÉFAUT implicites (V-A : les imports
            // implicites `kotlin.*`/`kotlin.collections.*` — IntArray,
            // ByteArray, ArrayDeque, LazyThreadSafetyMode, Charsets… ne
            // vivent dans AUCUNE facade `*Kt` indexable : la garde KP8 les
            // couvre, miroir des types de base).
            "IntArray", "LongArray", "ShortArray", "ByteArray", "DoubleArray",
            "FloatArray", "CharArray", "BooleanArray",
            "UByteArray", "UShortArray", "UIntArray", "ULongArray",
            "UInt", "ULong", "UByte", "UShort",
            "ArrayDeque", "LazyThreadSafetyMode", "Charsets", "Comparator", "Result",
            // V-A — les types java.lang des usages machine (Runtime.halt,
            // AutoCloseable.use…).
            "Runtime", "AutoCloseable", "ProcessBuilder", "Iterable", "Character",
            // kotlin.sequences / kotlin.annotation / kotlin.jvm.
            "Sequence", "Annotation", "Deprecated",
            // kotlin / kotlin.jvm — les ANNOTATIONS STANDARD (vague 2g :
            // le banc de fidélité a prouvé le trou — `@Suppress` sur un
            // monde sain était SIGNALÉ alors que K2 le résout ; une classe
            // d'annotation n'est NI un appelable de l'index NI un type du
            // projet, seule la voie catalogue la couvre).
            "Suppress", "DslMarker", "Throws",
            "JvmStatic", "JvmField", "JvmOverloads", "JvmName", "Volatile", "Transient",
            // java.lang (interop).
            "Object", "Thread", "Runnable", "Class", "System", "Math", "Void",
            "CloneNotSupportedException", "InterruptedException", "Cloneable",
        )

        /**
         * Les membres IMPLICITES de Any/Object (le socle commun de tout
         * récepteur — conservateur : les membres protégés compris, un
         * sélecteur les visant n'est JAMAIS prouvable absent).
         */
        internal val MEMBERS_IMPLICITS: Set<String> = setOf(
            "equals", "hashCode", "toString", "getClass", "wait", "notify", "notifyAll",
            "clone", "finalize",
        )

        /**
         * Les genres de nœuds qui DÉCLARENT un nom (la garde documentaire
         * de la fiche 017 — partagée avec la passe sémantique).
         */
        internal val KINDS_DECLARATION: Set<com.intellij.platform.syntax.SyntaxElementType> = setOf(
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.FUN,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.CLASS,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.OBJECT_DECLARATION,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.PROPERTY,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.TYPEALIAS,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.ENUM_ENTRY,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.VALUE_PARAMETER,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.TYPE_PARAMETER,
            org.jetbrains.kotlin.kmp.parser.KtNodeTypes.DESTRUCTURING_DECLARATION_ENTRY,
        )

        /**
         * Les FQCN des types bien connus des paquets par défaut (le miroir
         * TYPÉ du catalogue KP8 — vague 2b : la résolution d'un type ÉCRIT
         * en type de valeur ; `kotlin.String` est le nom KOTLIN, les
         * membres se lisent du MAPPÉ JVM [MAPPES_JVM]).
         */
        internal val NAMES_FQCN_DEFAUT: Map<String, String> = mapOf(
            "Any" to "kotlin.Any", "Nothing" to "kotlin.Nothing", "Unit" to "kotlin.Unit",
            "Int" to "kotlin.Int", "Long" to "kotlin.Long", "Short" to "kotlin.Short",
            "Byte" to "kotlin.Byte", "Double" to "kotlin.Double", "Float" to "kotlin.Float",
            "Char" to "kotlin.Char", "Boolean" to "kotlin.Boolean", "String" to "kotlin.String",
            "Array" to "kotlin.Array", "Number" to "kotlin.Number",
            "CharSequence" to "kotlin.CharSequence", "Enum" to "kotlin.Enum",
            "Comparable" to "kotlin.Comparable", "Iterable" to "kotlin.Iterable",
            "Throwable" to "kotlin.Throwable", "Exception" to "kotlin.Exception",
            "Error" to "kotlin.Error", "RuntimeException" to "kotlin.RuntimeException",
            "IllegalArgumentException" to "kotlin.IllegalArgumentException",
            "IllegalStateException" to "kotlin.IllegalStateException",
            "UnsupportedOperationException" to "kotlin.UnsupportedOperationException",
            "IndexOutOfBoundsException" to "kotlin.IndexOutOfBoundsException",
            "NullPointerException" to "kotlin.NullPointerException",
            "ClassCastException" to "kotlin.ClassCastException",
            "ArithmeticException" to "kotlin.ArithmeticException",
            "NoSuchElementException" to "kotlin.NoSuchElementException",
            "ConcurrentModificationException" to "kotlin.ConcurrentModificationException",
            "AssertionError" to "kotlin.AssertionError",
            "NumberFormatException" to "kotlin.NumberFormatException",
            "Collection" to "kotlin.collections.Collection", "List" to "kotlin.collections.List",
            "MutableList" to "kotlin.collections.MutableList", "Set" to "kotlin.collections.Set",
            "MutableSet" to "kotlin.collections.MutableSet", "Map" to "kotlin.collections.Map",
            "MutableMap" to "kotlin.collections.MutableMap",
            "Pair" to "kotlin.Pair", "Triple" to "kotlin.Triple",
            "ArrayList" to "kotlin.collections.ArrayList",
            "HashMap" to "kotlin.collections.HashMap", "HashSet" to "kotlin.collections.HashSet",
            "LinkedHashMap" to "kotlin.collections.LinkedHashMap",
            "LinkedHashSet" to "kotlin.collections.LinkedHashSet",
            "MutableCollection" to "kotlin.collections.MutableCollection",
            "MutableIterable" to "kotlin.collections.MutableIterable",
            "StringBuilder" to "kotlin.text.StringBuilder", "Regex" to "kotlin.text.Regex",
            "Sequence" to "kotlin.sequences.Sequence",
            // V-A — les TABLEAUX primitifs et types des imports IMPLICITES
            // `kotlin.*`/`kotlin.collections.*`/`kotlin.text.*` (le miroir
            // TYPÉ du catalogue KP8 — leurs classes existent réellement dans
            // le stdlib, la vue JVM les lit).
            "IntArray" to "kotlin.IntArray", "LongArray" to "kotlin.LongArray",
            "ShortArray" to "kotlin.ShortArray", "ByteArray" to "kotlin.ByteArray",
            "DoubleArray" to "kotlin.DoubleArray", "FloatArray" to "kotlin.FloatArray",
            "CharArray" to "kotlin.CharArray", "BooleanArray" to "kotlin.BooleanArray",
            "UByteArray" to "kotlin.UByteArray", "UShortArray" to "kotlin.UShortArray",
            "UIntArray" to "kotlin.UIntArray", "ULongArray" to "kotlin.ULongArray",
            "UInt" to "kotlin.UInt", "ULong" to "kotlin.ULong",
            "UByte" to "kotlin.UByte", "UShort" to "kotlin.UShort",
            "ArrayDeque" to "kotlin.collections.ArrayDeque",
            "LazyThreadSafetyMode" to "kotlin.LazyThreadSafetyMode",
            "Charsets" to "kotlin.text.Charsets", "Comparator" to "kotlin.Comparator",
            "Result" to "kotlin.Result",
            "Runtime" to "java.lang.Runtime", "AutoCloseable" to "java.lang.AutoCloseable", "Character" to "java.lang.Character",
            "ProcessBuilder" to "java.lang.ProcessBuilder", "Iterable" to "java.lang.Iterable",
            "Object" to "java.lang.Object", "Thread" to "java.lang.Thread",
            "Runnable" to "java.lang.Runnable", "Class" to "java.lang.Class",
            "System" to "java.lang.System", "Math" to "java.lang.Math", "Void" to "java.lang.Void",
        )

        /**
         * Les types KOTLIN MAPPÉS du bytecode JVM (les classes encadrantes
         * — kotlin.String se lit en java.lang.String, etc.) : la vue JVM
         * y consulte les membres DÉCLARÉS.
         */
        internal val MAPPES_JVM: Map<String, String> = mapOf(
            "kotlin.String" to "java.lang.String",
            "kotlin.Char" to "java.lang.Character",
            "kotlin.Any" to "java.lang.Object",
            "kotlin.Int" to "java.lang.Integer",
            "kotlin.Long" to "java.lang.Long",
            "kotlin.Short" to "java.lang.Short",
            "kotlin.Byte" to "java.lang.Byte",
            "kotlin.Double" to "java.lang.Double",
            "kotlin.Float" to "java.lang.Float",
            "kotlin.Boolean" to "java.lang.Boolean",
            // Les COLLECTIONS (étage 3 vague 3d — fiche 038 : les
            // PROPRIÉTÉS BUILTINS `entries`/`keys`/`values` de
            // kotlin.collections.Map vivent dans les accesseurs de la
            // classe encadrante java.util.Map — entrySet/keySet/values,
            // la vérité d'interop du compilateur ; de même MutableList
            // → java.util.List pour le récepteur prêté par buildList).
            "kotlin.collections.Iterable" to "java.lang.Iterable",
            "kotlin.collections.Collection" to "java.util.Collection",
            "kotlin.collections.List" to "java.util.List",
            "kotlin.collections.MutableList" to "java.util.List",
            "kotlin.collections.Set" to "java.util.Set",
            "kotlin.collections.MutableSet" to "java.util.Set",
            "kotlin.collections.Map" to "java.util.Map",
            "kotlin.collections.MutableMap" to "java.util.Map",
        )

        /**
         * Les PROPRIÉTÉS BUILTINS des collections Kotlin (étage 3 vague 3d
         * — fiche 038) : par maillon BINAIRE (la clé de [MAPPES_JVM]), les
         * accesseurs JVM → les propriétés KOTLIN attendues
         * (`entrySet()` → `entries` — la convention des builtins, pas une
         * dérivation générique : `keySet()` ne donne pas `keySet` mais
         * `keys`).
         */
        internal val BUILTINS_PROPERTIES: Map<String, Map<String, String>> = mapOf(
            "java.util.Map" to mapOf("entrySet" to "entries", "keySet" to "keys", "values" to "values"),
        )

        /**
         * V-B — la HIÉRARCHIE des COLLECTIONS INTÉGRÉES (ADR 0123 : la
         * substitution des paramètres de type). Les interfaces
         * `kotlin.collections.*` sont des FACADES DE COMPILATION sans
         * class-file (D4 — `kotlin.kotlin_builtins` les porte, aucune
         * entrée ne se lit) : la chaîne de supertypes se déclare ICI,
         * figée par le langage (miroir des [BUILTINS_PROPRIETES] — même
         * famille de constatations, fiche 038). Elle sert la recherche
         * d'EXTENSIONS par récepteur (`Iterable<T>.map` atteint un
         * récepteur `List<T>`).
         */
        internal val HIERARCHY_BUILTINS: Map<String, List<String>> = mapOf(
            "kotlin.collections.Iterable" to emptyList(),
            "kotlin.collections.Collection" to listOf("kotlin.collections.Iterable"),
            "kotlin.collections.MutableIterable" to listOf("kotlin.collections.Iterable"),
            "kotlin.collections.MutableCollection" to listOf(
                "kotlin.collections.Collection", "kotlin.collections.MutableIterable", "kotlin.collections.Iterable",
            ),
            "kotlin.collections.List" to listOf(
                "kotlin.collections.Collection", "kotlin.collections.Iterable",
            ),
            "kotlin.collections.MutableList" to listOf(
                "kotlin.collections.List", "kotlin.collections.Collection",
                "kotlin.collections.MutableCollection", "kotlin.collections.MutableIterable",
                "kotlin.collections.Iterable",
            ),
            "kotlin.collections.Set" to listOf("kotlin.collections.Collection", "kotlin.collections.Iterable"),
            "kotlin.collections.MutableSet" to listOf(
                "kotlin.collections.Set", "kotlin.collections.Collection",
                "kotlin.collections.MutableCollection", "kotlin.collections.MutableIterable",
                "kotlin.collections.Iterable",
            ),
            "kotlin.collections.Map" to emptyList(),
            "kotlin.collections.MutableMap" to listOf("kotlin.collections.Map"),
            "kotlin.collections.Sequence" to emptyList(),
            "kotlin.String" to listOf("kotlin.Comparable", "kotlin.CharSequence"),
            "kotlin.CharSequence" to emptyList(),
            "kotlin.Comparable" to emptyList(),
            "kotlin.Array" to emptyList(),
        )

        /**
         * Le plancher des INTRINSÈQUES RÉPUTÉES (vague 2d — fiche 023) :
         * les constructeurs de tableaux du module par défaut, déclarés
         * dans la RESSOURCE `kotlin/kotlin.kotlin_builtins` (aucune facade
         * `*Kt` ne les porte, le décodeur @Metadata ne les indexe jamais —
         * constaté sur le stdlib 2.2.10 : `arrayOf`/`intArrayOf` absents de
         * l'index, `listOf`/`println` présents). Silence conservateur
         * DOCUMENTÉ, miroir du catalogue KP8 pour les appelables — la
         * garde D3 de la fiche 023 l'exige (un type hors catalogue et hors
         * classpath reste SIGNALÉ, l'inverse n'ouvre RIEN).
         */
        internal val BUILTINS_REPUTES_MUETS: Set<String> = setOf(
            "arrayOf", "arrayOfNulls", "emptyArray",
            "booleanArrayOf", "byteArrayOf", "charArrayOf", "doubleArrayOf",
            "floatArrayOf", "intArrayOf", "longArrayOf", "shortArrayOf",
        )

        /**
         * Les CONVENTIONS DE SOURCES GÉNÉRÉES (vague 2e — fiche 035) : les
         * préfixes/suffixes des classes générées de KSP/Hilt (`Hilt_`),
         * Room (`_Impl`) et DataBinding (`BindingImpl`) — leurs sources
         * vivent dans `build/generated`, EXCLU de la marche du scan
         * (ADR 0212) : leur absence n'est jamais prouvable. La liste est
         * CLOSE et documentée (tout autre nom reste soumis à la preuve).
         */
        private val PREFIXES_GENERES: List<String> = listOf("Hilt_")

        /** Les suffixes des classes générées (Room `_Impl`, DataBinding `BindingImpl`). */
        private val SUFFIXES_GENERES: List<String> = listOf("_Impl", "BindingImpl")

        /** Le nom porte-t-il une CONVENTION DE SOURCE GÉNÉRÉE (fiche 035) ? */
        internal fun isNameGenerated(name: String): Boolean =
            PREFIXES_GENERES.any { name.startsWith(it) } || SUFFIXES_GENERES.any { name.endsWith(it) }

        /**
         * Le MIROIR INVERSE des types mappés (vague 2d — `java.lang.String`
         * → `kotlin.String`) : les maillons de chaîne lus du bytecode
         * portent des noms JVM, les clés d'extension de l'index des noms
         * KOTLIN — la consultation des extensions sur un maillon passe par
         * les DEUX.
         */
        internal val MAPPES_JVM_INVERSE: Map<String, String> =
            MAPPES_JVM.entries.associate { (kotlin, jvm) -> jvm to kotlin }

        /**
         * Les types mappés NUMÉRIQUES et booléens : leurs membres KOTLIN
         * (plus, inv, not…) ne vivent PAS dans le bytecode des classes
         * encadrantes — l'absence n'y est JAMAIS prouvable (sous-rapport
         * assumé, vague 2b — jamais un faux positif).
         */
        internal val MAPPES_NON_FIABLES: Set<String> = setOf(
            "kotlin.Int", "kotlin.Long", "kotlin.Short", "kotlin.Byte",
            "kotlin.Double", "kotlin.Float", "kotlin.Char", "kotlin.Boolean",
        )
    }
}

/**
 * Le nom EFFECTIF d'une directive d'import (l'alias s'il est écrit, sinon le
 * dernier segment du chemin) — l'extension conservatrice de la façade,
 * miroir du calcul des imports inutilisés de la session (fiche 049).
 */
private fun KtDirectiveImport.nameEffectif(): String? {
    alias()?.let { return it }
    val path = nameQualifie() ?: return null
    val segment = path.substringAfterLast('.')
    return segment.ifEmpty { null }
}

/**
 * Une proposition de complétion membre DÉTAILLÉE (étage 3 vague 3a —
 * fiche 045) : le nom, sa nature et son détail de présentation — la
 * matière interne du régime MEMBRE, convertie en
 * [jo.codeide.lsp.kotlin.api.PropositionKotlin] par le pipeline.
 *
 * @property nom le nom proposé (nu) ;
 * @property nature la nature de l'entité ;
 * @property detail le détail de présentation (type écrit, type du champ,
 * type de retour d'extension), `null` sans détail démontrable.
 */
internal class ProposalDetaillee(
    internal val name: String,
    internal val nature: NatureProposalKotlin,
    internal val detail: String?,
)
