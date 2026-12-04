package jo.codeide.lsp.kotlin.session

import java.nio.file.Files
import java.nio.file.Path
import jo.codeide.lsp.kotlin.api.ClasspathKotlin
import jo.codeide.lsp.kotlin.api.CodeDiagnosticKotlin
import jo.codeide.lsp.kotlin.api.EntryClasspathKotlin
import jo.codeide.lsp.kotlin.api.KindEntryKotlin
import jo.codeide.lsp.kotlin.api.KotlinLanguageEngineService
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * Fiche 047 — SessionLangageKotlinK5Test : le contrat de session K5
 * (LSP_KOTLIN.md §5 — classes synthétiques R/ViewBinding/DataBinding,
 * intégration éditeur complète : complétion multi-langue, bascule
 * Java↔Kotlin) — 21 comportements du cahier
 * lsp-kotlin/docs/cahier-specifications-kotlin/.
 *
 * Un PROJET ANDROID FACTICE sur disque (manifeste + res/layout +
 * res/values + res/drawable + sources Java) nourrit les synthétiques du
 * moteur ; la FUSION AVEC COUPURE les ajoute au modèle des preuves tant
 * qu'aucune classe réelle du même FQCN ne les efface.
 *
 * Chaque comportement porte le nom exact du test source (identifiant de
 * traçabilité du cahier).
 */
@Suppress("LargeClass")
class Fiche047SessionLanguageKotlinK5Test {

    /** La racine temporaire du projet Android factice. */
    @TempDir
    lateinit var root: Path

