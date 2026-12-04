package jo.codeide.lsp.java.completion

import jo.codeide.lsp.java.JavaEngine
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * BANC V-C3 (ADR 0026 — G-012/G-017/G-018) : complétion SMART (type attendu
 * par bindings), TYPEDEF `@IntDef`/`@StringDef`, LITTÉRAUX `R.*`, SECOND
 * appel (membres inaccessibles + imports statiques + projet), CHAÎNE,
 * STATEMENT completion, STATISTIQUES locales opt-in à fenêtre glissante et
 * MÉMOÏSATION des membres binaires.
 *
 * Cas dorés dérivés des fiches de comportement C-03 (S1–S5), C-04 (T1–T3),
 * C-08 (D1–D4) — la vérité terrain qualitative de l'ADR 0030 ; corpus jrt
 * seul (déterministe au bit près), la fixture Android des littéraux `R.*`
 * est le projet mini de V-B.
 */
class CompletionVagueC3Test {

    private companion object {
        val directory: Path = Files.createTempDirectory("vc3")

        val SOURCE_INT_DEF = """
            package demo.autre;

            public @interface IntDef {
                int[] value();
            }
        """.trimIndent()

        val SOURCE_STRING_DEF = """
            package demo.autre;

            public @interface StringDef {
                String[] value();
            }
        """.trimIndent()

        val SOURCE_OTHER = """
            package demo.autre;

            public class Autre {
                public static final int MODE_ON = 1;
                public static final int MODE_OFF = 2;
                public static final int OTHER = 3;
                public static final String KEY_X = "x";
                private int secret = 7;
                public int publicQui = 1;

                public void setMode(@IntDef({MODE_ON, MODE_OFF}) int mode) {
                }
            }
        """.trimIndent()

        val SOURCE_WIDGET2 = """
            package demo.outil;

            public class Widget2 {
                public Widget2 self() {
                    return this;
                }

                public int count() {
                    return 1;
                }

                public Builder builder() {
                    return new Builder();
                }

                public static class Builder {
                    public String text() {
                        return "x";
                    }

                    public int numero() {
                        return 1;
                    }
                }
            }
        """.trimIndent()

        val SOURCE_MAIN = """
            package demo;

            import demo.autre.Autre;
            import demo.outil.Widget2;

            public class Main {
                public static final String KEY_A = "a";
                public static final String KEY_B = "b";
                @demo.autre.StringDef({KEY_A, KEY_B})
                private String key = "k";
                private int compteur = 0;

                public void setKey(String k) {
                    this.key = k;
                }

                public CharSequence construire() {
                    return "x";
                }

                public int melanger(String a, Integer b, int c) {
                    return 0;
                }

                public int melanger(CharSequence x) {
                    return 0;
                }

                public int session() {
                    String nom = "x";
                    int age = 1;
                    Object o = null;
                    String s = ¦
                    return 0;
                }
            }
        """.trimIndent()
    }

    /** Le moteur du banc : sources réelles sur disque (comme une vraie frappe). */
    private fun engine(): JavaEngine {
        val root = directory.resolve("src")
        Files.createDirectories(root.resolve("demo/autre"))
        Files.createDirectories(root.resolve("demo/outil"))
        Files.writeString(root.resolve("demo/Main.java"), SOURCE_MAIN.replace("¦", ""))
        Files.writeString(root.resolve("demo/autre/IntDef.java"), SOURCE_INT_DEF)
        Files.writeString(root.resolve("demo/autre/StringDef.java"), SOURCE_STRING_DEF)
        Files.writeString(root.resolve("demo/autre/Autre.java"), SOURCE_OTHER)
        Files.writeString(root.resolve("demo/outil/Widget2.java"), SOURCE_WIDGET2)
        return JavaEngine(roots = listOf(root))
    }

    /** Complète `SOURCE_MAIN` avec une frappe injectée à la position de session(). */
    private fun completer(engine: JavaEngine, frappe: String): ResponseCompletion {
        val source = SOURCE_MAIN.replace("String s = ¦", frappe)
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        return engine.completer("/demo/Main.java", text, marked)
    }

