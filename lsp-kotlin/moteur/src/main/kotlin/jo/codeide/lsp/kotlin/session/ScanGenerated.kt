// CodeIDE — scan DÉDIÉ post-build des racines GÉNÉRÉES (module :kotlin,
// vague V-E2 — ADR 0127 Option 1 : levée de l'exclusion H2, miroir Java
// 0021 R1 « généré réel > synthétique »). Code NEUF jjoblab (clean-room —
// le scan des SOURCES (ScanProjetParesseux, ADR 0212) EXCLUT `build/` :
// les racines générées vivent dans un scan SÉPARÉ, la priorité est la
// règle — une classe générée RÉELLE (KSP/KAPT : Room `*_Impl`, Hilt
// `Hilt_*`, Safe Args, Moshi) efface le groupe synthétique homonyme).
package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import jo.codeide.lsp.kotlin.parse.ParseurKotlin
import jo.codeide.lsp.kotlin.parse.kt.KtFile
import org.jetbrains.kotlin.kmp.lexer.KtTokens
import org.jetbrains.kotlin.kmp.parser.KtNodeTypes

/**
 * Une déclaration GÉNÉRÉE lue d'une racine `build/generated` : la matière
 * du scan post-build (V-E2) — les types et leurs membres, pour la
 * complétion, la navigation et le typage sur le code généré.
 *
 * @property nom le nom de la déclaration ;
 * @property uri l'uri du fichier généré ;
 * @property genre le genre (CLASS/OBJECT/ENUM…) ;
 * @property membres les membres déclarés (fonctions, propriétés) ;
 * @property supertypesEcrits la clause ÉCRITE (`: Comparable<…>` tronqué
 * au premier segment générique) ;
 * @property ligne la ligne (0-based) du NOM dans le fichier généré
 * (navigation vers le généré).
 */
internal class DeclarationGeneree internal constructor(
    internal val name: String,
    internal val uri: String,
    internal val kind: String,
    internal val members: List<MemberGenerated>,
    internal val supertypesEcrits: List<String>,
    internal val line: Int,
)

/**
 * Un membre généré (fonction ou propriété d'une classe générée).
 *
 * @property nom le nom du membre ;
 * @property genre le genre (`fun`/`val`/`var`) ;
 * @property typeRetour le type de retour ÉCRIT (`null` si absent) ;
 * @property parametres les noms des paramètres (arité, 0129) ;
 * @property estAbstrait le membre est abstrait (sans corps) ;
 */
internal class MemberGenerated internal constructor(
    internal val name: String,
    internal val kind: String,
    internal val typeResult: String?,
    internal val parameters: List<String>,
    internal val isAbstrait: Boolean,
)

/**
 * Le scan des racines GÉNÉRÉES `build/generated` (V-E2 — ADR 0127 : la
 * levée de H2, miroir Java 0021 R1). Les racines se DÉTECTENT par
 * convention AGP : sous chaque racine source du projet, le sous-arbre
 * `build/generated` (récursif) (KSP : `ksp/`, KAPT : `kapt/`, AGP : `generated/`)
 * porte les sources générées — LISIBLES SANS SYNC (le disque est la
 * source de vérité, miroir 0130).
 *
 * La PRIORITÉ est la règle (0021 R1) : une classe générée RÉELLE du scan
 * PRIME le groupe synthétique homonyme (la coupure
 * `ClassesSynthetiques`) et les conventions de nom muettes
 * (`estNomGenere`) : le nom `Hilt_MonApp`/`MonDao_Impl` RÉSOUT parce que
 * sa SOURCE existe — la convention ne rend plus MUET un nom dont la
 * source générée est LUE.
 *
 * Tolérance D3 : une racine illisible, un fichier non parsable sont
 * IGNORÉS (partiel honnête) ; l'absence de build (avant la première
 * génération) rend un snapshot VIDE — l'atout « avant build » du
 * synthétique meurt alors avec honnêteté (le synthétique n'est PAS
 * effacé sans preuve réelle).
 */
internal class ScanGenerated internal constructor() {

