// CodeIDE — fiche structurelle d'un type du classpath (module :kotlin, étage
// 6 vague 6c). Code NEUF jjoblab (contrat : fiche 018 du cahier
// lsp-kotlin/docs/cahier-specifications-kotlin/ — chantier P1-D « documentation du
// classpath au survol » : genre, héritage direct, interfaces, constantes
// d'enum, champs publics — prouvé par la lecture brute du `.class`, les
// plafonds d'affichage et la dégradation honnête du binaire à hiérarchie
// illisible).
package jo.codeide.lsp.kotlin.session

import jo.codeide.lsp.kotlin.api.HoverKotlin
import jo.codeide.lsp.kotlin.resolve.DescriptorsJvm
import jo.codeide.lsp.kotlin.resolve.MembersDeclaresJvm
import jo.codeide.lsp.kotlin.resolve.ViewJvmMembers

/**
 * La FICHE STRUCTURELLE d'un type du CLASSPATH au survol (fiche 018) : le
 * genre (`public class/interface/enum/object`), l'héritage direct
 * (`extends` — JAMAIS pour une interface, le `java.lang.Enum` des enums
 * MASQUÉ, `java.lang.Object` omis), la section `Interfaces :` (les
 * interfaces directes, FQCN écrits), les `Constantes :` d'un enum et les
 * `Champs publics :` (le marqueur `INSTANCE` d'un objet exclu — il est le
 * genre, pas un champ ; les synthétiques `$` et les privés exclus).
 *
 * ## Les plafonds d'affichage (fiche 018)
 *
 * Huit champs et vingt constantes au plus, l'ellipse « … » clôt la liste
 * tronquée — la fiche borne son rendu, jamais le lecteur ne scrolle une
 * table de membre.
 *
 * ## La dégradation honnête (D3)
 *
 * Un binaire à HIÉRARCHIE illisible (référence de superclasse cassée dans
 * le pool) tombe sur le genre et les champs : l'héritage et les interfaces
 * se taisent — JAMAIS une ligne inventée. Un type absent des entrées ne
 * rend RIEN (le survol reste muet, [MembresDeclaresJvm] absent).
 */
internal object CarteTypeClasspath {

    /** ACC_PUBLIC (JLS table 4.1-B). */
    private const val ACC_PUBLIC: Int = 0x0001

    /** ACC_FINAL — le marqueur des objets Kotlin et des constantes. */
    private const val ACC_FINAL: Int = 0x0010

    /** ACC_STATIC — les constantes d'enum et le marqueur INSTANCE. */
    private const val ACC_STATIC: Int = 0x0008

    /** ACC_INTERFACE (0x0200). */
    private const val ACC_INTERFACE: Int = 0x0200

    /** ACC_ENUM (0x4000). */
    private const val ACC_ENUM: Int = 0x4000

    /** Le plafond des CHAMPS rendus (fiche 018). */
    private const val CAP_FIELDS: Int = 8

    /** Le plafond des CONSTANTES rendues (fiche 018). */
    private const val CAP_CONSTANTES: Int = 20

    /**
     * Rend la fiche structurelle du type du classpath.
     *
     * @param vue la vue JVM des membres (les entrées du classpath posé) ;
     * @param fqcn le nom pleinement qualifié du type visé ;
     * @return la fiche (signature = l'en-tête, documentation = les
     * sections) ; `null` si le type n'est pas servi par les entrées
     * (silence honnête D3).
     */
    internal fun carte(view: ViewJvmMembers, fqcn: String): HoverKotlin? {
        val declares = view.membersDeclares(fqcn) ?: return null
        val acces = declares.accesClass
        val pathThis = fqcn.replace('.', '/')
        val isInterface = acces and ACC_INTERFACE != 0
        val isEnum = acces and ACC_ENUM != 0
        // Un OBJET Kotlin : final + le marqueur `INSTANCE` statique final
        // de son PROPRE type (le marqueur EST le genre, jamais un champ).
        val isObject = !isInterface && !isEnum && acces and ACC_FINAL != 0 &&
            declares.members.any {
                it.isField && it.name == "INSTANCE" && it.acces and (ACC_STATIC or ACC_FINAL) == (ACC_STATIC or ACC_FINAL) &&
                    it.descriptor == "L$pathThis;"
            }
        val kind = when {
            isInterface -> "interface"
            isEnum -> "enum"
            isObject -> "object"
            else -> "class"
        }
        val visibility = if (acces and ACC_PUBLIC != 0) "public " else ""
        val entete = StringBuilder(visibility).append(kind).append(' ').append(fqcn)
        if (kind == "class") {
            // L'héritage direct : JAMAIS pour une interface (fiche 018) ;
            // `java.lang.Object` est le silence par défaut, pas une ligne.
            val superFqcn = declares.superFqcn
            if (superFqcn != null && superFqcn != "java.lang.Object") {
                entete.append(" extends ").append(superFqcn)
            }
        }
        val sections = mutableListOf<String>()
        if (isEnum) {
            val constantes = declares.members
                .filter {
                    it.isField &&
                        it.acces and (ACC_PUBLIC or ACC_STATIC or ACC_FINAL) == (ACC_PUBLIC or ACC_STATIC or ACC_FINAL) &&
                        !it.name.startsWith("$") &&
                        it.descriptor == "L$pathThis;"
                }
                .map { it.name }
            if (constantes.isNotEmpty()) {
                sections.add(listBornee("Constantes", constantes, CAP_CONSTANTES))
            }
        }
        if (declares.interfaces.isNotEmpty()) {
            sections.add("Interfaces : " + declares.interfaces.joinToString(", "))
        }
        val fields = declares.members
            .filter {
                it.isField &&
                    it.acces and ACC_PUBLIC != 0 &&
                    it.acces and ACC_STATIC == 0 &&
                    !it.name.startsWith("$")
            }
            .mapNotNull { member ->
                // Le type du champ au nom SIMPLE (fiche 018 :
                // `CharSequence texte`) ; un type illisible (tableau)
                // exclut le champ — jamais un type inventé (D3).
                DescriptorsJvm.typeNu(member.descriptor)?.let { type ->
                    "${nameSimple(type)} ${member.name}"
                }
            }
        if (fields.isNotEmpty()) {
            sections.add(listBornee("Champs publics", fields, CAP_FIELDS))
        }
        return HoverKotlin(
            signature = entete.toString(),
            documentation = sections.joinToString("\n").ifEmpty { null },
        )
    }

    /**
     * Le rendu borné d'une section : `Titre : a, b, c` plafonné, l'ellipse
     * « … » clôt la liste tronquée (fiche 018 : champs 8, constantes 20).
     */
    private fun listBornee(title: String, values: List<String>, cap: Int): String {
        val rendered = values.take(cap).joinToString(", ")
        val ellipse = if (values.size > cap) ", …" else ""
        return "$title : $rendered$ellipse"
    }

    /** Le nom SIMPLE d'un FQCN (`java.lang.CharSequence` → `CharSequence`). */
    private fun nameSimple(fqcn: String): String =
        fqcn.substringAfterLast('.').substringAfterLast('$')
}