    // ------------------------------------------------------------------ //
    // Fiche C-03 — smart : filtrage GRADUÉ par type attendu (jamais caché)
    // ------------------------------------------------------------------ //

    @Test
    fun `s1 assignment place the locale compatible en head`() {
        val engine = engine()
        val response = completer(engine, "String cible = ¦;")
        val labels = response.items.map { it.label }
        assertEquals(KindContext.NAME, response.kind)
        assertTrue(labels.isNotEmpty(), "la complétion rend une liste")
        // S1 : `nom` (String) en TÊTE — devant les types (inconnus) et les
        // incompatibles (le plafond honnête de 120 coupe la QUEUE, le total
        // exact voyage : jamais de cachage SILENCIEUX, S5).
        assertEquals("nom", labels.firstOrNull(), "nom (String compatible) en tête — trouvé : ${labels.take(8)}")
        assertEquals(0, response.items.first { it.label == "nom" }.compatibility)
        assertTrue(response.totalAvailable > response.items.size, "le total réel est annoncé (${response.totalAvailable})")
        // le groupe compatible (les String du fichier) domine les types java.lang
        assertTrue(labels.indexOf("nom") < labels.indexOf("Byte"), "nom avant les types inconnus")
        assertTrue(labels.indexOf("key") < labels.indexOf("Byte"), "key (champ String) avant les types inconnus")
    }

    @Test
    fun `s1 bound all members of object retournant string dominent`() {
        val engine = engine()
        val response = completer(engine, "String cible = o.¦;")
        val labels = response.items.map { it.label }
        assertEquals(KindContext.MEMBER, response.kind)
        assertEquals("toString", labels.firstOrNull(), "toString (retour String) en tête — trouvé : ${labels.take(6)}")
        // S5 : les membres incompatibles restent visibles (en bas)
        assertContains(labels, "hashCode")
    }

    @Test
    fun `s2 argument place the locale of type of parameter en head`() {
        val engine = engine()
        val response = completer(engine, "melanger(no¦, null, 0)")
        val labels = response.items.map { it.label }
        assertTrue(labels.indexOf("nom") >= 0, "nom proposé — trouvé : ${labels.take(8)}")
        // l'union des surcharges (String, CharSequence) : `nom` (String) compatible
        assertTrue(
            response.items.first { it.label == "nom" }.compatibility == 0,
            "nom est type-compatible à l'union des surcharges",
        )
    }

    @Test
    fun `s2 union some overloads accepted each type compatible`() {
        val engine = engine()
        // melanger(String, Integer, int) et melanger(CharSequence) : à l'indice 0,
        // l'union est {String, CharSequence} — `nom` (String) convient aux DEUX.
        val response = completer(engine, "melanger(no¦, null, 0)")
        val labels = response.items.map { it.label }
        val name = response.items.first { it.label == "nom" }
        assertEquals(0, name.compatibility, "nom compatible à l'UNION des surcharges")
        // S5 : les candidats inconnus (types Node*) restent visibles, DERRIÈRE
        assertTrue(labels.indexOf("nom") < labels.indexOf("Node"), "nom avant les types inconnus — trouvé : ${labels.take(8)}")
    }

    @Test
    fun `s3 return place l expression of type of result en head`() {
        val engine = engine()
        // la frappe vit dans session() (rend int) : c'est la locale INT qui
        // est type-compatible — le sous-typage S3 est couvert par la locale
        // `nom` dans le banc (affectation CharSequence ci-dessus).
        val response = completer(engine, "return ¦;")
        val labels = response.items.map { it.label }
        assertEquals("age", labels.firstOrNull(), "age (int, type du retour) en tête — trouvé : ${labels.take(8)}")
        assertEquals(0, response.items.first { it.label == "age" }.compatibility)
        assertTrue(labels.indexOf("age") < labels.indexOf("Byte"), "age avant les types inconnus")
    }