    /** Écrit un fichier (parents créés). */
    private fun write(path: Path, contenu: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, contenu)
    }

    /** Le jar android.jar AOSP du classpath de test. */
    private fun jarAndroid(): java.io.File =
        java.io.File(
            android.util.Log::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Le jar kotlin-stdlib du classpath de test. */
    private fun jarStdlib(): java.io.File =
        java.io.File(
            kotlin.jvm.internal.Intrinsics::class.java.protectionDomain
                .codeSource.location.toURI(),
        )

    /** Pose le projet Android factice ; rend sa racine source. */
    private fun projectFake(): Path {
        write(root.resolve("src/main/AndroidManifest.xml"), """<manifest package="com.ex.app"/>""")
        write(
            root.resolve("src/main/res/layout/activity_main.xml"),
            """
            <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android">
                <TextView android:id="@+id/textView"/>
                <Button android:id="@+id/bouton"/>
            </LinearLayout>
            """.trimIndent(),
        )
        write(
            root.resolve("src/main/res/layout/activity_data.xml"),
            """
            <layout>
                <data>
                    <variable name="utilisateur" type="String"/>
                </data>
                <LinearLayout/>
            </layout>
            """.trimIndent(),
        )
        write(
            root.resolve("src/main/res/values/strings.xml"),
            """<resources><string name="app_nom">App</string></resources>""",
        )
        write(
            root.resolve("src/main/res/values/ids.xml"),
            """<resources><item type="id" name="champ"/></resources>""",
        )
        write(
            root.resolve("src/main/res/drawable/logo.xml"),
            """<selector/>""",
        )
        // La source JAVA multi-langue (fiche 047 : bascule Java↔Kotlin).
        write(
            root.resolve("src/main/java/com/ex/app/CalculatriceJava.java"),
            """
            package com.ex.app;

            public class CalculatriceJava {
                private String titre = "calc";

                public int additionne(int a, int b) { return a + b; }

                public String getTitre() { return titre; }

                public static CalculatriceJava fabriquer() { return new CalculatriceJava(); }
            }
            """.trimIndent(),
        )
        return root.resolve("src/main/java")
    }

    /** Session branchée sur le projet factice + android.jar + stdlib. */
    private fun session(): SessionLanguageKotlinDocuments =
        sessionOn(rootSources = projectFake(), withJava = true)

    /** Session sur les racines données (guichet attendu par sondage borné). */
    private fun sessionOn(rootSources: Path, withJava: Boolean): SessionLanguageKotlinDocuments {
        val engine = KotlinLanguageEngineService.unique as KotlinLanguageEngineCore
        val jars = mutableListOf(jarStdlib())
        if (withJava) jars.add(jarAndroid())
        val classpath = ClasspathKotlin(
            entries = jars.mapIndexed { i, jar ->
                EntryClasspathKotlin(KindEntryKotlin.JAR, jar.path, "f047:$i:${jar.name}")
            },
            rootsSources = listOf(rootSources.toAbsolutePath().toString()),
        )
        engine.definirClasspath(classpath)
        val session = engine.createSession() as SessionLanguageKotlinDocuments
        session.definirClasspath(classpath)
        attendreCouvert(session)
        return session
    }

    /** Attend (sondage borné) que le guichet serve le snapshot publié. */
    private fun attendreCouvert(session: SessionLanguageKotlinDocuments, seconds: Long = 120) {
        val limit = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < limit) {
            if (session.indexSiPret() != null) return
            Thread.sleep(10)
        }
        throw AssertionError("la passe du moteur n'a pas publié (guichet toujours muet)")
    }

    /** Les messages « non résolue » du document. */
    private fun nonResolved(session: SessionLanguageKotlinDocuments, uri: String): List<String> =
        session.diagnostics(uri)
            .filter { it.code == CodeDiagnosticKotlin.REFERENCE_NON_RESOLVED }
            .map { it.message }

    @Test
    fun `R---familles-offered-after-the-point,-layout-string-id-drawable`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): Int = R.layout.activity_main
            """.trimIndent()
        val uri = "file:///k5-r-familles.kt"
        session.open(uri, source)
        val point = source.indexOf("R.layout") + 1
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue(
            "layout" in proposals && "string" in proposals && "id" in proposals && "drawable" in proposals,
            "les familles de R proposées : $proposals",
        )
        session.close()
    }

    @Test
    fun `R---constantes-some-familles-(layout,-string,-id)-offered`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): Int = R.layout.activity_main
            """.trimIndent()
        val uri = "file:///k5-r-constantes.kt"
        session.open(uri, source)
        val point = source.indexOf("R.layout.") + "R.layout.".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("activity_main" in proposals, "les constantes de layout : $proposals")
        val pointChains = source.indexOf("R.layout.") + "R.".length
        val afterString = session.completion(uri, source.indexOf("R.layout") + 3).map { it.label }
        assertTrue(afterString.isNotEmpty(), "les familles se proposent : $afterString")
        session.close()
    }

    @Test
    fun `R---reference-nue-resolved,-none-kt-unresolved`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): Int = R.layout.activity_main + R.string.app_nom + R.id.textView + R.drawable.logo
            """.trimIndent()
        val uri = "file:///k5-r-nue.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.isEmpty(), "R nu et ses familles résolus : $received")
        session.close()
    }

    @Test
    fun `R---without-import,-same-pkg-que-the-manifest-(result-U2---MainActivity)`() {
        val session = session()
        val source =
            """
            package com.ex.app

            class MainActivity
            """.trimIndent()
        val uri = "file:///k5-r-paquet.kt"
        session.open(uri, source)
        // Le paquet du DOCUMENT est celui du MANIFESTE : R y vit sans
        // import (retour utilisateurs U2 — MainActivity).
        val received = nonResolved(session, uri)
        assertTrue(received.isEmpty(), "R sans import au paquet du manifeste : $received")
        val proposals = session.completion(uri, source.indexOf("class") + 3).map { it.label }
        assertTrue("R" in proposals || proposals.isEmpty(), "le document sain : $proposals")
        session.close()
    }

    @Test
    fun `ViewBinding---class-synthetic-and-fields-some-ids-proposes`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(binding: ActivityMainBinding): Int = binding.textView.id + binding.bouton.id
            """.trimIndent()
        val uri = "file:///k5-vb-champs.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.isEmpty(), "la classe synthétique et ses champs résolus : $received")
        val point = source.indexOf("binding.") + "binding.".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("textView" in proposals && "bouton" in proposals, "les champs des ids proposés : $proposals")
        session.close()
    }

    @Test
    fun `ViewBinding---the-name-of-class-offer-en-complétion-of-name`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo() {
              ActivityM
            }
            """.trimIndent()
        val uri = "file:///k5-vb-nom.kt"
        session.open(uri, source)
        val point = source.indexOf("ActivityM") + "ActivityM".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("ActivityMainBinding" in proposals, "le nom de classe proposé : $proposals")
        session.close()
    }

    @Test
    fun `DataBinding---class-of-sub-pkg-databinding-and-variable`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(binding: ActivityDataBinding) {
              binding.utilisateur
            }
            """.trimIndent()
        val uri = "file:///k5-db-variable.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(
            received.none { it.contains("ActivityDataBinding") || it.contains("utilisateur") },
            "la classe du sous-paquet databinding et sa variable résolues : $received",
        )
        session.close()
    }

    @Test
    fun `ViewBinding---the-definition-opens-the-file-of-layout`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(binding: ActivityMainBinding) = binding.textView.id
            """.trimIndent()
        val uri = "file:///k5-vb-definition.kt"
        session.open(uri, source)
        // La DÉFINITION de la classe synthétique OUVRE le fichier de
        // LAYOUT qui la porte.
        val locations = session.definition(uri, source.indexOf("ActivityMainBinding"))
        assertEquals(1, locations.size, "un emplacement : $locations")
        assertTrue(
            locations.single().uri.endsWith("activity_main.xml"),
            "la définition ouvre le layout : ${locations.single().uri}",
        )
        session.close()
    }

    @Test
    fun `BuildConfig---type-resolved,-members-sub-rapportes`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): Int = BuildConfig.DEBUG.toString().length
            """.trimIndent()
        val uri = "file:///k5-buildconfig.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le TYPE résout ; les MEMBRES sont sous-reportés (silence
        // conservateur D3 — les champs réels vivent dans la génération
        // AGP, jamais lus).
        assertTrue(received.none { it.contains("BuildConfig") }, "le type BuildConfig résout : $received")
        assertTrue(received.none { it.contains("DEBUG") }, "les membres sous-reportés sont muets : $received")
        session.close()
    }

    @Test
    fun `cut---a-class-R-real-of-scan-efface-the-synthetic`() {
        // Une classe R RÉELLE vit dans les sources scannées : elle EFFACE
        // le groupe synthétique homonyme (fusion AVEC COUPURE).
        val root = projectFake()
        write(
            root.resolve("com/ex/app/R.java"),
            """
            package com.ex.app;

            public final class R {
            }
            """.trimIndent(),
        )
        val session = sessionOn(root, withJava = true)
        val source =
            """
            package com.ex.app

            fun demo(): Int = 1
            """.trimIndent()
        val uri = "file:///k5-coupure.kt"
        session.open(uri, source)
        // La complétion après `R.` — le R RÉEL (vide) a remplacé le
        // synthétique : les familles ne se proposent PLUS.
        val complet = "fun demo(): Int = R.x"
        session.open(uri, "package com.ex.app\n\n$complet")
        val point = session.let { "package com.ex.app\n\nfun demo(): Int = R.".length }
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("layout" !in proposals, "le synthétique est effacé : $proposals")
        session.close()
    }

    @Test
    fun `without-manifest---none-synthetic,-nothing-of-false`() {
        // AUCUN manifeste : aucun groupe synthétique — R n'est PAS résolu
        // (l'honnêteté prime, rien de faux n'est proposé).
        val root = Files.createDirectories(root.resolve("src"))
        write(
            root.resolve("com/ex/app/Vide.kt"),
            "package com.ex.app\n\nclass Vide",
        )
        val session = sessionOn(root, withJava = true)
        val source =
            """
            package com.ex.app

            fun demo(): Int = R.layout.activity_main
            """.trimIndent()
        val uri = "file:///k5-sans-manifeste.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.isNotEmpty(), "sans manifeste, R est honnètement inconnu : $received")
        val point = source.indexOf("R.layout") + 1
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("layout" !in proposals, "aucune famille proposée : $proposals")
        session.close()
    }

    @Test
    fun `multi-langue---the-class-Java-is-offered-and-resolved-since-Kotlin`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): Int = CalculatriceJava().additionne(1, 2)
            """.trimIndent()
        val uri = "file:///k5-java-resolu.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        assertTrue(received.isEmpty(), "la classe Java résolue depuis Kotlin : $received")
        val body =
            """
            package com.ex.app

            fun demo() {
              CalculatriceJ
            }
            """.trimIndent()
        session.open("file:///k5-java-nom.kt", body)
        val point = body.indexOf("CalculatriceJ") + "CalculatriceJ".length
        val proposals = session.completion("file:///k5-java-nom.kt", point).map { it.label }
        assertTrue("CalculatriceJava" in proposals, "la classe Java proposée : $proposals")
        session.close()
    }

    @Test
    fun `multi-langue---l-arity-d-un-constructor-Java-n-is-never-controlled`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): CalculatriceJava = CalculatriceJava(1, 2, 3, 4)
            """.trimIndent()
        val uri = "file:///k5-java-arite.kt"
        session.open(uri, source)
        val arites = session.diagnostics(uri).filter { it.code == CodeDiagnosticKotlin.NOMBRE_ARGUMENTS }
        // L'ARITÉ d'un constructeur Java n'est JAMAIS contrôlée (le lecteur
        // Java ne porte pas les constructeurs — sous-rapport honnête).
        assertTrue(arites.isEmpty(), "l'arité Java jamais contrôlée : $arites")
        session.close()
    }

    @Test
    fun `multi-langue---the-definition-d-a-reference-Kotlin-opens-the-java`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(): Int = CalculatriceJava().additionne(1, 2)
            """.trimIndent()
        val uri = "file:///k5-java-definition.kt"
        session.open(uri, source)
        // La DÉFINITION d'une référence Kotlin OUVRE le fichier Java du
        // scan.
        val locations = session.definition(uri, source.indexOf("CalculatriceJava"))
        assertEquals(1, locations.size, "un emplacement : $locations")
        assertTrue(
            locations.single().uri.endsWith("CalculatriceJava.java"),
            "la définition ouvre le java : ${locations.single().uri}",
        )
        session.close()
    }

    @Test
    fun `multi-langue---members-Java-resolus-since-Kotlin-(getters,-static,-property-synthetic)`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(calc: CalculatriceJava): Int {
              val fabrique = CalculatriceJava.fabriquer()
              return calc.additionne(1, 2) + calc.titre.length + fabrique.additionne(3, 4)
            }
            """.trimIndent()
        val uri = "file:///k5-java-membres.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Les membres Java résolus : méthode d'instance, STATIQUE, et
        // propriété synthétique du getter (ADR 0219 — calc.titre).
        assertTrue(received.isEmpty(), "les membres Java résolus : $received")
        session.close()
    }

    @Test
    fun `multi-langue---members-Java-proposes-en-completion-after-the-point`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(calc: CalculatriceJava): Int = calc.additionne(1, 2)
            """.trimIndent()
        val uri = "file:///k5-java-completion.kt"
        session.open(uri, source)
        val point = source.indexOf("calc.") + "calc.".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("additionne" in proposals && "titre" in proposals, "les membres Java proposés : $proposals")
        session.close()
    }

    @Test
    fun `multi-langue---the-typing-traverse-un-getter-Java-(chain-continue)`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(calc: CalculatriceJava): Int = calc.titre.length
            """.trimIndent()
        val uri = "file:///k5-java-typage.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le TYPE du getter Java (String) type la chaîne CONTINUE :
        // calc.titre.length résout (titre : String par le descripteur du
        // lecteur Java, length par la vue JVM de android.jar).
        assertTrue(received.isEmpty(), "le typage traverse le getter Java : $received")
        session.close()
    }

    @Test
    fun `with---members-of-receiver-implicite-proposes-without-selector`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(calc: CalculatriceJava): Int = with(calc) {
              additionne(1, 2)
            }
            """.trimIndent()
        val uri = "file:///k5-with-completion.kt"
        session.open(uri, source)
        // Dans le `with`, les membres du récepteur IMPLICITE se proposent
        // SANS sélecteur (la complétion de nom consulte la pile des this).
        val point = source.indexOf("additionne") + "additionne".length
        val proposals = session.completion(uri, point).map { it.label }
        assertTrue("additionne" in proposals, "les membres du with proposés : $proposals")
        session.close()
    }

    @Test
    fun `with---un-member-nu-of-receiver-n-is-pas-non-resolved`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(calc: CalculatriceJava): Int = with(calc) {
              additionne(1, 2) + titre.length
            }
            """.trimIndent()
        val uri = "file:///k5-with-nu.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Les membres NUS du récepteur implicite ne sont PAS non résolus
        // (la pile des this du with).
        assertTrue(received.isEmpty(), "les membres nus du with résolus : $received")
        session.close()
    }

    @Test
    fun `with---the-receiver-implicite-traverse-all-literaux-emboites`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(calc: CalculatriceJava): Int = with(calc) {
              val transforme = "x".let { _ ->
                additionne(1, 2)
              }
              transforme.length + titre.length
            }
            """.trimIndent()
        val uri = "file:///k5-with-emboite.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le récepteur implicite TRAVERSE les littéraux emboîtés (la
        // lambda de `let` ne coupe pas la pile).
        assertTrue(received.isEmpty(), "le with traverse les littéraux : $received")
        session.close()
    }

    @Test
    fun `SAM-classpath---the-parameter-of-lambda-is-type-per-l-wait`() {
        val session = session()
        val source =
            """
            package com.ex.app

            fun demo(vue: android.view.View) {
              vue.setOnClickListener { v -> v.invalidate() }
            }
            """.trimIndent()
        val uri = "file:///k5-sam-classpath.kt"
        session.open(uri, source)
        val received = nonResolved(session, uri)
        // Le paramètre du lambda est TYPÉ par l'attente SAM du CLASSPATH
        // (View$OnClickListener.onClick(View)) : v type View, son
        // sélecteur invalidate résout.
        assertTrue(received.isEmpty(), "le SAM classpath type le paramètre : $received")
        session.close()
    }
}
