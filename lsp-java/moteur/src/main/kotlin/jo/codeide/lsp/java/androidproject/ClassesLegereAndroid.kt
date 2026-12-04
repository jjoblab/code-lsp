package jo.codeide.lsp.java.androidproject

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import jo.codeide.lsp.java.classpath.TypesSynthetic

/**
 * Fabrique et ANNEXE des classes light Android d'un module (vague V-B —
 * ADR 0021 option 1, décision D2) : `R` et ses classes internes par type,
 * `BuildConfig`, les classes `*Binding` et `BR` (V-B3).
 *
 * **Règles AGP reproduites** (§B9 de la référence, vérifiées sur les cas
 * dorés du banc) :
 *  - `<ns>.R` final, constructeur privé ; classes internes `public static
 *    final` par type (`R$layout`, `R$id`…), constructeurs privés ;
 *  - champs `public static final int` — NON finaux si `nonFinalResIds`
 *    (valeur = constante émise, ordre STABLE par nom pour l'idempotence) ;
 *  - styleables : TROIS familles (`X`, `X_attr`, indices) ;
 *  - R non transitif (AGP 8) : seules les ressources DU module — le
 *    référentiel ne scanne que SES dossiers `res/` ;
 *  - `BuildConfig` n'existe QUE si `buildFeatures.buildConfig` (AGP 8 :
 *    désactivé par défaut) : `DEBUG`, `APPLICATION_ID`, `BUILD_TYPE`,
 *    `FLAVOR`, `VERSION_CODE`, `VERSION_NAME` + champs `buildConfigField` ;
 *  - **V-B3 — classes Binding** (si viewBinding/dataBinding actif) : nom
 *    PascalCase + « Binding » (`activity_main` → `ActivityMainBinding`),
 *    paquet `<ns>.databinding` ; view binding → classe FINALE implémentant
 *    `androidx.viewbinding.ViewBinding` (si résoluble), champs `public
 *    final` par vue (id camelCase, type du référentiel — incohérent entre
 *    configurations ⇒ `android.view.View`), `getRoot()`, `inflate` ×2,
 *    `bind` statiques ; data binding → classe ABSTRAITE étendant
 *    `androidx.databinding.ViewDataBinding` (si résoluble) + variables du
 *    `<data>` en champs `public final` + `BR` (une constante par variable).
 *
 * **Anti-doublon (R3)** : la règle vit dans l'ORDRE DE REPLI de
 * l'environnement (sources d'abord, la source générée réelle PRIME) et
 * dans l'annuaire (enregistrement après les sources) — cette fabrique ne
 * masque jamais un build passé.
 *
 * **Fraîcheur** : [generation] est incrémentée à chaque MAJ ciblée du
 * référentiel (didChange XML) — le mémo de diagnose du moteur l'enregistre
 * comme dépendance virtuelle : un layout édité invalide les diagnostics
 * même si AUCUN `.java` n'a changé (P8 étendu aux ressources).
 *
 * @param contrat le contrat Android du module (namespace, drapeaux).
 * @param referentiel le référentiel de ressources (source de vérité des noms).
 * @param resolvabilite sonde « ce FQCN est-il résoluble par le classpath
 *   du module ? » — décide des supers/interfaces des Binding (ViewBinding,
 *   ViewDataBinding : présents quand les artefacts runtime le sont, sinon
 *   repli Object — JAMAIS une hiérarchie cassée, miroir du choix light).
 */