    @Test
    fun `s4 ternary inherited l wait of l assignment englobante`() {
        val engine = engine()
        val response = completer(engine, "CharSequence cible = age > 0 ? ¦ : \"x\";")
        val labels = response.items.map { it.label }
        assertEquals("nom", labels.firstOrNull(), "nom en tête (ternaire transparent — l'attente est celle de l'affectation) — trouvé : ${labels.take(8)}")
        assertEquals(0, response.items.first { it.label == "nom" }.compatibility)
    }

    @Test
    fun `s4 lambda attend the result of the method fonctionnelle`() {
        val engine = engine()
        val response = completer(
            engine,
            "java.util.function.Supplier<String> sup = () -> ¦;",
        )
        val labels = response.items.map { it.label }
        assertEquals("nom", labels.firstOrNull(), "nom en tête (Supplier<String>.get rend String) — trouvé : ${labels.take(8)}")
        assertEquals(0, response.items.first { it.label == "nom" }.compatibility)
    }

    // ------------------------------------------------------------------ //
    // Fiche C-04 — typedef @IntDef / @StringDef
    // ------------------------------------------------------------------ //

    @Test
    fun `t1 argument typedef offer all constantes autorisees en head`() {
        val engine = engine()
        val response = completer(engine, "Autre autre = new Autre(); autre.setMode(MODE_O¦);")
        val labels = response.items.map { it.label }
        assertTrue(
            labels.indexOf("MODE_ON") >= 0 && labels.indexOf("MODE_OFF") >= 0,
            "les constantes du typedef sont proposées — trouvé : ${labels.take(8)}",
        )
        val first = response.items.first { it.label == "MODE_ON" }
        assertEquals("typedef", first.marker, "la constante porte le marqueur typedef")
        assertTrue(
            first.editsAdditional.any { it.text.contains("import static demo.autre.Autre.MODE_ON;") },
            "l'import statique voyage en édition additionnelle (T1 : proposée même non importée)",
        )
    }

    @Test
    fun `t2 field typedef offer all constantes en head`() {
        val engine = engine()
        val response = completer(engine, "key = KEY_¦;")
        val labels = response.items.map { it.label }
        assertTrue(
            labels.indexOf("KEY_A") >= 0 && labels.indexOf("KEY_B") >= 0,
            "les constantes du @StringDef du champ sont proposées — trouvé : ${labels.take(8)}",
        )
        val first = response.items.first { it.label == "KEY_A" }
        assertEquals("typedef", first.marker)
        // champ du FICHIER COURANT : aucun import nécessaire
        assertTrue(first.editsAdditional.isEmpty(), "même classe : pas d'import statique")
    }

    @Test
    fun `t3 label of switch on typedef offer all constantes`() {
        val engine = engine()
        val source = SOURCE_MAIN.replace(
            "String s = ¦",
            """
            @demo.autre.IntDef({Autre.MODE_ON, Autre.MODE_OFF}) int mode = Autre.MODE_ON;
            switch (mode) {
                case MO¦
            }
            """.trimIndent(),
        )
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val response = engine.completer("/demo/Main.java", text, marked)
        val labels = response.items.map { it.label }
        assertEquals(KindContext.CASE_LABEL, response.kind)
        assertTrue(
            labels.containsAll(listOf("MODE_ON", "MODE_OFF")),
            "les constantes du typedef du sélecteur sont proposées — trouvé : ${labels}",
        )
    }

    // ------------------------------------------------------------------ //
    // Fiche C-08 — second appel : inaccessibles, statiques importables, projet
    // ------------------------------------------------------------------ //

