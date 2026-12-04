package jo.codeide.lsp.java.completion

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import jo.codeide.lsp.java.classpath.EnvironmentNames
import jo.codeide.lsp.java.classpath.KindType
import jo.codeide.lsp.java.concurrency.EpochRemoved
import jo.codeide.lsp.java.IndexNames
import jo.codeide.lsp.java.internal.ItemCompletion
import jo.codeide.lsp.java.internal.MARKER_INACCESSIBLE
import jo.codeide.lsp.java.internal.MARKER_TYPEDEF
import jo.codeide.lsp.java.internal.ReadAst
import jo.codeide.lsp.java.internal.NatureItem
import jo.codeide.lsp.java.internal.PontEcj
import jo.codeide.lsp.java.internal.UnitsSource
import jo.codeide.lsp.java.androidproject.RepositoryRessources
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration
import org.eclipse.jdt.internal.compiler.lookup.FieldBinding
import org.eclipse.jdt.internal.compiler.lookup.MethodBinding
import org.eclipse.jdt.internal.compiler.lookup.ReferenceBinding
import org.eclipse.jdt.internal.compiler.lookup.TypeBinding

/**
 * Réponse de complétion (étage N2) : les items arrangés AVEC la publicité
 * honnête du total et le genre diagnostiqué (trace/banc de qualité).
 *
 * @property items les items ordonnés, plafonnés à l'affichage.
 * @property totalDisponible le nombre RÉEL de candidats correspondants.
 * @property genre le genre de contexte diagnostiqué au caret.
 */
public class ResponseCompletion(
    public val items: List<ItemCompletion>,
    public val totalAvailable: Int,
    public val kind: KindContext,
) {
    /** Vrai ssi la liste rendue a été raccourcie par le plafond. */
    public val tronquee: Boolean
        get() = totalAvailable > items.size
}

/**
 * Service de complétion & classement (étage N2 — PLAN-REECRITURE §4) :
 * le pipeline complet de la « capacité phare ».
 *
 * 1. **analyse** — sonde à chaud sur l'arbre original du cache (membre,
 *    référence de paquet), sinon classification par source marquée
 *    ([AnalyseurContexte]) ;
 * 2. **collecte** — les candidats du genre diagnostiqué : membres du
 *    récepteur, types visibles + traversée du classpath par préfixe
 *    (auto-import), règles d'or du filtre sous-paquetage (fiche 044),
 *    stubs d'override (fiche 007), noms dérivés du type, constantes
 *    d'enum, mots-clés en position de nom (fiche 008) ;
 * 3. **filtrage gradué** — [CorrespondanceGraduee] : le préfixe domine
 *    (bonus −200), la sous-chaîne n'est admise qu'à partir de 3 caractères ;
 * 4. **arrangement** — [ArrangementListe] : chaîne de peseurs (D8) + gel
 *    des têtes + plafond honnête de 120 items.
 *
 * Le service ne rend JAMAIS null et ne lève jamais : un contexte non
 * compris rend une liste VIDE honnête (fiche 035 — le contrat « jamais
 * null » qui corrigeait le « got 0 items » par NPE avalée).
 *
 * @param pontFournisseur le pont ecj du moteur (résolution marquée).
 * @param environnementFournisseur l'environnement de noms (annuaire).
 * @param arbreOriginal fournit l'arbre résolu de la source ORIGINALE
 *   (cache de parse) pour la sonde à chaud — null si indisponible.
 * @param chainePersonnalisee chaîne de classement de remplacement (BANC
 *   de qualité ADR 0016 : la baseline « naïve » est une chaîne
 *   alphabétique seule — null = chaîne standard D8 de l'étage).
 * @param estCoupe point de contrôle d'annulation fine (V-F1 — ADR 0029
 *   phase 1) : consulté aux bornes des boucles de COLLECTE (hiérarchies de
 *   membres, traversée de l'annuaire par préfixe) ; vrai ⇒ la collecte est
 *   coupée par [EpoqueRetiree] — le moteur vient d'être retiré par un swap
 *   de double-tampon et le résultat ne serait de toute façon pas livré.
 *   Défaut `{ false }` : jamais coupé (services construits hors moteur).
 * @param ressourcesFournisseur le référentiel de RESSOURCES Android (V-C3 —
 *   ADR 0026 (f) : littéraux `R.*` en position `@…Res` ; null = pas de
 *   contrat Android, le genre LITTÉRAL_RESSOURCE rend une liste VIDE
 *   honnête).
 * @param indexFournisseur l'index de noms PARTAGÉ (V-C3 — ADR 0026 (d) :
 *   3e invocation, types du PROJET entier avec import automatique ; null =
 *   moteur sans index, le 3e appel n'élargit pas — honnête).
 * @param compteur le compteur d'usage local OPT-IN (V-C3 — ADR 0026 (g) :
 *   fenêtre glissante, peseur D9 de la chaîne standard ; null = statistiques
 *   désactivées, défaut — vie privée).
 */
