package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/**
 * Référentiel de RESSOURCES d'un module Android (vague V-B — ADR 0020) :
 * la source de vérité UNIQUE des noms de ressources, consommée par la
 * fabrique des classes light R/binding (ADR 0021), la navigation
 * `R.id.x` → XML et le futur lint NewApi (ADR 0024).
 *
 * Miroir moteur du « référentiel incrémental » de la référence (§B8) : un
 * dépôt par dossier `res/`, ids `@+id` collectés dans TOUS les XML (layouts,
 * menus…), styleables à trois familles de champs, valeurs typées des
 * `<values>` — SANS `R.txt` AAR (vague suivante, ADR 0020 plan 3).
 *
 * **Règles de construction** :
 *  - le type d'une resriture vient du NOM DE DOSSIER avant le premier
 *    tiret (`values-fr`, `layout-land` → `values`, `layout`) ;
 *  - les dossiers `values*` livrent leurs entrées TYPÉES par l'élément
 *    (`<string>`, `<color>`, `<dimen>`, `<bool>`, `<integer>`, `<array>`,
 *    `<string-array>`, `<integer-array>`, `<plurals>`, `<style>`,
 *    `<declare-styleable>`, `<item type="id">`) ;
 *  - les autres dossiers livrent UNE ressource par fichier (nom sans
 *    extension) — `layout` EN PLUS collecte les vues `@+id` et les
 *    métadonnées de binding ;
 *  - un fichier XML hors `values*`/`layout*` (menu, xml, drawable…) qui
 *    déclare `@+id/…` alimente AUSSI `R.id` (règle aapt) ;
 *  - un nom déclaré DEUX fois dans la même configuration est une erreur
 *    de ressource — la PREMIÈRE occurrence gagne (aapt échoue ; le
 *    référentiel choisit la stabilité).
 *
 * **MAJ ciblée** : [rafraichirFichier] retire les entrées d'UN fichier et
 * le re-scanne — les `didChange` XML de l'hôte ne paient jamais un rescan
 * complet (ADR 0020 : « MAJ ciblée < 5 ms »).
 *
 * Tolérance : un fichier illisible/tronqué est ÉCARTÉ (parseur pull
 * tolérant) — jamais un crash du moteur ; un dossier absent est ignoré.
 *
 * @param dossiers dossiers `res/` (le premier est le principal — les
 *   qualifiers y sont résolus en priorité pour les types de vues).
 */
public class RepositoryResources(directories: List<Path>) {

    /**
     * Constructeur du lot 4 : les `R.txt` des AAR EXPLOSÉS du fournisseur
     * d'espace de travail rejoignent le référentiel — les R TRANSITIFS
     * des bibliothèques (`R.layout` d'androidx y vit) SANS re-dézipper
     * l'AAR : le fournisseur a déjà extrait le R.txt (format d'explosion
     * v4 de Forge), le référentiel ne fait que LIRE.
     *
     * Une entrée R.txt y est enregistrée comme ressource du FICHIER R.txt
     * (la navigation « R.x → déclarant » pointe le R.txt — honnête : la
     * ressource vient de la bibliothèque, pas d'un XML du projet).
     *
     * @param directories les dossiers `res/` du module (scan complet).
     * @param filesRTxt les `R.txt` des AAR explosés (chemins absolus ;
     *   un fichier absent ou illisible est IGNORÉ — tolérant).
     */
    public constructor(
        directories: List<Path>,
        filesRTxt: List<Path>,
    ) : this(directories) {
        for (rTxt in filesRTxt) {
            lireRTxt(rTxt)
        }
    }

    /**
     * Lit un `R.txt` de bibliothèque (une ENTRÉE par ligne :
     * `int <type> <Nom> 0x…`) — miroir du format R.txt du côté XML. Les
     * `styleable` (tableaux d'attributs et leurs indices) sont ignorés :
     * la classe light `R` n'expose pas les tableaux.
     */
    @Suppress("SwallowedException")
    private fun lireRTxt(rTxt: Path) {
        if (!Files.isRegularFile(rTxt)) return
        try {
            for (ligne in Files.readAllLines(rTxt)) {
                val parts = ligne.trim().split(' ', '\t')
                if (parts.size < 3) continue
                val type = parts[1].lowercase()
                val name = parts[2]
                if (type.isEmpty() || type == "styleable") continue
                record(type, name, rTxt, 0)
            }
        } catch (error: java.io.IOException) {
            // R.txt illisible : la ressource de bibliothèque est absente,
            // le référentiel reste celui du scan projet — jamais d'erreur.
        }
    }