    @Test
    fun `d1 second call added all members inaccessibles marques and derriere`() {
        val engine = engine()
        val source = SOURCE_MAIN.replace("String s = ¦", "Autre autre = new Autre(); autre.¦;")
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        // PREMIER appel : les accessibles seulement (secret est privé à Autre)
        val first = engine.completer("/demo/Main.java", text, marked)
        val labelsFirst = first.items.map { it.label }
        assertEquals(KindContext.MEMBER, first.kind)
        assertFalse(labelsFirst.contains("secret"), "le membre privé est absent du PREMIER appel — trouvé : ${labelsFirst.take(10)}")
        assertTrue(labelsFirst.contains("publicQui"), "un membre public est proposé — trouvé : ${labelsFirst.take(10)}")
        // SECOND appel à la MÊME position : l'inaccessible s'ajoute, MARQUÉ, DERRIÈRE
        val second = engine.completer("/demo/Main.java", text, marked)
        val labelsSecond = second.items.map { it.label }
        assertContains(labelsSecond, "secret", "le membre privé apparaît au SECOND appel (marqué)")
        val itemSecret = second.items.first { it.label == "secret" }
        assertEquals("inaccessible", itemSecret.marker, "l'inaccessible porte la marque (D1)")
        assertTrue(itemSecret.degrade, "l'inaccessible est dégradé (derrière les accessibles)")
        assertTrue(
            labelsSecond.indexOf("secret") > labelsSecond.indexOf("publicQui"),
            "l'inaccessible passe DERRIÈRE les accessibles",
        )
    }

    @Test
    fun `d2 second call offer all imports static with edit`() {
        val engine = engine()
        // `asse|` en expression : Math.asin est un membre STATIQUE importable
        val first = completer(engine, "double d = asi¦;")
        assertFalse(
            first.items.any { it.label == "asin" },
            "PREMIER appel : pas d'import statique — trouvé : ${first.items.map { it.label }.take(8)}",
        )
        val second = completer(engine, "double d = asi¦;")
        val asin = second.items.firstOrNull { it.label == "asin" }
        assertNotNull(asin, "SECOND appel : Math.asin proposé — trouvé : ${second.items.map { it.label }.take(12)}")
        assertEquals("java.lang.Math.asin", asin.importStaticFqn)
        assertTrue(
            asin.editsAdditional.any { it.text == "import static java.lang.Math.asin;\n" },
            "l'édition d'import statique voyage (insertion compilable, P6)",
        )
    }

    @Test
    fun `d3 third call elargit aux types of project per l index`() {
        val index = IndexFake()
        val root = directory.resolve("src")
        val engine = JavaEngine(
            roots = listOf(root),
            jars = emptyList(),
            jdkHome = null,
            compliance = "17",
            levelRequest = null,
            indexNames = index,
            projectAndroid = null,
        )
        val first = completer(engine, "Object z = Zez¦;")
        assertFalse(first.items.any { it.label == "Zezture" }, "PREMIER appel : le type hors classpath n'est pas proposé")
        completer(engine, "Object z = Zez¦;") // 2e
        val third = completer(engine, "Object z = Zez¦;")
        val zezture = third.items.firstOrNull { it.label == "Zezture" }
        assertNotNull(zezture, "TROISIÈME appel : le type du PROJET (index) est proposé — trouvé : ${third.items.map { it.label }.take(10)}")
        assertEquals("demo.ailleurs.Zezture", zezture.autoImportFqn)
        assertTrue(
            zezture.editsAdditional.any { it.text == "import demo.ailleurs.Zezture;\n" },
            "l'import automatique voyage (D3)",
        )
    }

    @Test
    fun `d4 the change of prefix rouvre the context`() {
        val engine = engine()
        completer(engine, "double d = asi¦;") // 1re
        val second = completer(engine, "double d = asi¦;") // 2e : asin présent
        assertTrue(second.items.any { it.label == "asin" }, "2e appel à la même ancre : import statique présent")
        val otherPrefix = completer(engine, "double d = as¦") // préfixe changé : 1re
        assertFalse(
            otherPrefix.items.any { it.label == "asin" },
            "le compteur RETOMBE à 1 au changement de préfixe (nouveau contexte, D4)",
        )
        val secondBis = completer(engine, "double d = as¦") // 2e à la nouvelle ancre
        assertTrue(secondBis.items.any { it.label == "asin" }, "2e appel à la nouvelle ancre : import statique présent")
    }