public class ServiceCompletion(
    private val pontProvider: () -> PontEcj,
    private val environmentProvider: () -> EnvironmentNames,
    private val treeOriginal: (String, String) -> CompilationUnitDeclaration?,
    private val chainPersonnalisee: ChainRanking? = null,
    private val isCut: () -> Boolean = { false },
    private val ressourcesProvider: () -> RepositoryRessources? = { null },
    private val indexProvider: () -> IndexNames? = { null },
    private val counter: CounterUsage? = null,
) {

    /** Chaîne de classement (statistique désactivée par défaut ; banc : remplaçable). */
    private val chain: ChainRanking = chainPersonnalisee ?: ChainRanking(counter)

    /** Arrangement (gel + trim honnête) — un par moteur. */
    private val arrangement: ArrangementList = ArrangementList(chain)

    /** Réinitialise le gel des têtes (banc ADR 0016 — scénarios indépendants). */
    internal fun resetFrozen() {
        arrangement.reset()
    }

    /** Analyseur de contexte (paresseux — lié au pont et à l'environnement). */
    private val analyzer: AnalyzerContext by lazy {
        AnalyzerContext(pontProvider(), environmentProvider())
    }

    /**
     * Complète au caret.
     *
     * V-A3 (retours appareil du 01/11/2026) : la complétion vit sous un
     * BUDGET D'HORLOGE (3 s par défaut, propriété
     * `jo.codeide.lsp.java.completion.budgetms`) — à l'expiration, les
     * boucles d'élargissement (imports statiques, projet) COUPENT et
     * livrent le PARTIEL honnête déjà collecté : sur l'appareil, un
     * classpath froid (android.jar ~40 000 entrées) faisait dépasser la
     * borne client de 5 s et figeait la file derrière le verrou de
     * compilation — un partiel vaut TOUJOURS mieux qu'un timeout.
     *
     * @param chemin chemin logique du document.
     * @param source le texte Java complet (null/vide : liste vide).
     * @param offset la position du caret.
     * @return la réponse (items + total + genre) — jamais nulle.
     */
    public fun completer(path: String, source: String?, offset: Int): ResponseCompletion {
        if (source.isNullOrEmpty()) return ResponseCompletion(emptyList(), 0, KindContext.UNKNOWN)
        placeBudget()
        return try {
            val context = analyzeContext(path, source, offset)
            // V-C3 (fiche C-08 D4) : compteur d'invocation par (document,
            // ancre, PRÉFIXE) — une frappe qui change le préfixe ROUVRE un
            // contexte (retombe à 1) ; la même position ré-invoquée élargit
            // (2e : inaccessibles marqués + statiques importables ; 3e : projet).
            val invocation = noterInvocation(keyInvocation(path, context))
            val candidates = collect(context, path, source, offset, invocation)
            var filters = filter(candidates, context.prefix)
            // V-C3 (ADR 0026 (b)) : CHAÎNE — seconde passe quand AUCUN
            // candidat direct type-compatible n'a survécu au préfixe : les
            // méthodes du récepteur retournant le type attendu en deux
            // sauts (`w.builder().text()`), budget borné.
            if (context.kind == KindContext.MEMBER &&
                context.unionAttendus.isNotEmpty() &&
                filters.none { it.compatibility == 0 }
            ) {
                filters = filters + filter(chainOf(context), context.prefix)
            }
            val key = keyOfFrozen(path, context)
            val response = arrangement.arranger(key, filters, ContextRanking(context.kind, context.prefix))
            // Gabarits (étage N7, fiche 029) : injection POST-arrangement —
            // la chaîne D8 et le gel des têtes restent intacts ; la clé
            // exacte domine, la clé partielle reste discrète.
            val items = jo.codeide.lsp.java.templates.ServiceTemplates.enrich(response.items, context, source, offset)
            // Auto-import (retours appareil du 31/10/2026, banc S06) : le
            // FQCN porté par l'item devient une ÉDITION D'INSERTION —
            // additionalTextEdits côté LSP, le geste Android Studio.
            val withImports = items.map { addEditImport(it, context, source) }
            ResponseCompletion(withImports, response.totalAvailable, context.kind)
        } catch (e: EpochRemoved) {
            // V-F1 (annulation fine) : la coupure d'époque TRAVERSE la
            // frontière du service — elle n'est pas un échec interne mais un
            // signal de rejeu pour le protocole d'époque de l'appelant ;
            // l'avaler ici reviendrait à livrer une liste VIDE (pire qu'une
            // réponse périmée) sur un moteur retiré.
            throw e
        } catch (_: Exception) {
            // Aucune autre levée ne franchit la frontière du service (fiche
            // 035) : un échec interne rend une liste vide honnête.
            ResponseCompletion(emptyList(), 0, KindContext.UNKNOWN)
        } finally {
            leverBudget()
        }
    }

    /**
     * Compteur d'invocations de complétion (V-C3 — fiche C-08 D4) : la clé
     * est (document, genre, ancre, préfixe) — mémoire BORNÉE (les 64
     * dernières ancres, LRU d'accès).
     */
    private val invocations = LinkedHashMap<String, Int>(16, 0.75f, true)

    /**
     * Verrou du périmètre ÉTAT de complétion (V-F2 — ADR 0010 schéma B :
     * verrou NOMMÉ, jamais de moniteur anonyme) : garde les compteurs
     * d'invocation et les MÉMOS (membres binaires, bindings) — chemins
     * SANS ecj, ils ne prennent jamais le verrou de compilation. Feuille
     * relative au périmètre compilation : jamais l'inverse.
     */
    private val lockState = java.util.concurrent.locks.ReentrantLock()

    /** Note et rend le NUMÉRO d'invocation courant de la clé (1, 2, 3…). */
    private fun noterInvocation(key: String): Int = lockState.withLock {
        val numero = (invocations[key] ?: 0) + 1
        invocations[key] = numero
        while (invocations.size > MAX_ANCRES_INVOCATION) {
            val iterator = invocations.entries.iterator()
            iterator.next()
            iterator.remove()
        }
        numero
    }

    /** La clé d'invocation : document + genre + ancre + PRÉFIXE (fiche C-08 D4). */
    private fun keyInvocation(path: String, context: ContextCompletion): String = buildString {
        append(path)
        append('|')
        append(context.kind.name)
        append('|')
        append(context.receiver ?: context.pkgTape ?: "")
        append('|')
        append(context.prefix)
    }

    /**
     * Point de contrôle d'annulation fine (V-F1 — ADR 0029 phase 1) : coupe
     * la collecte si l'époque du moteur a été retirée. Posé aux bornes des
     * boucles LONGUES (coût du contrôle : une lecture volatile) — les tris
     * bornés et les collections déjà en mémoire ne sont pas ponctués.
     */
    private fun pointOfControl() {
        if (isCut()) throw EpochRemoved()
    }

    /**
     * L'échéance du budget de complétion du FIL COURANT (V-A3) : les
     * complétions de fichiers DISTINCTS peuvent courir en parallèle sur
     * le petit pool (V-F2) — ThreadLocal, jamais un champ partagé.
     */
    private val deadlineBudget = ThreadLocal<Long?>()

    /** Pose le budget d'horloge de CETTE complétion (appelée à l'entrée). */
    private fun placeBudget() {
        deadlineBudget.set(System.nanoTime() + BUDGET_COMPLETION_MS * 1_000_000L)
    }

    /** Lève le budget du fil (appelée en finally — jamais de fuite). */
    private fun leverBudget() {
        deadlineBudget.remove()
    }

    /** Vrai ssi le budget de complétion du fil courant est ÉPUISÉ (V-A3). */
    private fun budgetDepasse(): Boolean {
        val deadline = deadlineBudget.get() ?: return false
        return System.nanoTime() > deadline
    }

    /** Analyse du contexte : sonde à chaud d'abord, classification marquée ensuite. */
    private fun analyzeContext(path: String, source: String, offset: Int): ContextCompletion {
        val tree = treeOriginal(path, source)
        val probe = analyzer.probe(tree, source, offset)
        if (probe != null) return probe
        return analyzer.analyze(path, source, offset)
    }

    /** Clé de gel : document + genre + ancre (le récepteur ou le paquet tapé). */
    private fun keyOfFrozen(path: String, context: ContextCompletion): String = buildString {
        append(path)
        append('|')
        append(context.kind.name)
        append('|')
        append(context.receiver ?: context.pkgTape ?: "")
    }

    // ------------------------------------------------------------------ //
    // Collecte par genre
    // ------------------------------------------------------------------ //

    /** Collecte les candidats bruts du contexte. */
    private fun collect(
        context: ContextCompletion,
        path: String,
        source: String,
        offset: Int,
        invocation: Int = 1,
    ): List<ItemCompletion> {
        return when (context.kind) {
            KindContext.MEMBER -> membersOf(context.typeReceiver, static = false, context, invocation)
            KindContext.MEMBER_STATIC -> membersStatic(context, invocation)
            KindContext.TYPE -> types(context)
            KindContext.NAME -> names(context, path, source, offset, invocation)
            KindContext.IMPORT -> subPkgs(context)
            KindContext.REFERENCE_PKG -> subPkgs(context)
            KindContext.BODY_CLASS -> bodyOfClass(context)
            KindContext.NAME_DECLARATION -> namesOfDeclaration(context)
            KindContext.CASE_LABEL -> constantesDEnum(context.typeAttendu) + constantesTypedef(context)
            KindContext.VALUE_ANNOTATION -> constantesDEnum(context.typeAttendu) + constantesTypedef(context)
            KindContext.TOP_LEVEL -> wordsKeysTopLevel() + stubsOfDeclaration(context)
            KindContext.LITERAL_RESSOURCE -> ressourcesOf(context)
            KindContext.UNKNOWN -> emptyList()
        }
    }

    /**
     * Un membre binaire brut du MÉMO : l'item + son type d'expression + son
     * niveau d'accès (l'épreuve d'accessibilité dépend du CONTEXTE d'appel,
     * elle ne se mémoïse pas).
     */
    private class MemberRaw(
        val item: ItemCompletion,
        val typeExpression: TypeBinding?,
        val level: LevelAcces,
        val levelDeclaring: ReferenceBinding?,
    )

    /** Niveau d'accès d'un membre (JLS 6.6 — épreuve par le contexte d'appel). */
    private enum class LevelAcces { PUBLIC, DEFAUT, PROTECTED, PRIVATE }

    /**
     * MÉMO des membres de types BINAIRES (V-C3 — reste consigné du PV
     * 1.6.0) : l'énumération paie le lazy-parsing du fichier de classe À
     * CHAQUE appel (mesuré 15–26 ms par appel pour 68 membres de
     * `java.lang.String`, 62–68 ms à froid) — les membres d'un type binaire
     * ne changent JAMAIS dans la vie d'un moteur, ils se mémoïsent par
     * IDENTITÉ de binding. Les types SOURCES ne s'y mémoïsent pas (leurs
     * membres bougent à l'édition).
     */
    private val memoMembers = java.util.IdentityHashMap<ReferenceBinding, HashMap<Int, List<MemberRaw>>>()

    /** Mémo des résolutions de bindings par FQCN (binaires seulement). */
    private val memoBindings = HashMap<String, ReferenceBinding?>()

    /**
     * Un membre STATIQUE IMPORTABLE brut du mémo : l'item + son type
     * d'expression (la compatibilité au type attendu se tamponne PAR APPEL).
     */
    private class StaticRaw(val item: ItemCompletion, val typeExpression: TypeBinding?)

    /**
     * Mémo des membres statiques par FQCN PORTEUR (2e appel, fiche C-08 D2) :
     * le panneau est borné mais l'énumération ne doit pas se REJOUER à
     * chaque invocation — un banc de charge qui ré-invoque la même ancre
     * des dizaines de fois (mesuré : régression du p95 CONCURRENT de la
     * diagnose voisine) doit payer UNE énumération, pas une par appel.
     * clé par porteur, vide = non résolvable (négatif mémoïsé).
     */
    private val memoStatic = HashMap<String, List<StaticRaw>>()

    /**
     * Membres du récepteur (fiche 020 : la hiérarchie complète est balayée) —
     * depuis V-C3 : compatibilité au TYPE ATTENDU tamponnée (fiche C-03),
     * accessibilité des membres éprouvée (fiche C-08 D1 : 1er appel =
     * accessibles seuls ; 2e = les inaccessibles s'ajoutent MARQUÉS), et
     * mémoïsation des types binaires.
     */
    private fun membersOf(
        type: TypeBinding?,
        static: Boolean,
        context: ContextCompletion? = null,
        invocation: Int = 1,
    ): List<ItemCompletion> {
        val reference = type as? ReferenceBinding ?: return emptyList()
        val attendus = context?.unionAttendus ?: emptyList()
        val raw = membersRaw(reference, static)
        return raw.mapNotNull { raw ->
            val accessible = isAccessible(raw.level, raw.levelDeclaring, context)
            if (!accessible && invocation < 2) return@mapNotNull null
            raw.item.copy(
                compatibility = TypeAttendu.compatibility(raw.typeExpression, attendus),
                degrade = !accessible,
                marker = if (!accessible) MARKER_INACCESSIBLE else raw.item.marker,
            )
        }
    }

    /** Les membres bruts (mémoïsés pour les types BINAIRES). */
    private fun membersRaw(reference: ReferenceBinding, static: Boolean): List<MemberRaw> {
        if (isBinary(reference)) {
            lockState.withLock {
                memoMembers[reference]?.get(keyMemo(static))?.let { return it }
            }
        }
        val raw = collectMembersRaw(reference, static)
        if (isBinary(reference)) {
            lockState.withLock {
                if (memoMembers.size >= MAX_TYPES_MEMO) memoMembers.clear() // borne : tout vider, un cache
                memoMembers.getOrPut(reference) { HashMap() }[keyMemo(static)] = raw
            }
        }
        return raw
    }

    /** Clé de mémo : statique × (1er ou 2e appel — le 2e inclut tout). */
    private fun keyMemo(static: Boolean): Int = if (static) 1 else 0

    /** Vrai ssi le binding vient d'un fichier de CLASSE (jrt/jar). */
    private fun isBinary(reference: ReferenceBinding): Boolean =
        reference is org.eclipse.jdt.internal.compiler.lookup.BinaryTypeBinding

    /** La collecte brute : hiérarchie complète, niveaux d'accès consignés. */
    private fun collectMembersRaw(reference: ReferenceBinding, static: Boolean): List<MemberRaw> {
        val items = mutableListOf<MemberRaw>()
        try {
            // La hiérarchie COMPLÈTE est balayée (fiche 020) : les méthodes
            // et champs hérités — jusqu'à Object — sont proposés. ecj ne le
            // fait PAS tout seul (`availableMethods` ne rend que les
            // DÉCLARÉES du type — constat du banc de qualité N2 : aucun
            // stub `toString()` sur un identifiant nu, `notify`/`wait`
            // absents des membres d'un String) ; la redéfinition la plus
            // DÉRIVÉE gagne (la collecte va du type vers les ancêtres et
            // le dédoublonnage garde la première occurrence).
            for (typeCurrent in TypeAttendu.hierarchyComplete(reference)) {
                pointOfControl() // V-F1 : coupure fine par ancêtre balayé
                for (field in fieldsOrInherited(typeCurrent)) {
                    if (static && !field.isStatic()) continue
                    if (!static && field.isStatic()) continue
                    items.add(
                        MemberRaw(
                            item = ItemCompletion(
                                label = String(field.name),
                                nature = NatureItem.FIELD,
                                detail = ReadAst.readable(field.type),
                            ),
                            typeExpression = try {
                                field.type
                            } catch (_: Exception) {
                                null
                            },
                            level = levelAcces(field.isPrivate(), field.isProtected(), field.isPublic()),
                            levelDeclaring = try {
                                field.declaringClass
                            } catch (_: Exception) {
                                null
                            },
                        ),
                    )
                }
                for (method in methodsOrHeritees(typeCurrent)) {
                    if (method.isConstructor()) continue
                    if (static && !method.isStatic()) continue
                    if (!static && method.isStatic()) continue
                    items.add(
                        MemberRaw(
                            item = ItemCompletion(
                                label = String(method.selector),
                                nature = NatureItem.METHOD,
                                detail = signature(method),
                            ),
                            typeExpression = try {
                                method.returnType
                            } catch (_: Exception) {
                                null
                            },
                            level = levelAcces(method.isPrivate(), method.isProtected(), method.isPublic()),
                            levelDeclaring = try {
                                method.declaringClass
                            } catch (_: Exception) {
                                null
                            },
                        ),
                    )
                }
            }
        } catch (e: EpochRemoved) {
            throw e // V-F1 : la coupure n'est pas un binding incomplet
        } catch (_: Exception) {
            // binding incomplet : ce qui a été collecté suffit
        }
        return items.distinctBy { it.item.label to it.item.nature }
    }

    /** Le niveau d'accès d'un membre par ses drapeaux ecj (défaut = aucun des trois). */
    private fun levelAcces(private: Boolean, protected: Boolean, publique: Boolean): LevelAcces = when {
        private -> LevelAcces.PRIVATE
        protected -> LevelAcces.PROTECTED
        publique -> LevelAcces.PUBLIC
        else -> LevelAcces.DEFAUT
    }

    /**
     * L'épreuve d'accessibilité (JLS 6.6, fiche C-08 D1) : public = partout ;
     * défaut = même paquet ; protégé = même paquet OU sous-type ; privé =
     * depuis le type déclarant (imbriqués compris). Sans type englobant
     * (sonde muette), seul le PUBLIC passe — honnête.
     */
    private fun isAccessible(level: LevelAcces, declaring: ReferenceBinding?, context: ContextCompletion?): Boolean {
        if (level == LevelAcces.PUBLIC || declaring == null) return true
        val pkg = context?.pkgCurrent
        val samePkg = pkg != null && try {
            String(declaring.qualifiedPackageName()) == pkg
        } catch (_: Exception) {
            false
        }
        if (level == LevelAcces.DEFAUT) return samePkg
        val englobant = context?.typeEnglobant
        if (englobant == null) return false
        if (level == LevelAcces.PRIVATE) return isInTheDeclaring(declaring, englobant)
        // protégé : même paquet OU sous-type
        return samePkg || isSubType(englobant, declaring)
    }

    /** Vrai ssi le type courant vit DANS le déclarant (imbriqué — accès privé). */
    private fun isInTheDeclaring(declaring: ReferenceBinding, current: ReferenceBinding): Boolean {
        var cursor: ReferenceBinding? = current
        var guard = 0
        while (cursor != null && guard++ < 16) {
            if (cursor === declaring) return true
            cursor = try {
                cursor.enclosingType()
            } catch (_: Exception) {
                null
            }
        }
        return false
    }

    /** Vrai ssi le candidat EST un sous-type (ou égal) au déclarant. */
    private fun isSubType(current: ReferenceBinding, declaring: ReferenceBinding): Boolean =
        TypeAttendu.hierarchyComplete(current).any { it === declaring }

    /** Champs DÉCLARÉS d'un type (défensif — liaison incomplète tolérée). */
    private fun fieldsOrInherited(type: ReferenceBinding): Array<org.eclipse.jdt.internal.compiler.lookup.FieldBinding> =
        try {
            type.availableFields() ?: emptyArray()
        } catch (_: Exception) {
            emptyArray()
        }

    /** Méthodes DÉCLARÉES d'un type (défensif — liaison incomplète tolérée). */
    private fun methodsOrHeritees(type: ReferenceBinding): Array<MethodBinding> =
        try {
            type.availableMethods() ?: emptyArray()
        } catch (_: Exception) {
            emptyArray()
        }

    /** Membres STATIQUES du qualifier de type (fiche 020 : jamais une méthode d'instance). */
    private fun membersStatic(context: ContextCompletion, invocation: Int = 1): List<ItemCompletion> {
        val fqcn = context.receiverFqcn ?: return emptyList()
        // Forme POINTÉE pour la sonde source : les imbriqués voyagent en
        // `$` côté FQCN (`com.example.monip.R$layout`) mais la source Java
        // de la sonde exige les points (`com.example.monip.R.layout`).
        val binding = bindingOfMemo(fqcn.replace('$', '.')) ?: return emptyList()
        return membersOf(binding, static = true, context, invocation)
    }

    /** Signature lisible d'une méthode (détail de l'item). */
    private fun signature(method: MethodBinding): String = buildString {
        append(ReadAst.readable(method.returnType) ?: "?")
        append(' ')
        append(String(method.selector))
        append('(')
        append((method.parameters ?: emptyArray()).joinToString(", ") { ReadAst.readable(it) ?: "?" })
        append(')')
    }

    /** Types proposés en position de TYPE (fiche 007/008/035). */
    private fun types(context: ContextCompletion): List<ItemCompletion> {
        val items = mutableListOf<ItemCompletion>()
        val visible = typesVisible(context)
        for ((nameSimple, fqcn) in visible) {
            items.add(itemType(nameSimple, fqcn, autoImport = null))
        }
        if (context.prefix.isNotEmpty()) {
            val registry = environmentProvider().registry
            for (entry in registry.typesPerPrefix(context.prefix, LIMIT_COLLECTE)) {
                pointOfControl() // V-F1 : coupure fine pendant la traversée du classpath
                if (visible.any { it.first == entry.nameSimple }) continue
                // Accessibilité (P6/G-004, vague V-A) : jamais de type non
                // public d'un AUTRE paquet proposé avec auto-import insoluble.
                if (!registry.isProposableForAutoImport(entry, context.pkgCurrent)) continue
                items.add(itemType(entry.nameSimple, entry.fqcn, autoImport = entry.fqcn))
            }
        }
        return filterGrammatically(items, context.filter)
    }

    /** Item de type (kind par genre binaire lu à la demande, marqueur annotation). */
    private fun itemType(nameSimple: String, fqcn: String, autoImport: String?): ItemCompletion {
        val kind = try {
            environmentProvider().registry.kindOf(fqcn)
        } catch (_: Exception) {
            null
        }
        val nature = when (kind) {
            KindType.INTERFACE -> NatureItem.INTERFACE
            KindType.ANNOTATION -> NatureItem.ANNOTATION
            else -> NatureItem.CLASSE
        }
        return ItemCompletion(
            label = nameSimple,
            nature = nature,
            detail = fqcn,
            autoImportFqn = autoImport,
        )
    }

    /** Types VISIBLES sans import : paquet courant, imports (exacts et `*`), java.lang. */
    private fun typesVisible(context: ContextCompletion): List<Pair<String, String>> {
        val registry = environmentProvider().registry
        val results = mutableMapOf<String, String>()
        context.pkgCurrent?.let { pkg ->
            // Même paquet : tout type direct est accessible (règle Java),
            // package-privé compris — aucun filtre d'accessibilité ici.
            for (entry in registry.typesDirects(pkg)) {
                pointOfControl() // V-F1 : coupure fine
                results[entry.nameSimple] = entry.fqcn
            }
        }
        for (fqcnImport in context.importsFqcn) {
            if (fqcnImport.endsWith(".*")) {
                val pkg = fqcnImport.removeSuffix(".*")
                // Balayage `import x.*` : seuls les types ACCESSIBLES sont
                // proposés (P6/G-004 — un package-privé d'un autre paquet
                // n'est pas joignable par l'import étoilé).
                for (entry in registry.typesDirects(pkg)) {
                    if (!registry.isProposableForAutoImport(entry, context.pkgCurrent)) continue
                    results[entry.nameSimple] = entry.fqcn
                }
            } else {
                // Import EXPLICIT du fichier : le nom est proposé tel quel
                // (miroir de l'intention écrite — l'accessibilité de
                // l'import écrit relève du diagnostic, pas de la complétion).
                val nameSimple = fqcnImport.substringAfterLast('.')
                results[nameSimple] = fqcnImport
            }
        }
        // java.lang est visible SANS import : seuls les types PUBLICS sont
        // réellement joignables depuis un paquet étranger (P6/G-004).
        for (entry in registry.typesDirects("java.lang")) {
            pointOfControl() // V-F1 : coupure fine
            if (!registry.isProposableForAutoImport(entry, context.pkgCurrent)) continue
            results[entry.nameSimple] = entry.fqcn
        }
        return results.map { (name, fqcn) -> name to fqcn }
    }

    /** Filtrage grammatical des types (fiche 007 : la position filtre le légal). */
    private fun filterGrammatically(items: List<ItemCompletion>, filter: FilterGrammatical?): List<ItemCompletion> {
        if (filter == null) return items
        val registry = environmentProvider().registry
        return items.filter { item ->
            val fqcn = item.autoImportFqn ?: item.detail ?: return@filter true
            val kind = try {
                registry.kindOf(fqcn)
            } catch (_: Exception) {
                null
            } ?: return@filter true
            val throwable = when (filter) {
                FilterGrammatical.THROWABLES_ONLY ->
                    try {
                        registry.isThrowable(fqcn)
                    } catch (_: Exception) {
                        false
                    }

                else -> false
            }
            when (filter) {
                FilterGrammatical.CLASSES_ONLY -> kind == KindType.CLASSE || kind == KindType.CLASS_ABSTRACT
                FilterGrammatical.INTERFACES_ONLY -> kind == KindType.INTERFACE
                FilterGrammatical.THROWABLES_ONLY -> throwable
                FilterGrammatical.INSTANCIABLES_ONLY -> kind == KindType.CLASSE
                FilterGrammatical.ANNOTATIONS_ONLY -> kind == KindType.ANNOTATION
                null -> true
            }
        }
    }

    /**
     * Complétion de NOM (fiche 008) : inventaire du fichier + types +
     * mots-clés — depuis V-C3, tamponnés de leur compatibilité au type
     * attendu (fiche C-03 S1/S2) et ÉLARGIS aux invocations successives
     * (fiche C-08 : 2e appel = imports STATIQUES ; 3e = types du PROJET
     * entier par l'index partagé, import automatique).
     */
    private fun names(
        context: ContextCompletion,
        path: String,
        source: String,
        offset: Int,
        invocation: Int = 1,
    ): List<ItemCompletion> {
        val items = mutableListOf<ItemCompletion>()
        items.addAll(types(context.copy(kind = KindContext.TYPE, filter = null)))
        // Inventaire du fichier : champs, méthodes, locales, paramètres (le
        // marqueur a résolu l'unité — l'inventaire se lit sur l'original).
        // V-C3 : chaque item construit sur un binding vivant est tamponné de
        // sa compatibilité au type attendu (S1 : la locale `String nom`
        // remonte, la locale `int age` descend — JAMAIS cachée).
        items.addAll(
            inventoryOriginal(path, source, offset) { type ->
                TypeAttendu.compatibility(type, context.unionAttendus)
            },
        )
        for (word in ReadAst.WORDS_KEYS) {
            items.add(ItemCompletion(word, NatureItem.WORD_KEY))
        }
        // V-C3 (fiche C-04 T1) : les constantes du TYPEDEF visé voyagent en
        // tête — même non importées (import statique à l'insertion).
        items.addAll(constantesTypedef(context))
        // V-C3 (fiche C-08 D2) : SECOND appel — membres STATIQUES importables
        // des types de l'unité (imports explicites, paquet courant, panneau
        // java.lang), avec édition d'import statique (insertion compilable).
        // V-A3 : sous budget — à l'expiration, le PARTIEL déjà collecté est
        // livré (les sondes de binding sont le chemin froid de l'appareil).
        if (invocation >= 2 && !budgetDepasse()) {
            items.addAll(importsStatic(context))
        }
        // V-C3 (fiche C-08 D3) : TROISIÈME appel — types du PROJET entier via
        // l'index partagé, import automatique (sans index : honnête, rien).
        // V-A3 : sous budget, même clause de partiel honnête.
        if (invocation >= 3 && !budgetDepasse()) {
            items.addAll(typesOfProject(context))
        }
        return items
    }

    /** Inventaire du fichier courant (complétion instantanée N1 réutilisée sur l'arbre original). */
    private fun inventoryOriginal(
        path: String,
        source: String,
        offset: Int,
        evaluator: (TypeBinding?) -> Int = { _ -> 1 },
    ): List<ItemCompletion> {
        val tree = treeOriginal(path, source) ?: return emptyList()
        return ReadAst.inventoryFile(tree, offset, evaluator)
    }

    /**
     * Règles d'or du filtre sous-paquetage (fiche 044) : segments ENFANTS
     * DIRECTS dédoublonnés (kind PAQUET, insertion du SEGMENT simple, détail
     * FQN) + types DIRECTS du paquet (jamais d'auto-import — règle 4).
     */
    private fun subPkgs(context: ContextCompletion): List<ItemCompletion> {
        val pkg = context.pkgTape ?: ""
        val registry = environmentProvider().registry
        val items = mutableListOf<ItemCompletion>()
        for (segment in registry.segmentsChildren(pkg)) {
            pointOfControl() // V-F1 : coupure fine
            val fqn = if (pkg.isEmpty()) segment else "$pkg.$segment"
            items.add(
                ItemCompletion(
                    label = segment,
                    nature = NatureItem.PKG,
                    textInsertion = segment,
                    detail = fqn,
                ),
            )
        }
        if (pkg.isNotEmpty()) {
            for (entry in registry.typesDirects(pkg)) {
                pointOfControl() // V-F1 : coupure fine
                items.add(itemType(entry.nameSimple, entry.fqcn, autoImport = null))
            }
        }
        return items
    }

    /** Stubs d'override en position de membre de classe (fiche 007). */
    private fun bodyOfClass(context: ContextCompletion): List<ItemCompletion> {
        val items = mutableListOf<ItemCompletion>()
        items.addAll(stubsOfDeclaration(context))
        // Les types restent proposés en corps de classe (déclarations imbriquées).
        items.addAll(types(context.copy(kind = KindContext.TYPE, filter = null)))
        return items
    }

    /**
     * Les STUBS d'override de TOUTE la hiérarchie du type englobant (fiche
     * 007) : le point même du stub est de redéfinir une méthode HÉRITÉE —
     * `toString()` sur `toStr|` ne vit dans aucune méthode déclarée du type
     * (constat du banc de qualité N2). La redéfinition la plus dérivée est
     * proposée (première occurrence du sélecteur dans le balayage).
     *
     * Partagé par CORPS_CLASSE et — depuis V-C3 (décision D7, M1/G-024) —
     * par la TÊTE de déclaration : les mots-clés `extends`/`implements` y
     * sont FUSIONNÉS aux stubs de la hiérarchie du type en cours.
     */
    private fun stubsOfDeclaration(context: ContextCompletion): List<ItemCompletion> {
        val items = mutableListOf<ItemCompletion>()
        val englobant = context.typeEnglobant ?: return items
        val vus = mutableSetOf<String>()
        try {
            for (typeCurrent in TypeAttendu.hierarchyComplete(englobant)) {
                pointOfControl() // V-F1 : coupure fine par ancêtre balayé
                for (method in methodsOrHeritees(typeCurrent)) {
                    if (method.isConstructor()) continue
                    if (method.isStatic()) continue
                    if (method.isPrivate()) continue
                    if (method.isFinal()) continue
                    // Le MARQUEUR de splice parse comme une méthode
                    // déclarée du type englobant quand le préfixe est
                    // vide en corps de classe — jamais un candidat.
                    if (String(method.selector) == AnalyzerContext.MARKER) continue
                    val name = String(method.selector)
                    if (name in vus) continue
                    vus.add(name)
                    items.add(stubOverride(method))
                }
            }
        } catch (e: EpochRemoved) {
            throw e // V-F1 : la coupure n'est pas une hiérarchie incomplète
        } catch (_: Exception) {
            // hiérarchie incomplète : les stubs déjà collectés suffisent
        }
        return items
    }

    /** Construit le snippet de stub d'override (fiche 007 : `$0` final obligatoire). */
    private fun stubOverride(method: MethodBinding): ItemCompletion {
        val name = String(method.selector)
        val result = ReadAst.readable(method.returnType) ?: "void"
        val parameters = (method.parameters ?: emptyArray()).joinToString(", ") { ReadAst.readable(it) ?: "?" }
        val isInterface = try {
            method.declaringClass?.isInterface() == true
        } catch (_: Exception) {
            false
        }
        val body = if (isInterface) {
            "throw new UnsupportedOperationException();"
        } else {
            "super.$name();"
        }
        val insertion = buildString {
            append("@Override\n")
            append("public ")
            append(if (result == "void") "void" else result)
            append(' ')
            append(name)
            append('(')
            append(parameters)
            append(") {\n    ")
            append(body)
            append("\n    $0\n}")
        }
        return ItemCompletion(
            label = "$name($parameters)",
            nature = NatureItem.EXTRACTED,
            textInsertion = insertion,
            detail = signature(method),
            extracted = true,
        )
    }

    /** Noms dérivés du type déclarant (fiche 007 : lowerFirst complet + suffixe court). */
    private fun namesOfDeclaration(context: ContextCompletion): List<ItemCompletion> {
        val type = context.typeAttendu ?: return emptyList()
        val readable = ReadAst.readable(type) ?: return emptyList()
        val nameSimple = readable.substringAfterLast('.').substringAfterLast('$')
        if (nameSimple.isEmpty() || !nameSimple[0].isJavaIdentifierStart()) return emptyList()
        val complet = nameSimple.replaceFirstChar { it.lowercaseChar() }
        val words = couperCamel(nameSimple)
        val court = words.last().replaceFirstChar { it.lowercaseChar() }
        val suggestions = linkedSetOf(complet)
        if (words.size > 1) suggestions.add(court)
        return suggestions.map { ItemCompletion(it, NatureItem.VARIABLE) }
    }

    /** Découpe camel-case (`HttpClient` → `Http` + `Client`). */
    private fun couperCamel(name: String): List<String> {
        val words = mutableListOf<String>()
        val current = StringBuilder()
        for (caractere in name) {
            if (current.isNotEmpty() && caractere.isUpperCase()) {
                words.add(current.toString())
                current.setLength(0)
            }
            current.append(caractere)
        }
        if (current.isNotEmpty()) words.add(current.toString())
        return words
    }

    /**
     * Mots-clés de déclaration en position de TOP LEVEL (v1.1.6 — l'écart
     * consigné INTEGRATION-CODEIDE §13.4) : la frappe du MOT-CLÉ lui-même
     * (`i|`, `im|`, `import|` avant l'espace) propose les mots-clés légaux
     * hors de tout corps de type, exactement le popup d'Android Studio —
     * les positions spécialisées (clause `extends`, annotation, import
     * APRÈS l'espace) restent capturées par la classification marquée et
     * n'atteignent JAMAIS cette collecte.
     */
    private fun wordsKeysTopLevel(): List<ItemCompletion> =
        WORDS_KEYS_TOP_LEVEL.map { ItemCompletion(it, NatureItem.WORD_KEY) }

    // ------------------------------------------------------------------ //
    // V-C3 — typedef, ressources, chaîne, second/troisième appel
    // ------------------------------------------------------------------ //

    /**
     * Les CONSTANTES du typedef visé (fiche C-04 T1/T2/T3) : proposées en
     * TÊTE (marqueur `typedef`, compatibilité dominante) — l'insertion est le
     * nom SIMPLE, l'import STATIQUE du type déclarant voyage en édition
     * additionnelle quand le nom n'y est pas visible (P6 : insertion
     * compilable).
     */
    private fun constantesTypedef(context: ContextCompletion): List<ItemCompletion> {
        val typedef = context.typedef ?: return emptyList()
        if (typedef.constantes.isEmpty()) return emptyList()
        return typedef.constantes.map { constante ->
            val qualifiee = constante.insertion != constante.name
            ItemCompletion(
                label = constante.name,
                nature = NatureItem.FIELD,
                textInsertion = constante.insertion,
                detail = if (typedef.typeDeclaring.isNotEmpty()) "${typedef.typeDeclaring}.${constante.name}" else constante.name,
                marker = MARKER_TYPEDEF,
                compatibility = 0,
                importStaticFqn = if (qualifiee) {
                    null // forme QUALIFIÉE : compilable telle quelle (P6), aucun import
                } else {
                    importStaticTypedef(typedef.typeDeclaring, constante.name, context)
                },
            )
        }
    }

    /**
     * L'import statique d'une constante typedef : exigé dès que le type
     * déclarant n'est PAS le type englobant du caret (un champ statique
     * d'une AUTRE classe ne se voit pas sans import, même paquet — JLS 6.5).
     */
    private fun importStaticTypedef(typeDeclaring: String, constante: String, context: ContextCompletion): String? {
        if (typeDeclaring.isEmpty()) return null
        val englobant = try {
            context.typeEnglobant?.readableName()?.let { String(it) }
        } catch (_: Exception) {
            null
        }
        if (englobant != null && englobant == typeDeclaring) return null
        return "$typeDeclaring.$constante"
    }

    /**
     * Les NOMS de ressources du type attendu (ADR 0026 (f), B11) : depuis le
     * RÉFÉRENTIEL du module (ADR 0020 — jamais d'invention) ; le détail
     * `R.<type>.<nom>` porte la forme qualifiée, le client insère le nom.
     */
    private fun ressourcesOf(context: ContextCompletion): List<ItemCompletion> {
        val type = context.typeRessource ?: return emptyList()
        val repository = try {
            ressourcesProvider()
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        return try {
            repository.names(type).map { name ->
                ItemCompletion(
                    label = name,
                    nature = NatureItem.FIELD,
                    detail = "R.$type.$name",
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * La CHAÎNE de complétion (ADR 0026 (b), fiche C-03 note) : les méthodes
     * du récepteur retournant le type attendu en DEUX sauts — `m1().m2()` où
     * m2 retourne un type compatible. Budgets bornés (premier niveau, items).
     */
    private fun chainOf(context: ContextCompletion): List<ItemCompletion> {
        val reference = context.typeReceiver as? ReferenceBinding ?: return emptyList()
        val attendus = context.unionAttendus
        val items = mutableListOf<ItemCompletion>()
        val vus = HashSet<String>()
        var firstLevel = 0
        try {
            for (typeCurrent in TypeAttendu.hierarchyComplete(reference)) {
                pointOfControl()
                for (m1 in TypeAttendu.methodsDeclarees(typeCurrent)) {
                    if (items.size >= BUDGET_CHAINS) return items
                    if (m1.isConstructor() || m1.isStatic() || m1.isPrivate()) continue
                    if (++firstLevel > BUDGET_CHAINS_FIRST_LEVEL) return items
                    val retour1 = try {
                        m1.returnType
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    if (TypeAttendu.compatibility(retour1, attendus) == 0) continue // compatible direct : pas une chaîne
                    if (retour1 is TypeBinding && "void" == String(retour1.readableName())) continue
                    val intermediary = retour1 as? ReferenceBinding ?: continue
                    for (typeMilieu in TypeAttendu.hierarchyComplete(intermediary)) {
                        for (m2 in TypeAttendu.methodsDeclarees(typeMilieu)) {
                            if (m2.isConstructor() || m2.isStatic() || m2.isPrivate()) continue
                            val retour2 = try {
                                m2.returnType
                            } catch (_: Exception) {
                                null
                            } ?: continue
                            if (TypeAttendu.compatibility(retour2, attendus) != 0) continue
                            val label = "${String(m1.selector)}().${String(m2.selector)}()"
                            if (!vus.add(label)) continue
                            items.add(
                                ItemCompletion(
                                    label = label,
                                    nature = NatureItem.METHOD,
                                    textInsertion = label,
                                    detail = "${String(m1.selector)}() → ${ReadAst.readable(retour1) ?: "?"}, ${String(m2.selector)}() → attendu",
                                    compatibility = 0,
                                ),
                            )
                            if (items.size >= BUDGET_CHAINS) return items
                        }
                    }
                }
            }
        } catch (e: EpochRemoved) {
            throw e
        } catch (_: Exception) {
            // bindings incomplets : les chaînes déjà collectées suffisent
        }
        return items
    }

    /**
     * Les membres STATIQUES IMPORTABLES du second appel (fiche C-08 D2) :
     * énumérés depuis les types EXPLICITEMENT importés par l'unité, les types
     * du PAQUET COURANT et le PANNEAU java.lang des porteurs statiques —
     * l'énumération binaire est mémoïsée (le reste consigné du PV 1.6.0).
     * Chaque item porte `importStatiqueFqn` : l'édition d'insertion
     * `import static …;` garantit une insertion COMPILABLE (P6).
     */
    private fun importsStatic(context: ContextCompletion): List<ItemCompletion> {
        if (context.prefix.isEmpty()) return emptyList() // sans préfixe : bruit, honnête
        val items = mutableListOf<ItemCompletion>()
        val holders = mutableListOf<String>()
        context.importsFqcn.asSequence().filter { !it.endsWith(".*") }.take(MAX_TYPES_STATIC).forEach { holders.add(it) }
        PANNEAU_JAVA_LANG.forEach { holders.add(it) }
        try {
            context.pkgCurrent?.let { pkg ->
                for (entry in environmentProvider().registry.typesDirects(pkg).take(4)) {
                    holders.add(entry.fqcn)
                }
            }
        } catch (_: Exception) {
            // annuaire indisponible : le panneau suffit
        }
        for (fqcn in holders.distinct().take(2 * MAX_TYPES_STATIC)) {
            pointOfControl()
            if (budgetDepasse()) break // V-A3 : partiel honnête, jamais un figage
            for (raw in staticRaw(fqcn)) {
                items.add(
                    raw.item.copy(
                        compatibility = TypeAttendu.compatibility(raw.typeExpression, context.unionAttendus),
                    ),
                )
            }
        }
        return items
    }

    /**
     * Les membres STATIQUES PUBLICS d'un porteur — MÉMOÏSÉS par FQCN (voir
     * [memoStatiques]) : l'énumération ne se paie qu'une fois par porteur
     * et par moteur, la compatibilité au type attendu reste PAR APPEL.
     */
    private fun staticRaw(fqcn: String): List<StaticRaw> {
        lockState.withLock {
            memoStatic[fqcn]?.let { return it }
        }
        val raw = mutableListOf<StaticRaw>()
        val binding = try {
            bindingOfMemo(fqcn)
        } catch (_: Exception) {
            null
        }
        if (binding != null) {
            try {
                for (field in fieldsOrInherited(binding)) {
                    if (!field.isStatic() || !field.isPublic()) continue
                    raw.add(
                        StaticRaw(
                            item = ItemCompletion(
                                label = String(field.name),
                                nature = NatureItem.FIELD,
                                detail = fqcn,
                                importStaticFqn = "$fqcn.${String(field.name)}",
                            ),
                            typeExpression = try {
                                field.type
                            } catch (_: Exception) {
                                null
                            },
                        ),
                    )
                }
                for (method in methodsOrHeritees(binding)) {
                    if (method.isConstructor() || !method.isStatic() || !method.isPublic()) continue
                    raw.add(
                        StaticRaw(
                            item = ItemCompletion(
                                label = String(method.selector),
                                nature = NatureItem.METHOD,
                                detail = signature(method),
                                importStaticFqn = "$fqcn.${String(method.selector)}",
                            ),
                            typeExpression = try {
                                method.returnType
                            } catch (_: Exception) {
                                null
                            },
                        ),
                    )
                }
            } catch (_: Exception) {
                // binding fautif : ce qui a été collecté suffit
            }
        }
        lockState.withLock {
            if (memoStatic.size >= MAX_TYPES_MEMO) memoStatic.clear()
            memoStatic[fqcn] = raw
        }
        return raw
    }

    /**
     * Les types du PROJET ENTIER au TROISIÈME appel (fiche C-08 D3) : par
     * l'index de noms PARTAGÉ (CIDX), avec import automatique — en SUS des
     * types du classpath déjà proposés au premier appel (dédoublonnés).
     */
    private fun typesOfProject(context: ContextCompletion): List<ItemCompletion> {
        if (context.prefix.isEmpty()) return emptyList()
        val index = try {
            indexProvider()
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val dejaOffered = try {
            environmentProvider().registry.typesPerPrefix(context.prefix, LIMIT_COLLECTE)
                .map { it.fqcn }.toHashSet()
        } catch (_: Exception) {
            hashSetOf()
        }
        val items = mutableListOf<ItemCompletion>()
        try {
            for (name in index.namesPerPrefix(context.prefix, LIMIT_COLLECTE)) {
                pointOfControl()
                for (fqcn in index.fqnsForSimpleName(name)) {
                    if (fqcn in dejaOffered) continue
                    if (fqcn.contains('$')) continue // imbriqué : jamais importé directement
                    items.add(itemType(name, fqcn, autoImport = fqcn))
                }
            }
        } catch (_: Exception) {
            // index indisponible : honnête, rien
        }
        return items
    }

    /**
     * Résolution de binding par FQCN (passe dédiée) — MÉMOÏSÉE pour les
     * types BINAIRES (le reste consigné du PV 1.6.0 : 15–26 ms par appel).
     */
    private fun bindingOfMemo(fqcn: String): ReferenceBinding? {
        lockState.withLock {
            if (memoBindings.containsKey(fqcn)) return memoBindings[fqcn]
        }
        val binding = bindingOf(fqcn)
        if (binding != null && isBinary(binding)) {
            lockState.withLock {
                if (memoBindings.size >= MAX_TYPES_MEMO) memoBindings.clear()
                memoBindings[fqcn] = binding
            }
        }
        return binding
    }

    /** Constantes d'un enum (fiche 007 : labels de switch, valeurs d'annotation — kind ENUM). */
    private fun constantesDEnum(type: TypeBinding?): List<ItemCompletion> {
        val reference = type as? ReferenceBinding ?: return emptyList()
        val items = mutableListOf<ItemCompletion>()
        try {
            for (field in reference.fields() ?: emptyArray()) {
                val name = String(field.name)
                if (name.startsWith("$")) continue
                // Une constante d'enum a le TYPE de l'enum lui-même (les
                // tableaux synthétiques $VALUES sont écartés par le test type).
                if (field.type != reference) continue
                items.add(ItemCompletion(name, NatureItem.CONSTANTE_ENUM))
            }
        } catch (_: Exception) {
            // enum binaire fautif : repli par lecture du fichier de classe
            val fqcn = ReadAst.readable(reference)
            if (fqcn != null) {
                for (name in environmentProvider().registry.constantesEnum(fqcn)) {
                    items.add(ItemCompletion(name, NatureItem.CONSTANTE_ENUM))
                }
            }
        }
        if (items.isEmpty()) {
            val fqcn = ReadAst.readable(reference)
            if (fqcn != null) {
                for (name in environmentProvider().registry.constantesEnum(fqcn)) {
                    items.add(ItemCompletion(name, NatureItem.CONSTANTE_ENUM))
                }
            }
        }
        return items
    }

    // ------------------------------------------------------------------ //
    // Auto-import des types proposés
    // ------------------------------------------------------------------ //

    /**
     * L'édition d'INSERTION d'import d'un item d'auto-import (banc S06) :
     * un item portant [ItemCompletion.autoImportFqn] reçoit une édition
     * `import <fqn>;\n` posée au POINT D'INSERTION des imports de l'unité —
     * le client LSP l'applique comme `additionalTextEdits` au moment de la
     * SÉLECTION (jamais avant), le geste exact d'Android Studio.
     *
     * Depuis V-C3, un item portant [ItemCompletion.importStatiqueFqn] reçoit
     * de même une édition `import static <fqn>;\n` (imports statiques du
     * SECOND appel, fiche C-08 D2 ; constantes typedef non visibles, fiche
     * C-04 T1) — l'insertion reste COMPILABLE (P6).
     *
     * Aucune édition quand l'import est INUTILE : déjà présent (exact ou
     * `.*`), type du PAQUET COURANT, ou `java.lang` — les mêmes règles de
     * visibilité que [typesVisibles].
     *
     * @param item l'item candidate.
     * @param contexte le contexte (imports + paquet courant de l'unité).
     * @param source la source du document.
     * @return l'item complété de son édition, ou l'item intact.
     */
    private fun addEditImport(
        item: ItemCompletion,
        context: ContextCompletion,
        source: String,
    ): ItemCompletion {
        val static = item.importStaticFqn
        val fqn = item.autoImportFqn ?: static ?: return item
        if (fqn.contains('$')) return item // imbriqué : jamais importé directement
        if (static != null) {
            // Import STATIQUE : inutile si déjà présent (exact ou `.*` du porteur).
            for (imported in context.importsStaticFqcn) {
                if (imported == static) return item
                if (imported.endsWith(".*") && static.startsWith(imported.removeSuffix(".*") + ".")) return item
            }
            val insertion = pointInsertionImport(source)
            val edit = jo.codeide.lsp.java.tools.EditText(
                offset = insertion,
                length = 0,
                text = "import static $static;\n",
            )
            return item.copy(editsAdditional = item.editsAdditional + edit)
        }
        val pkgType = fqn.substringBeforeLast('.')
        if (pkgType == context.pkgCurrent) return item
        if (pkgType == "java.lang") return item
        for (imported in context.importsFqcn) {
            if (imported == fqn) return item
            if (imported.endsWith(".*") && fqn.startsWith(imported.removeSuffix(".*") + ".")) return item
        }
        val insertion = pointInsertionImport(source)
        val edit = jo.codeide.lsp.java.tools.EditText(
            offset = insertion,
            length = 0,
            text = "import $fqn;\n",
        )
        return item.copy(editsAdditional = item.editsAdditional + edit)
    }

    /**
     * Le point d'insertion d'un import dans l'unité : après le DERNIER
     * import existant, sinon après la déclaration de paquet, sinon au début
     * (balayage ligne à ligne — les lignes `import` incomplètes de la frappe
     * compte aussi : l'insertion reste un import valide à sa suite).
     *
     * @param source la source du document.
     * @return l'offset d'insertion (toujours dans les bornes).
     */
    private fun pointInsertionImport(source: String): Int {
        var position = 0
        var point = 0
        for (line in source.lineSequence()) {
            val primer = line.trimStart()
            if (primer.startsWith("package ") || primer.startsWith("import ") || primer.startsWith("import\t")) {
                if (primer.startsWith("package ") && !primer.contains(';')) {
                    position += line.length + 1
                    continue
                }
                point = position + line.length + 1
            }
            position += line.length + 1
        }
        return point.coerceAtMost(source.length)
    }

    // ------------------------------------------------------------------ //
    // Filtrage gradué et divers
    // ------------------------------------------------------------------ //

    /** Filtre les candidats par correspondance graduée au préfixe (le grade voyage sur l'item).
     *
     * Le MARQUEUR de splice ([AnalyseurContexte.MARQUEUR]) n'est JAMAIS un
     * candidat légitime : quand le marqueur parse comme une DÉCLARATION
     * (corps de classe, préfixe vide — banc S13a du 31/10/2026), il entrait
     * dans l'inventaire des membres déclarés et fuitait dans la liste rendue
     * (`__codeide_completion__()` visible par l'utilisateur). Il est écarté
     * ICI, au dernier rempart avant l'arrangement — quelle que soit sa
     * source de collecte. */
    private fun filter(candidates: List<ItemCompletion>, prefix: String): List<ItemCompletion> =
        candidates.asSequence()
            .filter { it.label != AnalyzerContext.MARKER }
            .mapNotNull { item ->
                val grade = MappingGraduated.grade(prefix, item.label)
                if (grade == GradeMapping.NONE) return@mapNotNull null
                item.copy(mapping = grade)
            }
            .toList()

    /** Résout le binding d'un FQCN (passe dédiée — qualifiers statiques). */
    private fun bindingOf(fqcn: String): ReferenceBinding? {
        return try {
            val source = "class __Sonde__ { void m() { $fqcn x = null; } }"
            val response = pontProvider().resolve(
                UnitsSource.EnMemory("/__sonde__.java", source),
                generateCode = false,
            )
            var result: ReferenceBinding? = null
            val collector = object : ReadAst.VisitorResilient() {
                override fun visitLocale(node: org.eclipse.jdt.internal.compiler.ast.LocalDeclaration, scope: org.eclipse.jdt.internal.compiler.lookup.BlockScope?): Boolean {
                    result = node.type?.resolvedType as? ReferenceBinding
                    return true
                }
            }
            response.tree?.traverse(collector, response.tree?.scope)
            result
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        /** Borne de la traversée du classpath par préfixe (le plafond d'affichage est en aval). */
        private const val LIMIT_COLLECTE: Int = 800

        /**
         * Budget d'horloge d'une complétion en MILLISECONDES (V-A3 — retours
         * appareil du 01/11/2026) : 3 s par défaut, SOUS la borne client de
         * 5 s — à l'expiration les boucles d'élargissement coupent et le
         * PARTIEL collecté est livré. Propriété
         * `jo.codeide.lsp.java.completion.budgetms` (bornée 200..60 000) ;
         * `0` ne sert rien : la borne basse est 200 ms.
         */
        private val BUDGET_COMPLETION_MS: Long =
            System.getProperty("jo.codeide.lsp.java.completion.budgetms")?.toLongOrNull()
                ?.coerceIn(200L, 60_000L) ?: 3_000L

        /** Ancres d'invocation retenues (fiche C-08 D4 — mémoire bornée). */
        private const val MAX_ANCRES_INVOCATION: Int = 64

        /** Types BINAIRES mémoïsés (membres + bindings — reste consigné PV 1.6.0). */
        private const val MAX_TYPES_MEMO: Int = 128

        /** Budget d'items de la CHAÎNE (ADR 0026 (b)). */
        private const val BUDGET_CHAINS: Int = 12

        /** Budget de méthodes du PREMIER NIVEAU de la chaîne. */
        private const val BUDGET_CHAINS_FIRST_LEVEL: Int = 40

        /** Types porteurs énumérés pour les imports STATIQUES (fiche C-08 D2). */
        private const val MAX_TYPES_STATIC: Int = 6

        /**
         * PANNEAU java.lang des porteurs statiques (fiche C-08 D2 — l'exemple
         * de la fiche est `Math.asin`) : les types VISIBLES SANS IMPORT dont
         * les membres statiques sont les plus couramment importés
         * statiquement. Documenté (USAGE §7.21) : le panneau est borné par
         * construction (latence du 2e appel), l'énumération est mémoïsée.
         */
        private val PANNEAU_JAVA_LANG: List<String> = listOf(
            "java.lang.Math",
            "java.lang.System",
            "java.lang.Objects",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Double",
            "java.lang.Boolean",
            "java.lang.Character",
            "java.lang.Short",
            "java.lang.Byte",
            "java.lang.Float",
            "java.lang.StrictMath",
        )

        /**
         * Mots-clés légaux en position de TOP LEVEL (hors de tout corps de
         * type) — déclarations de types, modificateurs de déclaration de
         * type ET mots-clés de tête de déclaration (`extends`,
         * `implements`, `permits` : la tête d'une déclaration vit à
         * profondeur d'accolades zéro — `class Foo e|` doit proposer
         * `extends`). `non-sealed` n'est pas un identifiant simple : absent.
         * Les modificateurs de MEMBRES (transient, volatile, synchronized,
         * native) y sont illégaux : absents.
         */
        private val WORDS_KEYS_TOP_LEVEL: List<String> = listOf(
            "package", "import", "public", "private", "protected",
            "static", "final", "abstract", "strictfp", "sealed",
            "class", "interface", "enum", "record",
            "extends", "implements", "permits",
        )
    }
}