    /** Une ressource déclarée (une ou plusieurs configurations/fichiers). */
    public data class Resource(
        /** Type R (`layout`, `id`, `string`…). */
        public val type: String,
        /** Nom de la ressource (champ Java correspondant). */
        public val name: String,
        /** Les fichiers qui la déclarent (1+ pour un id multi-layouts). */
        public val files: List<Path>,
        /** Offset du NOM dans le fichier le plus tôt (navigation exacte). */
        public val offsetName: Int,
    ) {
        /** Le fichier de déclaration principal (le plus tôt parcouru). */
        public val filePrincipal: Path get() = files.first()
    }

    /** Métadonnées de binding d'un layout (ADR 0021 — règles §B9). */
    public class LayoutBinding(
        /** Nom du layout SANS extension (`activity_main`). */
        public val name: String,
        /** Vrai si la racine est `<layout>` (data binding) — faux : view binding. */
        public val isDataBinding: Boolean,
        /** id de vue → type Java (règle B9 : type incohérent entre
         *  configurations ⇒ `android.view.View` ; `tools:viewBindingType`
         *  prime). */
        public val views: Map<String, String>,
        /** Variables `<data>` : nom → type Java (data binding seul). */
        public val variables: List<Pair<String, String>>,
        /** Fichiers (configurations) qui définissent ce layout. */
        public val files: List<Path>,
    )

    /** Les types R connus du scan (triés). */
    private val types = TreeMap<String, TreeMap<String, Resource>>()

    /** Layouts par nom (pour la fabrique binding et la navigation). */
    private val layouts = HashMap<String, LayoutBinding>()

    /** Index fichier → types touchés (pour la MAJ ciblée). */
    private val perFile = HashMap<Path, MutableSet<String>>()

    /** Les dossiers scannés (l'ordre : le premier est le principal). */
    private val directories: List<Path> = directories.filter { Files.isDirectory(it) }

    init {
        for (directory in this.directories) {
            scannerDirectory(directory)
        }
    }

    // ------------------------------------------------------------------ //
    // Lecture
    // ------------------------------------------------------------------ //

    /**
     * Les noms d'un type R (`R.layout` → noms des layouts).
     *
     * @param type le type (ex. `layout`, `id`, `string`).
     * @return l'ensemble des noms (vide si le type est inconnu).
     */
    public fun names(type: String): Set<String> = types[type]?.keys?.toSet() ?: emptySet()

    /** La ressource (type, nom) — null si inconnue. */
    public fun resource(type: String, name: String): Resource? = types[type]?.get(name)

    /** Les types R connus (ensemble trié — `layout`, `id`, `string`…). */
    public fun typesKnown(): Set<String> = types.keys.toSet()

    /**
     * Les métadonnées de binding d'un layout.
     *
     * @param nomLayout le nom SANS extension (`activity_main`).
     * @return les métadonnées, ou null si le layout n'existe pas.
     */
    public fun binding(nameLayout: String): LayoutBinding? = layouts[nameLayout]

    /** Tous les layouts scannés (nom → métadonnées). */
    public fun bindings(): Map<String, LayoutBinding> = layouts.toMap()

    /**
     * La cible de NAVIGATION d'une référence `R.<type>.<nom>` : le fichier
     * déclarant + l'offset du nom (valeur de l'attribut `name` pour les
     * values, position de l'id pour les layouts/menus, début du nom de
     * fichier sinon).
     *
     * @param type le type R (`layout`, `id`, `string`…).
     * @param nom le nom de la ressource.
     * @return (fichier, offset du jeton cible) ou null si inconnu.
     */
    public fun target(type: String, name: String): Pair<Path, Int>? {
        val resource = resource(type, name) ?: return null
        return resource.filePrincipal to resource.offsetName
    }

    /**
     * La cible de navigation d'un CHAMP de styleable
     * (`R.styleable.X_a`) : l'attribut `<attr>` dans le `<declare-styleable>`.
     *
     * @param styleable le nom du styleable (`X`).
     * @param champ l'attribut (`a`).
     * @return (fichier, offset du nom) ou null.
     */
    public fun targetStyleable(styleable: String, field: String): Pair<Path, Int>? {
        val resource = resource("styleable", "${styleable}_$field") ?: return null
        return resource.filePrincipal to resource.offsetName
    }