    // ------------------------------------------------------------------ //
    // ADR 0026 (b) — chaîne : second saut retournant le type attendu
    // ------------------------------------------------------------------ //

    @Test
    fun `chain offer all methods retournant the type attendu en two jumps`() {
        val engine = engine()
        val response = completer(engine, "String r = new Widget2().b¦;")
        val labels = response.items.map { it.label }
        assertEquals(
            "builder().text()",
            labels.firstOrNull(),
            "la chaîne builder().text() (retour String en deux sauts) domine — trouvé : ${labels.take(6)}",
        )
        // le membre direct `builder` (retour Builder, incompatible) reste présent (S5)
        assertContains(labels, "builder")
    }

    // ------------------------------------------------------------------ //
    // Décision D7 (M1/G-024) — mots-clés de tête de déclaration, fusion stubs
    // ------------------------------------------------------------------ //

    @Test
    fun `d7 all words keys of head of declaration are proposes pendant leur frappe`() {
        val engine = engine()
        // la frappe vit en TÊTE d'une déclaration TOP LEVEL fraîche (le cas
        // M1/G-024 — une tête LOCALE dans un corps de méthode est un artefact
        // de recovery d'ecj : borne documentée USAGE §7.21)
        val complet = SOURCE_MAIN.replace("String s = ¦", "int fin = 0;").replace("¦", "") +
            "\nclass Tete e¦\n"
        val marked = complet.indexOf('¦')
        val text = complet.replace("¦", "")
        val response = engine.completer("/demo/Main.java", text, marked)
        val labels = response.items.map { it.label }
        assertContains(labels, "extends", "le mot-clé extends est proposé pendant sa frappe (D7/M1)")
        // la FUSION : les stubs de la hiérarchie du type en cours restent là
        assertTrue(
            labels.any { it.startsWith("equals(") },
            "les stubs de la hiérarchie accompagnent les mots-clés (fusion D7) — trouvé : ${labels.take(10)}",
        )
        // la frappe « im| » propose implements (même position, autre préfixe)
        val completIm = SOURCE_MAIN.replace("String s = ¦", "int fin = 0;").replace("¦", "") +
            "\nclass Tete im¦\n"
        val responseIm = engine.completer(
            "/demo/Main.java",
            completIm.replace("¦", ""),
            completIm.indexOf('¦'),
        )
        assertContains(responseIm.items.map { it.label }, "implements", "le mot-clé implements est proposé pendant sa frappe")
    }

    @Test
    fun `d7 the clause after implements reste a position of type`() {
        val engine = engine()
        val complet = SOURCE_MAIN.replace("String s = ¦", "int fin = 0;").replace("¦", "") +
            "\nclass Tete implements Ru¦\n"
        val marked = complet.indexOf('¦')
        val text = complet.replace("¦", "")
        val response = engine.completer("/demo/Main.java", text, marked)
        assertEquals(KindContext.TYPE, response.kind, "la clause après implements reste une position de TYPE")
        assertContains(response.items.map { it.label }, "Runnable")
    }

    // ------------------------------------------------------------------ //
    // ADR 0026 (c) — statement completion (geste Ctrl+Shift+Enter)
    // ------------------------------------------------------------------ //

    @Test
    fun `statement completion referme l call and termine l instruction`() {
        val engine = engine()
        val edit = engine.completerInstruction(
            "/demo/Main.java",
            "class A { void m() { repeter(\"monip\",  } }",
            "class A { void m() { repeter(\"monip\", ".length,
        )
        assertNotNull(edit, "une édition est rendue")
        assertEquals("0);", edit.text, "virgule traînante : argument de secours + fermeture + `;`")
        assertEquals("class A { void m() { repeter(\"monip\", ".length, edit.offset)
        assertEquals(edit.offset + edit.text.length, edit.caret)
    }

    @Test
    fun `statement completion referme the literal opened`() {
        val engine = engine()
        val prefix = "class A { void m() { String s = \"hel"
        val edit = engine.completerInstruction("/demo/Main.java", "$prefix } }", prefix.length)
        assertNotNull(edit)
        assertEquals("\";", edit.text, "littéral refermé puis instruction terminée")
    }

