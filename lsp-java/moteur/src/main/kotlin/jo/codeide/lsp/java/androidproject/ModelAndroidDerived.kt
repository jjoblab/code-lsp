package jo.codeide.lsp.java.androidproject

import java.nio.file.Files
import java.nio.file.Path

/**
 * Dérivateur DISQUE du contrat Android (vague V-B — ADR 0020 option 1,
 * décision D2) : avant toute sync Gradle, un parseur TEXTE TOLÉRANT des
 * fichiers `build.gradle(.kts)` + `AndroidManifest.xml` + conventions de
 * sourceSets produit le même contrat que la sync hôte — le moteur est
 * intelligent sans Gradle (axe de dépassement §0.1-2 : « il ne connaît pas
 * le code » sur un projet jamais buildé).
 *
 * **Règles de tolérance** (R1 de l'ADR — « parseur texte cassé par des DSL
 * exotiques ») :
 *  - chaque champ est extrait INDÉPENDAMMENT par motif, pas par grammaire :
 *    un bloc incompréhensible n'empêche jamais les autres champs ;
 *  - les commentaires (ligne et bloc) et les chaînes brutes sont écartés
 *    avant l'extraction ;
 *  - les notations KTS ET Groovy sont reconnues (`viewBinding = true`,
 *    `isViewBinding = true`, `minSdk 24`, `minSdkVersion = 24`…) ;
 *  - un champ introuvable garde sa valeur par défaut AGP 8 — le contrat
 *    dérivé est un REPLI, jamais une vérité fragile : dès que la sync
 *    livre `ModuleLsp.android`, elle PRIME (R3).
 *
 * La détection du module : depuis chaque racine source, remonter jusqu'au
 * dossier portant `build.gradle(.kts)` (borné — un `settings.gradle` arrête
 * la remontée : racine projet, pas module).
 */
public object ModelAndroidDerived {

    /** Bornage de la remontée dossiers (racine → module). */
    private const val DEPTH_MAX: Int = 8

    /**
     * Dérive le contrat Android d'un module depuis SES racines sources.
     *
     * @param racines les racines sources du module (p. ex.
     *   `<module>/src/main/java`) ; la première racine ANDROID décide.
     * @return le contrat dérivé, ou `null` si le module n'est pas Android
     *   (aucun build Gradle Android, aucun manifest, aucun `res/`).
     */
    public fun derive(roots: List<Path>): ContractAndroidEngine? {
        for (root in roots) {
            val contract = deriveDuneRoot(root) ?: continue
            return contract
        }
        return null
    }

    /** Dérivation depuis UNE racine (retourne null si non-Android). */
    private fun deriveDuneRoot(root: Path): ContractAndroidEngine? {
        val directoryModule = findDirectoryModule(root) ?: return null
        val textBuild = lireBuild(directoryModule)
        val manifest = findManifest(directoryModule)
        val resDefaut = directoryModule.resolve("src/main/res")
        val directoriesRes = extractSrcDirsRes(textBuild, directoryModule)
        val isAndroid =
            textBuild?.let { containsBlocAndroid(it) } == true ||
                manifest != null ||
                Files.isDirectory(resDefaut)
        if (!isAndroid) return null

        val namespace = extractValue(textBuild, setOf("namespace"))
            ?: manifest?.let { lirePackageManifest(it) }
            ?: ""
        if (namespace.isEmpty()) return null

        val applicationId = extractValue(textBuild, setOf("applicationId"))
        val minSdk = extractInteger(textBuild, setOf("minSdk", "minSdkVersion"))
        val targetSdk = extractInteger(textBuild, setOf("targetSdk", "targetSdkVersion"))
        val compileSdk =
            extractInteger(textBuild, setOf("compileSdk", "compileSdkVersion"))
                ?: compilerSinceName(directoryModule)
        val directoriesResFinal =
            (if (Files.isDirectory(resDefaut)) listOf(resDefaut) else emptyList()) +
                directoriesRes.filter { it != resDefaut }
        return ContractAndroidEngine(
            namespace = namespace,
            applicationId = applicationId,
            minSdk = minSdk,
            targetSdk = targetSdk,
            compileSdk = compileSdk,
            directoriesRes = directoriesResFinal.distinct(),
            manifest = manifest,
            viewBinding = extractBooleen(textBuild, setOf("viewBinding", "isViewBinding")),
            dataBinding = extractBooleen(textBuild, setOf("dataBinding", "isDataBinding")),
            buildConfig = extractBooleen(textBuild, setOf("buildConfig", "isBuildConfig")),
        )
    }

    // ------------------------------------------------------------------ //
    // Localisation des fichiers
    // ------------------------------------------------------------------ //

    /** Remonte depuis une racine jusqu'au dossier du module Gradle. */
    private fun findDirectoryModule(root: Path): Path? {
        var current: Path? = root.toAbsolutePath().normalize()
        if (!Files.isDirectory(current)) current = current?.parent
        var depth = 0
        while (current != null && depth < DEPTH_MAX) {
            if (Files.isRegularFile(current.resolve("build.gradle.kts")) ||
                Files.isRegularFile(current.resolve("build.gradle"))
            ) {
                return current
            }
            // settings.gradle(.kts) = racine PROJET : au-dessus, ce ne sont
            // plus les modules — arrêt honnête.
            if (Files.isRegularFile(current.resolve("settings.gradle.kts")) ||
                Files.isRegularFile(current.resolve("settings.gradle"))
            ) {
                return null
            }
            current = current.parent
            depth++
        }
        return null
    }

