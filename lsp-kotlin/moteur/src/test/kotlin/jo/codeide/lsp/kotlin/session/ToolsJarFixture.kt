package jo.codeide.lsp.kotlin.session

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Le bâtisseur de JARS DE FIXTURE de la vague 2c (fiches 044/028/032/040) :
 * des class-files MINIMAUX mais RÉELS (JLS §4 : pool de constantes Utf8 +
 * Class, champs et méthodes avec leurs DESCRIPTEURS, aucun attribut), packagés
 * dans un jar physique posé comme ENTRÉE du classpath — AUCUNE vue factice :
 * la vue JVM du moteur lit ces entrées comme celles d'une bibliothèque
 * véritable (discipline pilotée par les entrées, miroir de la vague 2b).
 *
 * Le format est exactement ce que le lecteur maison
 * `resolve/VueJvmMembres.kt` attend : `0xCAFEBABE`, version 52, pool
 * dédupliqué, `this_class`/`super_class` par indirection Class (tag 7 → Utf8),
 * aucune interface, champs puis méthodes à `attributes_count = 0` (les accès
 * 0x0001 publics — jamais SYNTHETIC/BRIDGE ; 0x0009 publics STATIQUES depuis
 * la vague 2d : champ `INSTANCE` des objets, membres de compagnons, `const`).
 *
 * Étage 6 (fiche 018 — la fiche structurelle du survol) : le bâtisseur porte
 * les DRAPEAUX DE CLASSE (interface/enum/final), les INTERFACES DIRECTES,
 * les membres PRIVÉS/FINAUX/constantes d'enum et le mode HIÉRARCHIE BRISEÉ
 * (super pointé sur un Utf8 du pool — le lecteur tombe sur le genre et les
 * champs, l'héritage et les interfaces se taisent : dégradation D3).
 */
internal object ToolsJarFixture {

    /** Un membre de fixture (nom, descripteur JVMS §4.3, champ ou méthode, drapeaux). */
    internal class Member(
        internal val name: String,
        internal val descriptor: String,
        internal val isField: Boolean,
        internal val isStatic: Boolean = false,
        internal val isAbstrait: Boolean = false,
        internal val isPrivate: Boolean = false,
        internal val isFinal: Boolean = false,
        internal val isConstanteEnum: Boolean = false,
    )

    /** Un bâtisseur accumulant les classes avant écriture. */
    internal class Batisseur {
        private val classes = LinkedHashMap<String, List<Member>>()
        private val supers = HashMap<String, String?>()
        private val kinds = HashMap<String, Int>()
        private val interfaces = HashMap<String, List<String>>()
        private val hierarchiesBrisees = HashSet<String>()

        /**
         * Ajoute une classe (super `null` = racine ; `java.lang.Object` et
         * `java.lang.Enum` restent des TERMINAUX CONNUS de la vue — jamais
         * requis dans les entrées).
         */
        internal fun classe(fqcn: String, superFqcn: String?, vararg members: Member): Batisseur {
            classes[fqcn] = members.toList()
            supers[fqcn] = superFqcn
            return this
        }

        /**
         * Ajoute une classe GENRÉE (étage 6 — fiche 018) : les DRAPEAUX
         * d'accès de la classe (0x0201 public interface, 0x4001 public
         * enum, 0x0031 public final…) et les INTERFACES DIRECTES (FQCN).
         */
        internal fun classGenree(
            fqcn: String,
            superFqcn: String?,
            accesClass: Int,
            interfacesDirectes: List<String> = emptyList(),
            vararg members: Member,
        ): Batisseur {
            classes[fqcn] = members.toList()
            supers[fqcn] = superFqcn
            kinds[fqcn] = accesClass
            interfaces[fqcn] = interfacesDirectes
            return this
        }

        /**
         * BRISE la hiérarchie d'une classe (étage 6 — fiche 018) : le
         * `super_class` pointe sur une constante Utf8 du pool, pas une
         * Class — le lecteur rend le genre et les champs, l'héritage se
         * tait (dégradation honnête D3).
         */
        internal fun briserHierarchy(fqcn: String): Batisseur {
            hierarchiesBrisees.add(fqcn)
            return this
        }

        /** Écrit le jar dans le dossier donné et rend le FICHIER (entrée de classpath). */
        internal fun write(directory: Path, name: String): File {
            val file = File(directory.toFile(), name)
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                for ((fqcn, members) in classes) {
                    zip.putNextEntry(ZipEntry(fqcn.replace('.', '/') + ".class"))
                    zip.write(
                        bytesClass(
                            fqcn = fqcn,
                            superFqcn = supers[fqcn],
                            members = members,
                            accesClass = kinds[fqcn] ?: 0x0021,
                            interfacesDirectes = interfaces[fqcn].orEmpty(),
                            briserHierarchy = fqcn in hierarchiesBrisees,
                        ),
                    )
                    zip.closeEntry()
                }
            }
            return file
        }
    }

    /** Un champ de fixture (`champ("mFenetre", "Landroid/view/View;")`). */
    internal fun field(name: String, descriptor: String): Member = Member(name, descriptor, true)

    /** Un champ PRIVÉ de fixture (étage 6 — exclu de la fiche structurelle). */
    internal fun fieldPrivate(name: String, descriptor: String): Member =
        Member(name, descriptor, true, isPrivate = true)

    /** Un champ STATIQUE FINAL de fixture (étage 6 — le marqueur `INSTANCE`, les constantes). */
    internal fun fieldStaticFinal(name: String, descriptor: String): Member =
        Member(name, descriptor, true, isStatic = true, isFinal = true)

    /** Une CONSTANTE D'ENUM de fixture (étage 6 — ACC_ENUM 0x4000 sur le champ). */
    internal fun constanteEnum(name: String, descriptor: String): Member =
        Member(name, descriptor, true, isStatic = true, isFinal = true, isConstanteEnum = true)

    /** Un champ STATIQUE de fixture (`champStatique("INSTANCE", "Lexo/theme/MaterialTheme;")`). */
    internal fun fieldStatic(name: String, descriptor: String): Member = Member(name, descriptor, true, isStatic = true)

    /** Une méthode de fixture (`methode("setContentView", "(Landroid/view/View;)V")`). */
    internal fun method(name: String, descriptor: String): Member = Member(name, descriptor, false)

    /** Une méthode STATIQUE de fixture (vague 2d — le compagnon `@JvmStatic`). */
    internal fun methodStatic(name: String, descriptor: String): Member = Member(name, descriptor, false, isStatic = true)

    /** Une méthode ABSTRAITE de fixture (vague 2f — l'interface binaire, ACC_ABSTRACT 0x0401). */
    internal fun methodIsAbstract(name: String, descriptor: String): Member = Member(name, descriptor, false, isAbstrait = true)

    /**
     * Les octets d'un class-file minimal (pool dédupliqué, membres sans
     * attributs) — étage 6 : drapeaux de classe, interfaces directes et
     * mode hiérarchie brisée.
     */
    private fun bytesClass(
        fqcn: String,
        superFqcn: String?,
        members: List<Member>,
        accesClass: Int = 0x0021,
        interfacesDirectes: List<String> = emptyList(),
        briserHierarchy: Boolean = false,
    ): ByteArray {
        val pathThis = fqcn.replace('.', '/')
        val pathSuper = superFqcn?.replace('.', '/')
        val pathsInterfaces = interfacesDirectes.map { it.replace('.', '/') }

        // Le pool : les Utf8 dédupliqués (this, super, interfaces, noms,
        // descripteurs), puis les Class (this, super éventuel, interfaces).
        val utf8 = mutableListOf(pathThis)
        if (pathSuper != null && pathSuper !in utf8) utf8.add(pathSuper)
        for (path in pathsInterfaces) {
            if (path !in utf8) utf8.add(path)
        }
        for (member in members) {
            if (member.name !in utf8) utf8.add(member.name)
            if (member.descriptor !in utf8) utf8.add(member.descriptor)
        }
        fun indexOf(text: String): Int = utf8.indexOf(text) + 1
        val classThis = utf8.size + 1
        val classSuper = if (pathSuper != null) utf8.size + 2 else 0
        val firstClassInterface = utf8.size + 2 + (if (pathSuper != null) 1 else 0)
        val classesInterfaces = pathsInterfaces.mapIndexed { index, _ -> firstClassInterface + index }

        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            stream.writeInt(0xCAFEBABE.toInt())
            stream.writeShort(0) // version mineure.
            stream.writeShort(52) // version majeure (lisible de JDK 8 à 21+).
            val taillePool = utf8.size + 1 + (if (pathSuper != null) 1 else 0) + pathsInterfaces.size
            stream.writeShort(taillePool + 1)
            for (text in utf8) {
                stream.writeByte(1)
                val bytes = text.toByteArray(Charsets.UTF_8)
                stream.writeShort(bytes.size)
                stream.write(bytes)
            }
            stream.writeByte(7)
            stream.writeShort(indexOf(pathThis))
            if (pathSuper != null) {
                stream.writeByte(7)
                stream.writeShort(indexOf(pathSuper))
            }
            for (path in pathsInterfaces) {
                stream.writeByte(7)
                stream.writeShort(indexOf(path))
            }
            stream.writeShort(accesClass)
            stream.writeShort(classThis)
            // Hiérarchie brisée : le super pointe sur l'Utf8 DU NOM PROPRE
            // (une référence de classe invalide — le lecteur rend null).
            stream.writeShort(if (briserHierarchy) indexOf(pathThis) else classSuper)
            stream.writeShort(pathsInterfaces.size)
            for (index in pathsInterfaces.indices) {
                stream.writeShort(classesInterfaces[index])
            }
            for (isField in listOf(true, false)) {
                val ofKind = members.filter { it.isField == isField }
                stream.writeShort(ofKind.size)
                for (member in ofKind) {
                    // ACC_PUBLIC (jamais SYNTHETIC/BRIDGE) ; ACC_STATIC pour
                    // les membres statiques (vague 2d — INSTANCE des objets,
                    // compagnons, const) — 0x0009 ; ACC_ABSTRACT pour les
                    // méthodes d'interface (vague 2f) — 0x0401 ; étage 6 :
                    // ACC_PRIVATE 0x0002, ACC_FINAL 0x0010, ACC_ENUM 0x4000.
                    var acces = if (member.isPrivate) 0x0002 else 0x0001
                    if (member.isStatic) acces = acces or 0x0008
                    if (member.isAbstrait) acces = acces or 0x0400
                    if (member.isFinal) acces = acces or 0x0010
                    if (member.isConstanteEnum) acces = acces or 0x4000
                    stream.writeShort(acces)
                    stream.writeShort(indexOf(member.name))
                    stream.writeShort(indexOf(member.descriptor))
                    stream.writeShort(0) // attributes_count.
                }
            }
        }
        return output.toByteArray()
    }
}