    @Test
    fun `statement completion opens the bloc d un word key of control`() {
        val engine = engine()
        val prefix = "class A { void m() { if (a > b"
        val edit = engine.completerInstruction("/demo/Main.java", "$prefix ) } }", prefix.length)
        assertNotNull(edit)
        assertEquals(") {", edit.text, "liste refermée puis bloc ouvert")
    }

    @Test
    fun `statement completion termine l instruction nue and se tait quand complete`() {
        val engine = engine()
        val nue = engine.completerInstruction("/demo/Main.java", "class A { void m() { return", "class A { void m() { return".length)
        assertNotNull(nue, "une instruction nue est terminée")
        assertEquals(";", nue.text)
        val complete = engine.completerInstruction(
            "/demo/Main.java",
            "class A { void m() { int x = 1; } }",
            "class A { void m() { int x = 1;".length,
        )
        assertNull(complete, "une instruction déjà terminée ne rend RIEN (jamais d'édition vide)")
    }

    // ------------------------------------------------------------------ //
    // ADR 0026 (g) — statistiques locales opt-in, fenêtre glissante
    // ------------------------------------------------------------------ //

    @Test
    fun `counter d usage ne compte que the window glissante`() {
        val file = Files.createTempDirectory("stats").resolve("usages.txt")
        var now = 1_000_000L
        val counter = CounterUsage(file, windowMs = 1_000, clock = { now })
        counter.increment("length")
        counter.increment("length")
        assertEquals(2, counter.compter("length"), "les usages récents comptent")
        now += 2_000
        assertEquals(0, counter.compter("length"), "les usages hors fenêtre s'éteignent")
        counter.increment("length")
        assertEquals(1, counter.compter("length"), "le nouvel usage compte")
        // Persistance : un compteur neuf sur le même fichier voit l'usage récent
        val recharge = CounterUsage(file, windowMs = 1_000, clock = { now })
        assertEquals(1, recharge.compter("length"), "l'état persiste (fichier local opt-in)")
        counter.purger()
        assertEquals(0, counter.compter("length"), "la purge vide tout")
    }

    // ------------------------------------------------------------------ //
    // Mémoïsation des membres binaires (reste consigné du PV 1.6.0)
    // ------------------------------------------------------------------ //

    @Test
    fun `memo members binaries two calls same verdict`() {
        val engine = engine()
        val source = SOURCE_MAIN.replace("String s = ¦", "String v = \"a\"; int n = v.compare¦;")
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val first = engine.completer("/demo/Main.java", text, marked)
        assertEquals(KindContext.MEMBER, first.kind)
        // Membres de java.lang.String (BINAIRE jrt) : le second appel passe par
        // le MÉMO — même verdict, mêmes libellés (l'ordre déterministe est gelé).
        val second = engine.completer("/demo/Main.java", text, marked)
        assertEquals(first.items.map { it.label }, second.items.map { it.label })
        assertContains(first.items.map { it.label }, "compareTo")
        // et l'épreuve d'accessibilité SURVIT au mémo (les niveaux y sont consignés)
        val sourceOther = SOURCE_MAIN.replace("String s = ¦", "Autre a = new Autre(); a.pub¦;")
        val markedOther = sourceOther.indexOf('¦')
        engine.completer("/demo/Main.java", sourceOther.replace("¦", ""), markedOther)
        val secondOther = engine.completer("/demo/Main.java", sourceOther.replace("¦", ""), markedOther)
        assertContains(secondOther.items.map { it.label }, "publicQui")
        assertFalse(secondOther.items.map { it.label }.contains("secret"), "le privé reste absent du premier appel APRES mémoïsation d'un autre type")
    }

    // ------------------------------------------------------------------ //
    // Mémoïsation des membres binaires — TRANSCRIPT de latence (R5 : la
    // mesure voyage dans la sortie du test, aucune valeur fabriquée)
    // ------------------------------------------------------------------ //

