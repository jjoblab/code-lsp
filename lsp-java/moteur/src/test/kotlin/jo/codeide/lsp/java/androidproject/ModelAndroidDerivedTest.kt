package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Dérivateur disque + lecteur XML tolérant + référentiel de ressources
 * (vague V-B1 — ADR 0020, décision D2) : le moteur connaît le projet
 * Android SANS Gradle. Cas dorés versionnés sur la fixture `mini`
 * (module complet miniature) et le banc réel `lsp-java/bancs/projet-android`.
 *
 * Oracle des attentes : les règles AGP 8 documentées (référence §B10 pour
 * le contrat, §B8 pour le référentiel) et les fichiers de la fixture —
 * jamais de sortie AGP exécutée (aucun build dans ce banc).
 */
class ModelAndroidDerivedTest {

    private companion object {
        /** La fixture mini (chemin relatif au module :java). */
        val MINI: Path = Path.of("src/test/resources/projetandroid/mini/app/src/main/java")

        /** Le banc projet Android réel (racine des sources :app). */
        val MONIP: Path =
            sequenceOf(
                Path.of("../bancs/projet-android/app/src/main/java"),
                Path.of("../../bancs/projet-android/app/src/main/java"),
            ).firstOrNull { Files.isDirectory(it) } ?: Path.of("inexistant")

        /** Vrai ssi le banc réel est présent (checkout complet). */
        val MONIP_PRESENT: Boolean = Files.isDirectory(MONIP)
    }

    // ------------------------------------------------------------------ //
    // Lecteur XML tolérant
    // ------------------------------------------------------------------ //

    @Test
    fun `the reader xml rend elements attributes and positions of values`() {
        val xml = """<LinearLayout a="x" b='y'><TextView android:id="@+id/t"/></LinearLayout>"""
        val reader = ReaderXmlTolerant(xml)
        val events = mutableListOf<ReaderXmlTolerant.EventXml>()
        while (true) {
            events.add(reader.following() ?: break)
        }
        assertEquals(4, events.size, "début(LinearLayout), début(TextView), fin, fin")
        val start = events[0] as ReaderXmlTolerant.EventXml.Start
        assertEquals("LinearLayout", start.name)
        assertEquals("x", start.attributes["a"])
        assertEquals("y", start.attributes["b"])
        // La position de la valeur de a désigne le 'x' dans la source.
        assertEquals(xml.indexOf('x'), start.positionsValues["a"])
        val view = events[1] as ReaderXmlTolerant.EventXml.Start
        assertEquals("TextView", view.name)
        assertEquals("@+id/t", view.attributes["id"])
        assertEquals(xml.indexOf("@+id/t"), view.positionsValues["id"])
    }

    @Test
    fun `the reader xml decode entities cdata and supporte the tronque`() {
        // Entités prédéfinies + numérique + CDATA + commentaire + PI.
        val xml = "<r t=\"a &amp; b &#65;\"> <![CDATA[ <brut> ]]> <?pi ignore?> <!-- c --> </r>"
        val reader = ReaderXmlTolerant(xml)
        val events = mutableListOf<ReaderXmlTolerant.EventXml>()
        while (true) {
            events.add(reader.following() ?: break)
        }
        val start = events[0] as ReaderXmlTolerant.EventXml.Start
        assertEquals("a & b A", start.attributes["t"])
        assertTrue(events.any { it is ReaderXmlTolerant.EventXml.Text && it.contenu.contains("<brut>") }, "CDATA rendu comme texte")

        // Document tronqué : pas d'exception, ce qui est lu est rendu.
        val tronque = ReaderXmlTolerant("<a><b att=\"v")
        var vus = 0
        while (true) {
            tronque.following() ?: break
            vus++
        }
        assertTrue(vus >= 1, "au moins l'élément <a> est rendu")
    }

    // ------------------------------------------------------------------ //
    // Dérivateur disque
    // ------------------------------------------------------------------ //