    /** Les déclarations par nom (la première gagne — ordre de marche trié). */
    @Volatile
    private var publiees: Map<String, DeclarationGeneree> = emptyMap()

    /** Les racines couvertes par le snapshot publié. */
    @Volatile
    private var rootsPubliees: Set<String> = emptySet()

    /** Le cache par fichier (mtime) — un fichier inchangé n'est jamais re-parsé. */
    private val cacheFiles = ConcurrentHashMap<String, Pair<Long, List<DeclarationGeneree>>>()

    /** Le parseur (sans état). */
    private val parseur = ParseurKotlin()

    /**
     * RE-PASSE les racines générées des racines sources données (détectées
     * par convention AGP : `build/generated` (récursif) sous chaque racine).
     *
     * @param racinesSources les racines sources du projet (le module et
     * ses dépendances — les mêmes que le scan des sources) ;
     * @return les déclarations générées (par nom, la première gagne).
     */
    internal fun repasser(rootsSources: List<String>): Map<String, DeclarationGeneree> {
        val rootsGenerated = rootsSources.flatMap(::rootsGeneratedOf).sorted()
        val carte = LinkedHashMap<String, DeclarationGeneree>()
        for (root in rootsGenerated) {
            val directory =
                try {
                    Paths.get(root)
                } catch (_: Exception) {
                    continue
                }
            if (!Files.isDirectory(directory)) continue
            val files =
                try {
                    Files.walk(directory).use { stream ->
                        stream.filter { f ->
                            Files.isRegularFile(f) && f.fileName.toString().endsWith(".kt")
                        }.sorted().toList()
                    }
                } catch (_: Exception) {
                    continue
                }
            for (file in files) {
                val key = file.toString()
                val mtime =
                    try {
                        Files.getLastModifiedTime(file).toMillis()
                    } catch (_: Exception) {
                        continue
                    }
                val enCache = cacheFiles[key]
                val declarations =
                    if (enCache != null && enCache.first == mtime) {
                        enCache.second
                    } else {
                        val lues = lireDeclarations(file)
                        cacheFiles[key] = Pair(mtime, lues)
                        lues
                    }
                for (declaration in declarations) {
                    if (declaration.name !in carte) carte[declaration.name] = declaration
                }
            }
        }
        // Purge : le cache ne garde que les vivants de la marche.
        cacheFiles.keys.retainAll(rootsGenerated.toSet())
        publiees = carte
        rootsPubliees = rootsGenerated.toSet()
        return carte
    }

    /**
     * Les déclarations générées publiées (sans re-passe — l'état servi).
     *
     * @return la carte nom → déclaration (VIDE avant la première passe).
     */
    internal fun published(): Map<String, DeclarationGeneree> = publiees

    /**
     * Les racines GÉNÉRÉES d'une racine source (convention AGP) : les
     * sous-arbres `build/generated` de la racine — recherche BORNÉE en
     * profondeur (la racine elle-même, puis ses sous-répertoires jusqu'au
     * `build` — jamais un parcours complet du disque) : `<racine>/build`,
     * `<racine>/build/generated`, et les `build` des parents jusqu'à la
     * racine du projet (convention Gradle multi-module).
     *
     * @param racineSource la racine source (module) ;
     * @return les répertoires générés LISIBLES (KSP `ksp/`, KAPT `kapt/`,
     * AGP `generated/` — le répertoire `build/generated` entier).
     */
    private fun rootsGeneratedOf(rootSource: String): List<String> {
        val roots = mutableListOf<String>()
        var current: Path? =
            try {
                Paths.get(rootSource)
            } catch (_: Exception) {
                return emptyList()
            }
        // La racine elle-même puis ses parents (le build Gradle est au
        // module OU à la racine du projet — convention multi-module).
        var counter = 0
        while (current != null && counter < 8) {
            val generated = current.resolve("build").resolve("generated")
            if (Files.isDirectory(generated)) {
                roots.add(generated.toString())
            }
            current = current.parent
            counter++
        }
        return roots
    }