public class ClassesLegereAndroid(
    public val contract: ContractAndroidEngine,
    public val repository: RepositoryRessources,
    private val resolvability: (String) -> Boolean = { _ -> false },
) : TypesSynthetic {

    /** Compteur de fraîcheur (incrémenté par [rafraichirFichierXml]). */
    private val counter = AtomicLong(0)

    /** Octets déjà fabriqués, par FQCN (fabrication paresseuse, une fois). */
    private val bytesPerFqcn = ConcurrentHashMap<String, ByteArray>()

    /** Les types énumérés (annuaire), paresseux. */
    @Volatile
    private var catalog: Map<String, List<String>>? = null

    // ------------------------------------------------------------------ //
    // Contract TypesSynthetiques
    // ------------------------------------------------------------------ //

    /**
     * Les octets du fichier de classe d'un type light — `R`, `R$<type>`,
     * `BuildConfig` ; null pour tout autre FQCN.
     */
    override fun bytesFor(fqcn: String): ByteArray? {
        bytesPerFqcn[fqcn]?.let { return it }
        val fabrique = when {
            fqcn == "${contract.namespace}.R" -> fabriquerR()
            fqcn.startsWith("${contract.namespace}.R$") -> fabriquerNestedR(fqcn.substringAfterLast('$'))
            fqcn == "${contract.namespace}.BuildConfig" && contract.buildConfig -> fabriquerBuildConfig()
            fqcn == "${contract.namespace}.databinding.BR" && contract.dataBinding -> fabriquerBR()
            fqcn.startsWith("${contract.namespace}.databinding.") -> fabriquerBinding(fqcn.substringAfterLast('.'))
            else -> null
        } ?: return null
        bytesPerFqcn[fqcn] = fabrique
        return fabrique
    }

    /** Les types light par paquet (annuaire de complétion). */
    override fun typesPerPkg(): Map<String, List<String>> {
        catalog?.let { return it }
        val result = HashMap<String, MutableList<String>>()
        if (contract.namespace.isNotEmpty()) {
            // Les imbriquées R$* ne sont JAMAIS proposées comme types de
            // premier niveau (règle `$` du filtre, fiches 032/036) — seuls
            // R et BuildConfig peuplent le paquet du namespace.
            result[contract.namespace] = mutableListOf<String>().apply {
                add("R")
                if (contract.buildConfig) add("BuildConfig")
            }
            // V-B3 : le paquet databinding (bindings + BR).
            val namesBinding = namesBindings()
            if (namesBinding.isNotEmpty()) {
                result.getOrPut("${contract.namespace}.databinding") { mutableListOf() }.apply {
                    addAll(namesBinding)
                    if (contract.dataBinding) add("BR")
                }
            }
        }
        catalog = result
        return result
    }

    /** Les paquets porteurs de types light (`ns`, `ns.databinding`). */
    override fun isPkg(namePkg: String): Boolean =
        namePkg == contract.namespace ||
            (namePkg == "${contract.namespace}.databinding" && namesBindings().isNotEmpty())

    /**
     * La cible de NAVIGATION d'un champ light : `R.layout.x` → le XML du
     * layout, `R.id.x` → la déclaration `@+id/x`, `R.string.x` → le
     * `<string name="x">` (référence §B8 : la navigation ressource est
     * EXACTE, jamais approximative).
     *
     * Le FQCN déclarant arrive en forme BINAIRE (`ns.R$layout`) ou en
     * forme SOURCE (`ns.R.layout`) selon l'appelant — les deux sont
     * normalisées ici.
     */
    override fun targetField(
        fqcnDeclaring: String,
        field: String,
    ): jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic? {
        val prefixR = "${contract.namespace}.R"
        val type = when {
            fqcnDeclaring.startsWith("$prefixR$") -> fqcnDeclaring.substringAfterLast('$')
            fqcnDeclaring.startsWith("$prefixR.") -> fqcnDeclaring.removePrefix("$prefixR.")
            else -> return targetFieldBinding(fqcnDeclaring, field)
        }
        if (type == "styleable" && field.contains('_')) {
            val styleable = field.substringBefore('_')
            val attribute = field.substringAfter('_')
            val target = repository.targetStyleable(styleable, attribute) ?: return null
            // Le jeton visé est le nom de l'ATTRIBUT — pas le champ X_a.
            return jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic(target.first, target.second, attribute.length)
        }
        val target = repository.target(type, field) ?: return null
        val file = target.first
        return if (target.second <= 0) {
            // Ressource FICHIER (layout, drawable…) : le nom n'est pas DANS
            // le XML — plage vide, le client ouvre le fichier.
            jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic(file, 0, 0)
        } else {
            jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic(file, target.second, field.length)
        }
    }

    /**
     * La cible d'un champ de BINDING (V-B3) : `binding.textTitre` → la
     * déclaration `@+id/text_titre` dans le layout (le champ camelCase
     * retombe sur l'id serpentin).
     */
    private fun targetFieldBinding(
        fqcnDeclaring: String,
        field: String,
    ): jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic? {
        if (!fqcnDeclaring.startsWith("${contract.namespace}.databinding.")) return null
        val nameSimple = fqcnDeclaring.substringAfterLast('.')
        val nameLayout = nameLayoutOfBinding(nameSimple) ?: return null
        val binding = repository.binding(nameLayout) ?: return null
        // champ camelCase → id serpentin (si le champ VIENT d'une vue).
        val idSerpentin = binding.views.keys.firstOrNull { idView -> camelCaseOf(idView) == field }
            ?: return null // variable <data> ou rootView : pas de cible XML.
        val target = repository.target("id", idSerpentin) ?: return null
        return jo.codeide.lsp.java.classpath.TypesSynthetic.TargetFieldSynthetic(target.first, target.second, idSerpentin.length)
    }

    // ------------------------------------------------------------------ //
    // Fraîcheur (P8 étendu aux ressources)
    // ------------------------------------------------------------------ //

    /** La génération courante du référentiel (sonde de fraîcheur du mémo). */
    public fun generated(): Long = counter.get()

    /**
     * MAJ ciblée : un fichier XML de ressource a changé — le référentiel
     * le re-scanne, la génération est incrémentée (les octets light déjà
     * fabriqués sont OUBLIÉS : la prochaine résolution re-fabrique).
     *
     * @param fichier le fichier XML modifié.
     */
    public fun refreshFileXml(file: Path) {
        repository.refreshFile(file)
        counter.incrementAndGet()
        bytesPerFqcn.clear()
        catalog = null
    }

    // ------------------------------------------------------------------ //
    // Fabrication
    // ------------------------------------------------------------------ //

    /** Fabrique `<ns>.R` (coquille finale, constructeur privé, imbriquées
     *  déclarées par l'attribut InnerClasses — sans lui ecj refuse `R.layout`). */
    private fun fabriquerR(): ByteArray {
        val writer = WriterClassLegere.pour("${contract.namespace}.R")
        writer.final()
        writer.constructorPrivate()
        for (type in repository.typesKnown()) {
            writer.nested(type, "${contract.namespace}.R")
        }
        return writer.bytes()
    }

    /** Fabrique une classe interne `R$<type>` (champs int par nom). */
    private fun fabriquerNestedR(type: String): ByteArray {
        val writer = WriterClassLegere.pour("${contract.namespace}.R$$type")
        writer.final()
        writer.constructorPrivate()
        // L'imbriquée porte AUSSI son entrée InnerClasses (convention javac).
        writer.nested(type, "${contract.namespace}.R")
        var rank = 0
        for (name in repository.names(type)) {
            writer.field(
                name = name,
                descriptor = "I",
                static = true,
                finalField = !contract.nonFinalResIds,
                constante = baseOfType(type) + rank,
            )
            rank++
        }
        return writer.bytes()
    }

    /** Fabrique `<ns>.BuildConfig` (uniquement si activé — AGP 8). */
    private fun fabriquerBuildConfig(): ByteArray {
        val writer = WriterClassLegere.pour("${contract.namespace}.BuildConfig")
        writer.final()
        writer.constructorPrivate()
        writer.field("DEBUG", "Z", constante = true)
        writer.field("APPLICATION_ID", "Ljava/lang/String;", constante = contract.applicationId ?: contract.namespace)
        writer.field("BUILD_TYPE", "Ljava/lang/String;", constante = "debug")
        writer.field("FLAVOR", "Ljava/lang/String;", constante = "")
        writer.field("VERSION_CODE", "I", constante = 1)
        writer.field("VERSION_NAME", "Ljava/lang/String;", constante = "1.0")
        for ((name, declaration) in contract.buildConfigFields) {
            val chunks = declaration.trim().split(Regex("\\s+"), 2)
            if (chunks.size != 2) continue
            val type = chunks[0]
            val value = chunks[1].trim().removeSurrounding("\"")
            // Types numériques illisibles ÉCARTÉS honnêtement (une constante
            // fausse serait un faux positif — règle conservatrice ADR 0022).
            val constante: Any? = when (type) {
                "int" -> value.toIntOrNull()
                "long" -> value.toLongOrNull()
                "boolean" -> value.toBooleanStrictOrNull()
                "String" -> value
                else -> null
            }
            if (constante == null) continue
            writer.field(
                name = name,
                descriptor = WriterClassLegere.descriptorOf(type),
                constante = constante,
            )
        }
        return writer.bytes()
    }

    /** Les noms de classes Binding fabriquables (triés — ordre stable). */
    private fun namesBindings(): List<String> {
        if (!contract.viewBinding && !contract.dataBinding) return emptyList()
        return repository.bindings().keys
            .map { nameLayout -> nameBindingOf(nameLayout) }
            .sorted()
    }

    /** Le nom de classe Binding d'un layout (`activity_main` → `ActivityMainBinding`). */
    private fun nameBindingOf(nameLayout: String): String =
        nameLayout.split('_').joinToString("") { segment -> segment.replaceFirstChar { it.uppercase() } } + "Binding"

    /** Le FQCN du binding d'un layout. */
    private fun fqcnBinding(nameLayout: String): String = "${contract.namespace}.databinding.${nameBindingOf(nameLayout)}"

    /**
     * Fabrique une classe `*Binding` (V-B3 — règles §B9) : view binding
     * (final, ViewBinding si résoluble, getRoot) ou data binding (abstrait,
     * ViewDataBinding si résoluble, variables en champs).
     */
    private fun fabriquerBinding(nameSimple: String): ByteArray? {
        if (!contract.viewBinding && !contract.dataBinding) return null
        val nameLayout = nameLayoutOfBinding(nameSimple) ?: return null
        val binding = repository.binding(nameLayout) ?: return null
        val fqcn = fqcnBinding(nameLayout)
        val writer = WriterClassLegere.pour(fqcn)

        if (binding.isDataBinding) {
            // Data binding : ABSTRAIT, étend ViewDataBinding si résoluble.
            writer.abstract()
            if (contract.dataBinding && resolvability("androidx.databinding.ViewDataBinding")) {
                writer.superClass("androidx.databinding.ViewDataBinding")
            }
        } else {
            // View binding : FINAL, implémente ViewBinding si résoluble.
            writer.final()
            if (contract.viewBinding && resolvability("androidx.viewbinding.ViewBinding")) {
                writer.interfaceImplantee("androidx.viewbinding.ViewBinding")
            }
        }

        // Champs de vues (id camelCase) + variables <data>.
        for ((idView, type) in binding.views) {
            writer.field(
                name = camelCaseOf(idView),
                descriptor = WriterClassLegere.descriptorOf(type),
                static = false,
                finalField = true,
            )
        }
        for ((nameVariable, type) in binding.variables) {
            writer.field(
                name = nameVariable,
                descriptor = WriterClassLegere.descriptorOf(type),
                static = false,
                finalField = true,
            )
        }

        // View binding : rootView + getRoot().
        if (!binding.isDataBinding) {
            writer.field("rootView", "Landroid/view/View;", static = false, finalField = true)
            writer.method("getRoot", "()Landroid/view/View;", static = false)
        }

        // inflate(LayoutInflater, ViewGroup, boolean) + inflate(LayoutInflater)
        // + bind(View) — statiques, retournant le binding.
        val descriptorBinding = "L" + fqcn.replace('.', '/') + ";"
        writer.method(
            "inflate",
            "(Landroid/view/LayoutInflater;Landroid/view/ViewGroup;Z)$descriptorBinding",
            static = true,
        )
        writer.method("inflate", "(Landroid/view/LayoutInflater;)$descriptorBinding", static = true)
        writer.method("bind", "(Landroid/view/View;)$descriptorBinding", static = true)
        writer.constructorPrivate()
        return writer.bytes()
    }

    /** Le nom de layout d'un nom de binding (`ActivityMainBinding` → `activity_main`). */
    private fun nameLayoutOfBinding(nameSimple: String): String? {
        if (!nameSimple.endsWith("Binding")) return null
        val base = nameSimple.removeSuffix("Binding")
        if (base.isEmpty()) return null
        val segments = base.split(Regex("(?<!^)(?=[A-Z])"))
        if (segments.any { it.isEmpty() }) return null
        return segments.joinToString("_") { it.lowercase() }
    }

    /**
     * Fabrique `databinding.BR` (V-B3) : une constante int par variable
     * `<data>` de TOUS les layouts data binding + `_all`.
     */
    private fun fabriquerBR(): ByteArray {
        val writer = WriterClassLegere.pour("${contract.namespace}.databinding.BR")
        writer.final()
        writer.constructorPrivate()
        var rank = 1
        val namesVariables = mutableSetOf<String>()
        for (binding in repository.bindings().values) {
            if (!binding.isDataBinding) continue
            for ((nameVariable, _) in binding.variables) namesVariables.add(nameVariable)
        }
        writer.field("_all", "I", constante = 0)
        for (name in namesVariables.sorted()) {
            writer.field(name, "I", constante = rank)
            rank++
        }
        return writer.bytes()
    }

    /** camelCase d'un id de vue (`text_titre` → `textTitre`). */
    private fun camelCaseOf(id: String): String =
        id.split('_').mapIndexed { index, segment ->
            if (index == 0) segment else segment.replaceFirstChar { it.uppercase() }
        }.joinToString("")

    /** Base déterministe des valeurs de R par type (ordre stable par nom). */
    private fun baseOfType(type: String): Int = 0x7f0000 + (BASES_PER_TYPE[type] ?: 0x00) * 0x100

    /** Les préfixes de type usuels d'aapt (stabilité des valeurs émises). */
    private companion object {
        private val BASES_PER_TYPE: Map<String, Int> =
            mapOf(
                "anim" to 0x01, "animator" to 0x02, "array" to 0x03, "attr" to 0x04,
                "bool" to 0x05, "color" to 0x06, "dimen" to 0x07, "drawable" to 0x08,
                "font" to 0x09, "fraction" to 0x0a, "id" to 0x0b, "integer" to 0x0c,
                "interpolator" to 0x0d, "layout" to 0x0e, "menu" to 0x0f, "mipmap" to 0x10,
                "navigation" to 0x11, "plurals" to 0x12, "raw" to 0x13, "string" to 0x14,
                "style" to 0x15, "styleable" to 0x16, "transition" to 0x17, "xml" to 0x18,
            )
    }
}