    @Test
    fun `the differentiator lit the contract complet of module mini`() {
        val contract = ModelAndroidDerived.derive(listOf(MINI))

        assertNotNull(contract, "mini est un module Android (plugin + manifest + res/)")
        assertEquals("com.exemple.mini", contract.namespace)
        assertEquals("com.exemple.mini", contract.applicationId)
        assertEquals(21, contract.minSdk)
        assertEquals(34, contract.targetSdk)
        assertEquals(34, contract.compileSdk)
        assertTrue(contract.viewBinding, "viewBinding = true (KTS)")
        assertTrue(contract.buildConfig, "buildConfig = true (KTS)")
        assertFalse(contract.dataBinding, "dataBinding absent = défaut AGP 8 (faux)")
        assertTrue(contract.nonTransitiveRClass, "défaut AGP 8")
        assertTrue(contract.active, "namespace + res/ ⇒ classes light actives")
        assertTrue(
            contract.directoriesRes.any { it.endsWith("src/main/res") },
            "res/ par convention src/main/res",
        )
        assertEquals(1, contract.directoriesRes.size, "aucun srcDirs additionnel déclaré")
        assertNotNull(contract.manifest)
    }

    @Test
    fun `the differentiator rend null on un module non android`() {
        val directory = Files.createTempDirectory("derive-non-android")
        try {
            Files.createDirectories(directory.resolve("src/main/java"))
            assertNull(ModelAndroidDerived.derive(listOf(directory.resolve("src/main/java"))))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the differentiator lit the bench real monip - dataBinding and viewBinding all two actifs`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(MONIP_PRESENT, "banc projet-android absent du checkout")
        val contract = ModelAndroidDerived.derive(listOf(MONIP))

        assertNotNull(contract)
        assertEquals("com.example.monip", contract.namespace)
        assertEquals(24, contract.minSdk)
        assertEquals(34, contract.targetSdk)
        assertEquals(34, contract.compileSdk)
        assertTrue(contract.dataBinding)
        assertTrue(contract.viewBinding)
        assertFalse(contract.buildConfig, "défaut AGP 8 : pas de BuildConfig sans buildFeatures")
    }

    // ------------------------------------------------------------------ //
    // Référentiel de ressources (fixture mini — oracle : la fixture elle-même)
    // ------------------------------------------------------------------ //

    @Test
    fun `the repository enumere all resources per type - regles aapt`() {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!
        val repository = RepositoryResources(contract.directoriesRes)

        assertEquals(setOf("ecran_donnees", "ecran_principal"), repository.names("layout"))
        assertEquals(
            setOf("app_nom", "salut", "pluriel_zero"),
            repository.names("string"),
        )
        assertEquals(setOf("fond", "texte"), repository.names("color"))
        assertEquals(setOf("marge", "taille_titre"), repository.names("dimen"))
        assertEquals(setOf("mode_nuit"), repository.names("bool"))
        assertEquals(setOf("nb_colonnes"), repository.names("integer"))
        assertEquals(setOf("jours", "poids"), repository.names("array"))
        assertEquals(setOf("nb_messages"), repository.names("plurals"))
        assertEquals(setOf("Theme_Mini"), repository.names("style"), "règle aapt : le point devient un underscore")
        assertEquals(setOf("Exemple", "Exemple_libelle", "Exemple_poidsMax"), repository.names("styleable"), "trois familles de champs")
        assertEquals(setOf("ic_logo"), repository.names("drawable"))
        assertEquals(setOf("menu_principal"), repository.names("menu"))
        // ids : layouts (2 configs) + menu + values/ids.xml — dédoublonnés.
        assertEquals(
            setOf("text_titre", "bouton_valider", "vue_perso", "vue_anonyme", "action_parametres"),
            repository.names("id"),
        )
    }

    @Test
    fun `the repository extracted all metadonnees of binding - types variables and view per configuration`() {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!
        val repository = RepositoryResources(contract.directoriesRes)
        val binding = repository.binding("ecran_principal")

        assertNotNull(binding)
        assertFalse(binding.isDataBinding, "racine <LinearLayout> : view binding")
        assertEquals("android.widget.TextView", binding.views["text_titre"])
        assertEquals("android.widget.Button", binding.views["bouton_valider"])
        // tools:viewBindingType PRIME sur la balise (règle B9).
        assertEquals("com.exemple.mini.VueLiee", binding.views["vue_perso"])
        // Même type dans la configuration land : le champ reste TextView.
        assertEquals(2, binding.files.size, "layout + layout-land")
        assertTrue(binding.variables.isEmpty(), "pas de <data> en view binding")
    }

    @Test
    fun `the repository vise all targets exactes - offsets some declarations`() {
        val contract = ModelAndroidDerived.derive(listOf(MINI))!!
        val repository = RepositoryResources(contract.directoriesRes)

        val (fileLayout, offsetLayout) = repository.target("layout", "ecran_principal")!!
        assertTrue(fileLayout.endsWith("res/layout/ecran_principal.xml"), "le PRINCIPAL d'abord")

        val (fileId, offsetId) = repository.target("id", "text_titre")!!
        val text = Files.readString(fileId)
        assertTrue(
            text.regionMatches(offsetId, "text_titre", 0, "text_titre".length),
            "l'offset désigne le NOM dans la valeur de android:id (@+id/…)",
        )

        val (fileString, offsetString) = repository.target("string", "app_nom")!!
        val textValues = Files.readString(fileString)
        assertTrue(textValues.regionMatches(offsetString, "app_nom", 0, 6), "l'offset désigne la valeur de name")

        val styleable = repository.targetStyleable("Exemple", "libelle")!!
        assertTrue(styleable.first.endsWith("ressources.xml"))
    }

    @Test
    fun `the maj ciblee rafraichit un file without rescan - and reste idempotente`() {
        val directory = Files.createTempDirectory("referentiel-maj")
        try {
            val res = Files.createDirectories(directory.resolve("res/layout"))
            val layout = res.resolve("ecran.xml")
            Files.writeString(layout, "<LinearLayout><TextView android:id=\"@+id/a\"/></LinearLayout>")
            val repository = RepositoryResources(listOf(res))
            assertEquals(setOf("a"), repository.names("id"))

            // didChange : l'id a change de nom.
            Files.writeString(layout, "<LinearLayout><TextView android:id=\"@+id/b\"/><Button android:id=\"@+id/c\"/></LinearLayout>")
            repository.refreshFile(layout)
            assertEquals(setOf("b", "c"), repository.names("id"), "l'ancien id a disparu, les nouveaux sont là")
            assertEquals(setOf("ecran"), repository.names("layout"))

            // Idempotence (P2 étendu aux XML) : re-rafrachir le même contenu.
            repository.refreshFile(layout)
            assertEquals(setOf("b", "c"), repository.names("id"))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the repository of bench monip equivoque the R generated of bench - zero deviation`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(MONIP_PRESENT, "banc projet-android absent du checkout")
        val contract = ModelAndroidDerived.derive(listOf(MONIP))!!
        val repository = RepositoryResources(contract.directoriesRes)

        // Oracle : lsp-java/bancs/projet-android-genere/com/example/monip/R.java —
        // le simulacre commis de la sortie AGP (layout + id, uniquement).
        assertEquals(setOf("activity_main"), repository.names("layout"))
        assertEquals(setOf("text_titre"), repository.names("id"))
        val binding = repository.binding("activity_main")!!
        assertTrue(binding.isDataBinding, "racine <layout> : data binding")
        assertEquals("android.widget.TextView", binding.views["text_titre"])
        assertEquals(listOf("liaison" to "com.example.monip.Greeter"), binding.variables)
    }
}
