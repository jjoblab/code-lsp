// CodeIDE — décodeur des métadonnées Kotlin (module :kotlin, zone
// classpath — REPRISE VOIE C, manifeste lsp-kotlin/docs/PROVENANCE-REPRISE-KOTLIN.md
// §3 R4). Origine : codeide-lsp
// lsp/kotlin/src/main/kotlin/jo/lspkotlin/classpath/DecodeurMetadonnees.kt
// @ bc11253 (auteur jjoblab, dépôt propriétaire) — contrôle R9.4 PASSÉ
// (en-têtes sans mention tierce ; re-contrôle au moment de la copie,
// vague 1d). Adaptations de câblage SEULEMENT : paquet
// jo.codeide.lsp.kotlin.classpath, imports retéléphonés vers le SPI
// (`api.KindEntreeKotlin`) et le modèle neuf (`index.AppelableKotlin`) —
// le corps est repris tel quel.
package jo.codeide.lsp.kotlin.classpath

import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.index.CallableKotlin
import jo.codeide.lsp.kotlin.index.KindCallable
import jo.codeide.lsp.kotlin.index.ParameterCallable
import kotlin.metadata.visibility
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmFunction
import kotlin.metadata.KmPackage
import kotlin.metadata.KmProperty
import kotlin.metadata.KmType
import kotlin.metadata.KmTypeAlias
import kotlin.metadata.KmTypeParameter
import kotlin.metadata.Visibility
import kotlin.metadata.jvm.KotlinClassMetadata
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Décodeur des métadonnées Kotlin d'une entrée de classpath (K3,
 * LSP_KOTLIN.md §4.1 « classpath », §4.2 : « @Metadata décodée seulement
 * pour les jars qui ont un module Kotlin — saut des autres sans décoder
 * une seule classe »).
 *
 * Entrée : jar OU AAR (les jars internes classes.jar et ceux de libs
 * sont parcourus en mémoire — ZipInputStream, aucune extraction sur
 * disque, ADR 0111 §10 pour l'esprit). Sortie : les APPELABLES de
 * premier niveau (fonctions/propriétés, extensions comprises) ET les
 * TYPEALIAS publics (rejeu §4 du rapport faux positifs, étape B —
 * genre [GenreAppelable.ALIAS], cible rendue en type de retour) —
 * les membres de classes restent dans la vue JVM de l'hôte (D4).
 *
 * Porte Kotlin : l'entrée zip doit porter un fichier .kotlin_module sous META-INF
 * — un jar Java saute ENTIER (zéro classe décodée, coût constant).
 *
 * Tolérant (D3) : toute classe illisible/métadonnée incohérente est
 * IGNORÉE (readLenient + garde) — l'index est PARTIEL honnête, jamais
 * faux ; l'entrée absente rend une liste vide.
 *
 * Exemption detekt ciblée (règle 16) : TooManyFunctions (jar/AAR/
 * classe/métadonnée + fonctions/propriétés = le pipeline du décodage)
 * et NestedBlockDepth (decoderAar : AAR → jars internes → entrées —
 * trois niveaux de conteneurs PAR CONCEPTION, précédent AnalyseurClass-
 * pathSysteme d':lsp:index).
 */
@Suppress("TooManyFunctions", "NestedBlockDepth", "ReturnCount")
internal object DecodeurMetadonnees {
    /**
     * Décode tous les appelables de premier niveau d'une entrée.
     *
     * @param fichier jar ou AAR sur disque.
     * @param kind nature du conteneur.
     * @return les appelables (dédoublonnés par (genre, nom, recepteur,
     *         arité) — les surcharges restent, les doublons de pont
     *         synthétiques partent).
     */
    internal fun decoder(
        file: File,
        kind: KindEntryKotlin,
    ): List<CallableKotlin> =
        when (kind) {
            KindEntryKotlin.JAR -> decoderJar(file)
            KindEntryKotlin.AAR -> decoderAar(file)
        }

    /** Jar plat : porte Kotlin puis classes une à une. */
    private fun decoderJar(file: File): List<CallableKotlin> {
        if (!file.isFile) return emptyList()
        val result = mutableListOf<CallableKotlin>()
        ZipFile(file).use { zip ->
            if (!gateKotlin(zip.entries().asSequence().map { it.name })) return emptyList()
            val entries = zip.entries().asSequence().filter { it.name.endsWith(SUFFIX_CLASS) }
            for (entry in entries) {
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                result += callablesSinceBytes(bytes)
            }
        }
        return result.dedupliques()
    }

    /** AAR : jars internes parcourus EN MÉMOIRE (classes.jar et jars de libs). */
    private fun decoderAar(file: File): List<CallableKotlin> {
        if (!file.isFile) return emptyList()
        val result = mutableListOf<CallableKotlin>()
        ZipFile(file).use { aar ->
            for (jar in aar.entries().asSequence().filter { isJarInternal(it.name) }) {
                val bytesJar = aar.getInputStream(jar).use { it.readBytes() }
                // UN SEUL passage : noms (porte Kotlin) + octets des classes.
                val names = mutableListOf<String>()
                val bytesClasses = mutableListOf<ByteArray>()
                ZipInputStream(ByteArrayInputStream(bytesJar)).use { internal ->
                    var entry = internal.nextEntry
                    while (entry != null) {
                        names.add(entry.name)
                        if (entry.name.endsWith(SUFFIX_CLASS)) {
                            bytesClasses.add(internal.readBytes())
                        }
                        entry = internal.nextEntry
                    }
                }
                if (!gateKotlin(names.asSequence())) continue
                bytesClasses.forEach { bytes -> result += callablesSinceBytes(bytes) }
            }
        }
        return result.dedupliques()
    }

    /** classes.jar et jars de libs (AAR v8, ADR 0111 §10). */
    private fun isJarInternal(name: String): Boolean =
        name == "classes.jar" || (name.startsWith("libs/") && name.endsWith(".jar"))

    /** L'entrée porte-t-elle un module Kotlin (fichier .kotlin_module sous META-INF) ? */
    private fun gateKotlin(names: Sequence<String>): Boolean =
        names.any { it.startsWith("META-INF/") && it.endsWith(".kotlin_module") }

    /**
     * Appelables d'UN fichier de classe : lecture brute (identité +
     * @Metadata) puis readLenient — seules les FACADES de fichiers
     * (FileFacade, MultiFileClassPart) portent des appelables de
     * premier niveau ; les classes réelles/synthétiques rendent vide
     * (leurs membres vivent dans la vue JVM).
     */
    private fun callablesSinceBytes(bytes: ByteArray): List<CallableKotlin> {
        val infos = ReaderClassRaw.lire(bytes) ?: return emptyList()
        val metadonnees = infos.metadonnees ?: return emptyList()
        val kmPackage: KmPackage =
            when (val lu = KotlinClassMetadata.readLenient(metadonnees)) {
                is KotlinClassMetadata.FileFacade -> lu.kmPackage
                is KotlinClassMetadata.MultiFileClassPart -> lu.kmPackage
                else -> return emptyList()
            }
        val pkg = infos.fqcn.substringBeforeLast('.')
        val container = infos.fqcn
        return kmPackage.functions.mapNotNull { callableOf(it, pkg, container) } +
            kmPackage.properties.mapNotNull { callableOf(it, pkg, container) } +
            // Rejeu §4 (étape B) : les TYPEALIAS publics — AUCUN miroir
            // bytecode, la facade `*Kt` est leur SEULE existence. Le
            // genre ALIAS les sépare des appelables côté index.
            kmPackage.typeAliases.mapNotNull { callableOf(it, pkg, container) }
    }

    /** Fonction → appelable (extensions : récepteur FQCN, null sinon). */
    private fun callableOf(
        function: KmFunction,
        pkg: String,
        container: String,
    ): CallableKotlin? {
        if (!isIndexable(function.visibility)) return null
        return CallableKotlin(
            kind = KindCallable.FUNCTION,
            name = function.name,
            pkg = pkg,
            receiver = receiverFqcn(function.receiverParameterType),
            typeResult = rendreType(function.returnType, function.typeParameters),
            parameters =
                function.valueParameters.map {
                    ParameterCallable(it.name, rendreType(it.type, function.typeParameters))
                },
            container = container,
        )
    }

    /** Propriété → appelable (extensions : récepteur FQCN, null sinon). */
    private fun callableOf(
        property: KmProperty,
        pkg: String,
        container: String,
    ): CallableKotlin? {
        if (!isIndexable(property.visibility)) return null
        return CallableKotlin(
            kind = KindCallable.PROPERTY,
            name = property.name,
            pkg = pkg,
            receiver = receiverFqcn(property.receiverParameterType),
            typeResult = rendreType(property.returnType, property.typeParameters),
            parameters = emptyList(),
            container = container,
        )
    }

    /**
     * Typealias → entrée de genre ALIAS (rejeu §4, étape B) — le type
     * CIBLE est rendu en type de retour (`ZoneOffset` → `FixedOffsetTimeZone`) :
     * le SURVOL peut l'afficher, la résolution de membres ne le suit
     * PAS (sous-rapport accepté — jamais un faux positif).
     */
    private fun callableOf(
        alias: KmTypeAlias,
        pkg: String,
        container: String,
    ): CallableKotlin? {
        if (!isIndexable(alias.visibility)) return null
        return CallableKotlin(
            kind = KindCallable.ALIAS,
            name = alias.name,
            pkg = pkg,
            receiver = null,
            typeResult = rendreType(alias.underlyingType, alias.typeParameters),
            parameters = emptyList(),
            container = container,
        )
    }

    /**
     * Visibilité indexable : PUBLIC et PROTECTED (offrable) — INTERNAL
     * est propre à un module, PRIVATE/LOCAL invisibles (D3 : une
     * proposition impossible à résoudre est un faux positif).
     */
    private fun isIndexable(visibility: Visibility): Boolean =
        visibility == Visibility.PUBLIC || visibility == Visibility.PROTECTED

    /**
     * FQCN du récepteur d'une extension — uniquement les types de CLASSE
     * simples (`fun TextView.…`) : un récepteur générique (`fun <T>
     * List<T>.…`) ou de paramètre de type n'est pas une clé stable
     * (sous-rapport D3, K4 pour les génériques).
     */
    private fun receiverFqcn(type: KmType?): String? =
        (type?.classifier as? KmClassifier.Class)?.name?.replaceSeparateurs()

    /**
     * Rend un type en affichage Kotlin court : nom simple du
     * classificateur + arguments rendus récursivement (`List<String>`),
     * ou le NOM du paramètre de type nu (« T » — vague 4 : la MARQUE
     * du générique lisible par le diagnostic). Null pour un type non
     * représentable simplement (flexible…) — le détail de complétion
     * omet alors le type.
     */
    private fun rendreType(
        type: KmType?,
        parametersGeneriques: List<KmTypeParameter> = emptyList(),
    ): String? {
        if (type == null) return null
        // VAGUE 4 (retour utilisateurs 25/10/2026 — U1 « showSnackbar »
        // après remember) : un retour PARAMÈTRE DE TYPE (`fun <T>
        // remember(calculation: () -> T): T`) est rendu par son NOM
        // (« T ») — la MARQUE du générique lisible par le diagnostic
        // (les types concrets du runtime portent 3+ lettres). Le
        // classifier TypeParameter était AVANT muet (null) : toute
        // la famille remember/run/let restait non typée.
        val classifier = type.classifier
        if (classifier is KmClassifier.TypeParameter) {
            return parametersGeneriques.firstOrNull { it.id == classifier.id }?.name
        }
        // Les noms de classificateurs sont au format JVM (kotlin/String,
        // slashes) — normalisés en FQCN à points pour TOUT le moteur.
        val name = (classifier as? KmClassifier.Class)?.name?.replaceSeparateurs() ?: return null
        val rendered = StringBuilder(name.substringAfterLast('.'))
        if (type.arguments.isNotEmpty()) {
            rendered.append('<')
            rendered.append(type.arguments.joinToString(", ") { projection ->
                rendreType(projection.type, parametersGeneriques) ?: "?"
            })
            rendered.append('>')
        }
        return rendered.toString()
    }

    /** Déduplique les ponts synthétiques (même genre/nom/récepteur/arité). */
    private fun List<CallableKotlin>.dedupliques(): List<CallableKotlin> {
        val vus = HashSet<Int>()
        return filter { callable ->
            vus.add(
                callable.kind.ordinal * FACTOR_KIND +
                    callable.name.hashCode() * FACTOR_NAME +
                    (callable.receiver?.hashCode() ?: 0) +
                    callable.parameters.size,
            )
        }
    }

    /** Normalise un nom de classificateur JVM (« kotlin/String » → « kotlin.String »). */
    private fun String.replaceSeparateurs(): String = replace('/', '.')

    private const val SUFFIX_CLASS: String = ".class"

    /** Facteurs du hachage de déduplication (mélange des composantes). */
    private const val FACTOR_KIND: Int = 31

    private const val FACTOR_NAME: Int = 7
}