    /**
     * MAJ CIBLÉE : retire les entrées d'UN fichier et le re-scanne
     * (didChange/didSave XML — jamais de rescan complet).
     *
     * @param fichier le fichier XML modifié (sous un dossier `res/`).
     */
    public fun refreshFile(file: Path) {
        val typesTouches = perFile.remove(file) ?: mutableSetOf()
        // Retrait : les entrées de ce fichier dans les types touchés ;
        // les layouts ENTIEREMENT issus de ce fichier disparaissent.
        for (type in typesTouches) {
            val table = types[type] ?: continue
            val namesARemove = table.values.filter { file in it.files }
            for (entry in namesARemove) table.remove(entry.name)
        }
        val aRemove = layouts.values.filter { file in it.files && it.files.size == 1 }
        for (layout in aRemove) layouts.remove(layout.name)
        scannerFile(file)
    }

    /**
     * La SÉRIALISATION COMPACTE du référentiel (V-B2 — budget CIDX,
     * ADR 0020 : « < 2 Mo par projet moyen ») : format binaire minimal
     * (DataOutputStream : UTF modifié, varint manuels) couvrant les tables
     * de noms, les fichiers déclarants et les métadonnées de binding —
     * le PESON du futur segment CIDX (le câblage du segment vit côté
     * index partagé, documenté au PV : la mesure prouve le budget).
     *
     * @return les octets du référentiel sérialisé (chemins RELATIFS au
     *   premier dossier `res/` — la forme persistable).
     */
    public fun bytesCompacts(): ByteArray {
        val output = java.io.ByteArrayOutputStream(4096)
        val w = java.io.DataOutputStream(output)
        val root = directories.firstOrNull()
        fun pathRelative(file: Path): String =
            root?.let { r -> runCatching { r.relativize(file).toString() }.getOrDefault(file.toString()) }
                ?: file.toString()
        w.writeInt(FORMAT_COMPACT)
        w.writeInt(types.size)
        for ((type, table) in types) {
            w.writeUTF(type)
            w.writeInt(table.size)
            for ((name, resource) in table) {
                w.writeUTF(name)
                w.writeInt(resource.offsetName)
                w.writeInt(resource.files.size)
                for (file in resource.files) w.writeUTF(pathRelative(file))
            }
        }
        w.writeInt(layouts.size)
        for ((name, binding) in layouts) {
            w.writeUTF(name)
            w.writeBoolean(binding.isDataBinding)
            w.writeInt(binding.views.size)
            for ((idView, type) in binding.views) {
                w.writeUTF(idView)
                w.writeUTF(type)
            }
            w.writeInt(binding.variables.size)
            for ((nameVar, typeVar) in binding.variables) {
                w.writeUTF(nameVar)
                w.writeUTF(typeVar)
            }
        }
        w.flush()
        return output.toByteArray()
    }

    // ------------------------------------------------------------------ //
    // Scan
    // ------------------------------------------------------------------ //