    /** Le contenu du build.gradle(.kts) du module (null si illisible). */
    private fun lireBuild(directoryModule: Path): String? =
        sequenceOf("build.gradle.kts", "build.gradle")
            .map { directoryModule.resolve(it) }
            .firstOrNull { Files.isRegularFile(it) }
            ?.let {
                try {
                    Files.readString(it, Charsets.UTF_8)
                } catch (_: Exception) {
                    null
                }
            }

    /** Le manifest principal du module (src/main/AndroidManifest.xml). */
    private fun findManifest(directoryModule: Path): Path? =
        directoryModule.resolve("src/main/AndroidManifest.xml").takeIf { Files.isRegularFile(it) }

    /** Le `package="…"` du manifest (AGP < 8 — repli namespace). */
    private fun lirePackageManifest(manifest: Path): String? =
        try {
            val text = Files.readString(manifest, Charsets.UTF_8)
            READER_PACKAGE.find(text)?.groupValues?.get(1)
        } catch (_: Exception) {
            null
        }

    /** Vrai si le build Gradle déclare le plugin Android. */
    private fun containsBlocAndroid(text: String): Boolean =
        "com.android.application" in text ||
            "com.android.library" in text ||
            PATTERN_BLOC_ANDROID.containsMatchIn(withoutComments(text))

    /** compileSdk déduit du nom de dossier res/android ? Honnête : non — null. */
    private fun compilerSinceName(@Suppress("UNUSED_PARAMETER") directoryModule: Path): Int? = null

    // ------------------------------------------------------------------ //
    // Extraction tolérante
    // ------------------------------------------------------------------ //

    /** Une valeur quotée d'un des noms de propriété (`namespace = "…"`, `namespace "…"`). */
    private fun extractValue(
        text: String?,
        names: Set<String>,
    ): String? {
        if (text == null) return null
        for (name in names) {
            val pattern = Regex("(?:^|[^\\w.])$name(?:Version)?\\s*(?:=\\s*)?[\"']([^\"']+)[\"']")
            pattern.find(withoutComments(text))?.groupValues?.get(1)?.let { return it }
        }
        return null
    }

    /** Un entier d'un des noms de propriété (`minSdk = 24`, `minSdkVersion 24`). */
    private fun extractInteger(
        text: String?,
        names: Set<String>,
    ): Int? {
        if (text == null) return null
        for (name in names) {
            val pattern = Regex("(?:^|[^\\w.])$name(?:Version)?\\s*(?:=\\s*)?(\\d+)\\b")
            pattern.find(withoutComments(text))?.groupValues?.get(1)?.let { return it.toIntOrNull() }
        }
        return null
    }

    /**
     * Un booléen d'un des noms de propriété — cherché DANS le bloc
     * `buildFeatures { … }` (borné par accolades équilibrées) :
     * `viewBinding = true`, `isDataBinding = true`.
     */
    private fun extractBooleen(
        text: String?,
        names: Set<String>,
    ): Boolean {
        if (text == null) return false
        val bloc = blocBalise(withoutComments(text), "buildFeatures") ?: return false
        for (name in names) {
            val pattern = Regex("(?:^|[^\\w.])$name\\s*=\\s*true\\b")
            if (pattern.containsMatchIn(bloc)) return true
        }
        return false
    }

    /**
     * Les dossiers `res` additionnels des sourceSets :
     * `res.srcDirs = […]`, `res.srcDirs += '…'`, `res.srcDirs("…")`,
     * `res.srcDirs("a", "b")` — résolus RELATIFS au dossier module.
     */
    private fun extractSrcDirsRes(
        text: String?,
        directoryModule: Path,
    ): List<Path> {
        if (text == null) return emptyList()
        val nettoye = withoutComments(text)
        val result = mutableListOf<Path>()
        for (occurrence in Regex("res\\.srcDirs").findAll(nettoye)) {
            // La déclaration vit sur la même « ligne logique » : jusqu'au
            // crochet/parenthèse fermant après l'occurrence.
            val end = minOf(nettoye.length, occurrence.range.last + 1 + 240)
            val segment = nettoye.substring(occurrence.range.last + 1, end)
            for (path in Regex("[\"']([^\"']+)[\"']").findAll(segment)) {
                val raw = path.groupValues[1]
                val resolved = directoryModule.resolve(raw).normalize()
                if (Files.isDirectory(resolved)) result.add(resolved)
            }
        }
        return result
    }

    /** Le bloc `nom { … }` (accolades équilibrées), ou null. */
    private fun blocBalise(
        text: String,
        name: String,
    ): String? {
        val occurrence = Regex("(?:^|[^\\w.])$name\\s*\\{").find(text) ?: return null
        var depth = 1
        var i = occurrence.range.last + 1
        val start = i
        while (i < text.length && depth > 0) {
            when (text[i]) {
                '{' -> depth++
                '}' -> depth--
            }
            i++
        }
        return if (depth == 0) text.substring(start, i - 1) else null
    }

    /** Écarte les commentaires ligne et bloc (les chaînes sont conservées). */
    private fun withoutComments(text: String): String =
        text
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
            .replace(Regex("//[^\n]*"), " ")

    private val READER_PACKAGE = Regex("package\\s*=\\s*\"([^\"]+)\"")

    private val PATTERN_BLOC_ANDROID = Regex("""\bandroid\s*\{""")
}