    /**
     * Lit les déclarations de premier niveau d'un fichier GÉNÉRÉ
     * (tolérant : un fichier non parsable rend une liste VIDE).
     */
    private fun lireDeclarations(file: Path): List<DeclarationGeneree> {
        val text =
            try {
                Files.readString(file)
            } catch (_: Exception) {
                return emptyList()
            }
        val tree: KtFile =
            try {
                parseur.tree(text, file.toString().endsWith(".kts"))
            } catch (_: Exception) {
                return emptyList()
            }
        val uri = file.toUri().toString()
        val declarations = mutableListOf<DeclarationGeneree>()
        for (child in tree.node.children) {
            when (child.kind) {
                KtNodeTypes.CLASS, KtNodeTypes.OBJECT_DECLARATION -> {
                    val name = child.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                        ?: continue
                    declarations.add(
                        DeclarationGeneree(
                            name = name,
                            uri = uri,
                            kind = child.kind.toString(),
                            members = lireMembers(child),
                            supertypesEcrits = lireSupertypes(child),
                            line = compterLines(tree.source, child.start),
                        ),
                    )
                }
                KtNodeTypes.FUN -> {
                    // Une fonction de premier niveau générée (les factories
                    // KSP en produisent).
                    val name = child.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text
                        ?: continue
                    declarations.add(
                        DeclarationGeneree(
                            name = name,
                            uri = uri,
                            kind = "FUN",
                            members = emptyList(),
                            supertypesEcrits = emptyList(),
                            line = compterLines(tree.source, child.start),
                        ),
                    )
                }
                else -> Unit
            }
        }
        return declarations
    }

    /** Les membres déclarés d'une classe générée (fonctions, propriétés). */
    private fun lireMembers(classe: jo.codeide.lsp.kotlin.parse.NodeTree): List<MemberGenerated> {
        val members = mutableListOf<MemberGenerated>()
        val body = classe.children.firstOrNull { it.kind == KtNodeTypes.CLASS_BODY } ?: return members
        for (child in body.children) {
            when (child.kind) {
                KtNodeTypes.FUN -> {
                    val name = child.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text ?: continue
                    members.add(
                        MemberGenerated(
                            name = name,
                            kind = "fun",
                            typeResult = child.tokensPropres
                                .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text,
                            parameters = child.children
                                .filter { it.kind == KtNodeTypes.VALUE_PARAMETER_LIST }
                                .flatMap { list -> list.children }
                                .mapNotNull { param -> param.tokensPropres.firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text },
                            isAbstrait = child.children.none { it.kind == KtNodeTypes.BLOCK },
                        ),
                    )
                }
                KtNodeTypes.PROPERTY -> {
                    val name = child.tokensPropres
                        .firstOrNull { it.kind == KtTokens.IDENTIFIER }?.text ?: continue
                    members.add(
                        MemberGenerated(
                            name = name,
                            kind = if (child.tokensPropres.any { it.kind == KtTokens.VAL_KEYWORD }) "val" else "var",
                            typeResult = null,
                            parameters = emptyList(),
                            isAbstrait = child.tokensPropres.none { it.kind == KtTokens.EQ },
                        ),
                    )
                }
                else -> Unit
            }
        }
        return members
    }

    /** La clause de supertypes ÉCRITE d'une classe générée (premiers segments). */
    private fun lireSupertypes(classe: jo.codeide.lsp.kotlin.parse.NodeTree): List<String> {
        val clause = classe.children
            .firstOrNull { it.kind == KtNodeTypes.SUPER_TYPE_LIST } ?: return emptyList()
        return clause.children.mapNotNull { incoming ->
            incoming.tokensPropres
                .filter { it.kind == KtTokens.IDENTIFIER }
                .joinToString(".") { it.text }
                .ifEmpty { null }
        }
    }

    /** Le nombre de lignes (0-based) avant l'offset. */
    private fun compterLines(text: CharSequence, offset: Int): Int {
        var lines = 0
        for (index in 0 until offset.coerceAtMost(text.length)) {
            if (text[index] == '\n') lines++
        }
        return lines
    }
}