    @Test
    fun `memo members binaries transcript of latency`() {
        val engine = engine()
        val source = SOURCE_MAIN.replace("String s = ¦", "String v = \"a\"; int n = v.compare¦;")
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        // chauffer l'ENVIRONNEMENT (autre préfixe, autre ancre) — le MÉMO des
        // membres de java.lang.String reste froid pour l'ancre mesure.
        engine.completer("/demo/Main.java", text.replace("v.compare", "v.length"), text.replace("v.compare", "v.length").indexOf("v.length") + 8)
        val echantillons = mutableListOf<Long>()
        repeat(12) { tour ->
            val s = if (tour % 2 == 0) text else text.replace("v.compare", "v.compareTo")
            val o = if (tour % 2 == 0) marked else s.indexOf("v.compareTo") + "v.compareTo".length
            val start = System.nanoTime()
            engine.completer("/demo/Main.java", s, o)
            if (tour >= 2) echantillons.add((System.nanoTime() - start) / 1_000_000)
        }
        val sorted = echantillons.sorted()
        println(
            "MEMO membres binaires (java.lang.String, mémo chaud) : p50=%.2f ms, max=%.2f ms (%d échantillons)".format(
                sorted[sorted.size / 2].toDouble(),
                sorted.last().toDouble(),
                sorted.size,
            ),
        )
    }

    // ------------------------------------------------------------------ //
    // ADR 0026 (f) — littéraux R.* (fixture mini de V-B)
    // ------------------------------------------------------------------ //

    @Test
    fun `literal of chain en position StringRes offer all names of ressources`() {
        val mini = Path.of("src/test/resources/projetandroid/mini/app/src/main/java")
        val contract = jo.codeide.lsp.java.androidproject.ModelAndroidDerived.derive(listOf(mini))!!
        val engine = JavaEngine(listOf(mini), emptyList(), null, "17", null, null, contract)
        val source = """
            package com.exemple.mini;

            public class Nav {
                @interface StringRes {}
                static void titre(@StringRes int res) {}
                void m() {
                    titre("sal¦");
                }
            }
        """.trimIndent()
        val marked = source.indexOf('¦')
        val text = source.replace("¦", "")
        val response = engine.completer("/com/exemple/mini/Nav.java", text, marked)
        assertEquals(KindContext.LITERAL_RESSOURCE, response.kind, "le littéral en position @StringRes est reconnu")
        assertEquals(listOf("salut"), response.items.map { it.label }, "le nom de ressource du référentiel est proposé (R.string.salut)")
        assertEquals("R.string.salut", response.items.first().detail)
    }

    @Test
    fun `literal non annote reste muet (behavior d before V-C3)`() {
        val engine = engine()
        val response = completer(engine, "String v = \"sal¦")
        assertEquals(KindContext.UNKNOWN, response.kind, "un littéral sans annotation reste INCONNU (liste vide honnête)")
        assertTrue(response.items.isEmpty())
    }
}

/** L'index factice du 3e appel (D3) : UN type de projet hors classpath. */
private class IndexFake : jo.codeide.lsp.java.IndexNames {
    override fun isPret(): Boolean = true
    override fun addObserverPret(observer: () -> Unit) = observer()
    override fun jarOf(fqcn: String): String? = null
    override fun namesPerPrefix(prefix: String, limit: Int): List<String> =
        if ("Zezture".startsWith(prefix)) listOf("Zezture") else emptyList()
    override fun fqnsForSimpleName(name: String): List<String> =
        if (name == "Zezture") listOf("demo.ailleurs.Zezture") else emptyList()
    override fun isPkg(pkg: String): Boolean = pkg == "demo.ailleurs"
    override fun subPkgsDirects(pkg: String): List<String> = emptyList()
    override fun typesInPkg(pkg: String): List<String> =
        if (pkg == "demo.ailleurs") listOf("demo.ailleurs.Zezture") else emptyList()
    override fun membersStatic(fqcn: String): List<String> = emptyList()
}