    /** Scan complet d'un dossier `res/` — les dossiers NON qualifiés
     *  d'abord (`layout` avant `layout-land`) : le principal gagne les
     *  conflits de fichiers principaux. */
    private fun scannerDirectory(directory: Path) {
        try {
            // Les dossiers NON qualifiés d'abord (`layout` avant `layout-land`).
            val order = java.util.Comparator
                .comparing { file: Path -> isDirectoryQualifie(file.parent) }
                .thenComparing { file: Path -> file.toString() }
            Files.walk(directory).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".xml") }
                    .sorted(order)
                    .forEach { scannerFile(it) }
            }
        } catch (_: Exception) {
            // Dossier illisible : écarté (tolérance).
        }
    }

    /** Vrai ssi le dossier parent porte un qualifier (`layout-land`). */
    private fun isDirectoryQualifie(directory: Path?): Boolean {
        val name = directory?.fileName?.toString() ?: return false
        return name.substringBefore('-').length != name.length
    }

    /** Le type de ressource d'un chemin de dossier (`layout-land` → `layout`). */
    private fun typeOfDirectory(directory: Path): String = directory.fileName.toString().substringBefore('-')

    /** Scan d'UN fichier XML de ressource. */
    private fun scannerFile(file: Path) {
        val directoryParent = file.parent ?: return
        val typeDirectory = typeOfDirectory(directoryParent)
        val text =
            try {
                Files.readString(file, Charsets.UTF_8)
            } catch (_: Exception) {
                return // illisible : écarté
            }
        when (typeDirectory) {
            "values" -> scannerValues(file, text)
            "layout" -> scannerLayout(file, text, isMenu = false)
            else -> {
                // Fichier-ressource du type du dossier + ids @+id éventuels.
                record(typeDirectory, nameFile(file), file, 0)
                if (isXmlWithIds(typeDirectory)) scannerIds(file, text)
            }
        }
    }

    /** Les dossiers XML où aapt collecte aussi les `@+id` (hors values/layout). */
    private fun isXmlWithIds(typeDirectory: String): Boolean =
        typeDirectory in SET_TYPES_WITH_IDS || typeDirectory.startsWith("xml")

    /** `<values>` : entrées typées par élément. */
    private fun scannerValues(file: Path, text: String) {
        val reader = ReaderXmlTolerant(text)
        var styleableCurrent: String? = null
        while (true) {
            val event = reader.following() ?: break
            if (event !is ReaderXmlTolerant.EventXml.Start) {
                if (event is ReaderXmlTolerant.EventXml.End && event.name == "declare-styleable") {
                    styleableCurrent = null
                }
                continue
            }
            val name = event.name
            val attributes = event.attributes
            val positionName = event.positionsValues["name"] ?: 0
            val nameDeclare = attributes["name"]
            when (name) {
                "string", "color", "dimen", "bool", "integer", "array", "string-array", "integer-array", "plurals", "fraction" -> {
                    val type = if (name == "string-array" || name == "integer-array") "array" else name
                    if (nameDeclare != null) record(type, nameDeclare, file, positionName)
                }
                "style" -> if (nameDeclare != null) record("style", nameDeclare, file, positionName)
                "declare-styleable" -> if (nameDeclare != null) {
                    styleableCurrent = nameDeclare
                    record("styleable", nameDeclare, file, positionName)
                }
                "attr" -> if (nameDeclare != null) {
                    // Trois familles (§B8) : X, X_a, X_a (index).
                    val styleable = styleableCurrent
                    if (styleable != null) {
                        record("styleable", "${styleable}_$nameDeclare", file, positionName)
                    } else {
                        // Un <attr> isolé (hors styleable) déclare R.attr.
                        record("attr", nameDeclare, file, positionName)
                    }
                }
                "item" -> {
                    // <item type="id" name="x"/> — ids sans layout.
                    if (attributes["type"] == "id" && nameDeclare != null) {
                        record("id", nameDeclare, file, positionName)
                    }
                }
                else -> {}
            }
        }
    }

    /** Dossiers layout (et variantes qualifiées) : ressource layout + vues
     *  @+id + métadonnées binding. */
    private fun scannerLayout(
        file: Path,
        text: String,
        isMenu: Boolean,
    ) {
        val nameLayout = nameFile(file)
        record("layout", nameLayout, file, 0)
        if (isMenu) return

        val reader = ReaderXmlTolerant(text)
        var rootView = true
        var isDataBinding = false
        var inData = false
        val views = LinkedHashMap<String, String>()
        val variables = mutableListOf<Pair<String, String>>()
        val typePerId = HashMap<String, MutableSet<String>>()
        while (true) {
            val event = reader.following() ?: break
            if (event !is ReaderXmlTolerant.EventXml.Start) {
                if (event is ReaderXmlTolerant.EventXml.End && event.name == "data") inData = false
                continue
            }
            when (event.name) {
                "layout" -> if (rootView) isDataBinding = true
                "data" -> inData = true
                "variable" -> {
                    val name = event.attributes["name"]
                    val type = event.attributes["type"]
                    if (name != null && type != null) variables.add(name to type)
                }
                else -> if (!inData && event.name != "import") {
                    val id = event.attributes["id"]
                    if (id != null && (id.startsWith("@+id/") || id.startsWith("@id/"))) {
                        val nameId = id.substringAfterLast('/')
                        val typeForce = event.attributes["viewBindingType"]
                        val type = typeForce ?: fqcnOfBalise(event.name)
                        if (type != null) {
                            views[nameId] = type
                            typePerId.getOrPut(nameId) { mutableSetOf() }.add(type)
                        }
                        // Offset du NOM dans la valeur (`@+id/nom`) — la
                        // plage de navigation couvre exactement le nom.
                        record("id", nameId, file, positionOfName(event, id))
                    }
                }
            }
            rootView = false
        }
        // Règle B9 : type incohérent entre configurations ⇒ View (le champ
        // EXISTE, le type est dégradé honnêtement).
        for ((nameId, set) in typePerId) {
            if (set.size > 1) views[nameId] = "android.view.View"
        }
        val existing = layouts[nameLayout]
        if (existing == null) {
            layouts[nameLayout] = LayoutBinding(nameLayout, isDataBinding, views, variables, listOf(file))
        } else {
            // Autre configuration du même layout : fusion des vues/variables.
            val fusionViews = LinkedHashMap(existing.views)
            for ((id, type) in views) {
                val old = fusionViews[id]
                if (old != null && old != type) fusionViews[id] = "android.view.View"
                else if (old == null) fusionViews[id] = type
            }
            val fusionVariables = (existing.variables + variables).distinct()
            layouts[nameLayout] =
                LayoutBinding(nameLayout, existing.isDataBinding || isDataBinding, fusionViews, fusionVariables, existing.files + listOf(file))
        }
    }

    /** Scan des ids d'un XML hors layout (menus, xml, préférences…). */
    private fun scannerIds(file: Path, text: String) {
        val reader = ReaderXmlTolerant(text)
        while (true) {
            val event = reader.following() ?: break
            if (event !is ReaderXmlTolerant.EventXml.Start) continue
            val id = event.attributes["id"] ?: continue
            if (!id.startsWith("@+id/")) continue
            val nameId = id.substringAfterLast('/')
            record("id", nameId, file, positionOfName(event, id))
        }
    }

    /** L'offset du NOM dans la valeur d'un attribut id (`@+id/nom`). */
    private fun positionOfName(
        event: ReaderXmlTolerant.EventXml.Start,
        id: String,
    ): Int = (event.positionsValues["id"] ?: 0) + (id.length - id.substringAfterLast('/').length)

    /** Enregistre une ressource (la première occurrence gagne en doublon).
     *
     * Règle aapt du nom de champ : les POINTS deviennent des underscores
     * (`Theme.Mini` → `R.style.Theme_Mini`) — les autres caractères non
     * Java écartent la ressource (jamais un champ illégal). */
    private fun record(
        type: String,
        name: String,
        file: Path,
        offsetName: Int,
    ) {
        val namePropre = name.replace('.', '_')
        if (namePropre.isEmpty() || !namePropre.get(0).isJavaIdentifierStart()) return
        if (!namePropre.all { it.isJavaIdentifierPart() }) return
        val table = types.getOrPut(type) { TreeMap() }
        val existing = table[namePropre]
        if (existing == null) {
            table[namePropre] = Resource(type, namePropre, listOf(file), offsetName)
        } else if (file !in existing.files) {
            table[namePropre] = existing.copy(files = existing.files + listOf(file))
        }
        perFile.getOrPut(file) { mutableSetOf() }.add(type)
    }

    /** Nom de ressource d'un fichier (sans extension). */
    private fun nameFile(file: Path): String = file.fileName.toString().substringBefore('.')

    /**
     * Le FQCN Java d'une balise de vue : `TextView` → `android.widget.TextView`
     * (mapping des balises Android), une balise avec point → FQCN de vue
     * personnalisée, sinon null (balise non-vue : `<merge>`, `<include>`…).
     */
    private fun fqcnOfBalise(balise: String): String? = when {
        balise in BALISES_ANDROID -> "android.widget.${balise}"
        balise == "View" || balise == "ViewGroup" || balise == "ViewStub" -> "android.view.$balise"
        balise == "fragment" || balise == "merge" || balise == "include" || balise == "requestFocus" ||
            balise == "data" || balise == "variable" || balise == "import" -> null
        balise.contains('.') -> balise // vue personnalisée : le tag EST le FQCN
        balise.get(0).isUpperCase() -> balise // <MyView> sans paquet : non résolvable honnêtement
        else -> null
    }

    private companion object {
        /** La version du format compact (invalide les vieux octets). */
        private const val FORMAT_COMPACT: Int = 1

        /** Les dossiers XML dont aapt collecte les `@+id` (hors layout). */
        private val SET_TYPES_WITH_IDS: Set<String> = setOf("menu", "xml", "preference")

        /** Les balises de vues Android mappées sur `android.widget.*`. */
        private val BALISES_ANDROID: Set<String> =
            setOf(
                "TextView", "EditText", "Button", "ImageView", "ImageButton", "CheckBox",
                "RadioButton", "RadioGroup", "Switch", "ToggleButton", "SeekBar", "ProgressBar",
                "RatingBar", "Spinner", "AutoCompleteTextView", "MultiAutoCompleteTextView",
                "CheckedTextView", "Chronometer", "DatePicker", "TimePicker", "NumberPicker",
                "AnalogClock", "DigitalClock", "HorizontalScrollView", "ScrollView", "ListView",
                "GridView", "ExpandableListView", "Gallery", "StackView", "TextSwitcher",
                "ImageSwitcher", "ViewAnimator", "ViewFlipper", "ViewSwitcher", "AdapterViewFlipper",
                "AbsListView", "AbsSpinner", "FrameLayout", "LinearLayout", "RelativeLayout",
                "TableLayout", "TableRow", "GridLayout", "AppBarLayout",
            )
    }
}
