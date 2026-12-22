package com.studiovideo.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class ErreurStudio(message: String) : Exception(message)

/** Accès internet (sans bibliothèque externe). */
object Http {
    private const val UA = "StudioVideoAndroid/1.0"

    class Reponse(val code: Int, val corps: ByteArray, val reessayerApres: Int?) {
        val texte: String get() = String(corps, Charsets.UTF_8)
    }

    fun requete(url: String, methode: String = "GET", corps: String? = null,
                entetes: Map<String, String> = emptyMap(), delaiLecture: Int = 180_000): Reponse {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = methode
            c.connectTimeout = 30_000
            c.readTimeout = delaiLecture
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            entetes.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (corps != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(corps.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val flux = if (code in 200..299) c.inputStream else c.errorStream
            val data = flux?.use { it.readBytes() } ?: ByteArray(0)
            return Reponse(code, data, c.getHeaderField("Retry-After")?.toIntOrNull())
        } catch (e: java.net.UnknownHostException) {
            throw ErreurStudio("Pas de connexion internet.")
        } catch (e: java.net.SocketTimeoutException) {
            throw ErreurStudio("Le serveur met trop de temps à répondre. Réessaie.")
        } finally {
            c.disconnect()
        }
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** Écriture des scripts avec Groq (gratuit). */
object Groq {
    private const val URL_API = "https://api.groq.com/openai/v1/chat/completions"
    private val MODELES = listOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile", "openai/gpt-oss-20b")

    /** Renvoie le texte écrit par l'IA. recherche = vérification des faits sur le web si possible. */
    fun ecrire(cle: String, prompt: String, recherche: Boolean, journal: (String) -> Unit): String {
        if (cle.isBlank()) throw ErreurStudio("Ajoute ta clé Groq dans Réglages (gratuite sur console.groq.com).")
        if (recherche) {
            try {
                return appel(cle, MODELES[0], prompt, true)
            } catch (e: ErreurStudio) {
                if (e.message?.contains("Clé Groq") == true) throw e
                journal("Recherche web indisponible, écriture à partir des articles trouvés…")
            }
        }
        var derniere: ErreurStudio? = null
        for (m in MODELES) {
            try {
                return appel(cle, m, prompt, false)
            } catch (e: ErreurStudio) {
                derniere = e
                if (e.message?.contains("modèle", ignoreCase = true) != true) break
            }
        }
        throw derniere ?: ErreurStudio("Écriture impossible.")
    }

    private fun appel(cle: String, modele: String, prompt: String, outils: Boolean): String {
        val corps = JSONObject().apply {
            put("model", modele)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            put("max_tokens", 4000)
            put("temperature", 0.8)
            if (outils) {
                put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                put("tool_choice", "required")
            }
        }.toString()
        for (essai in 0 until 3) {
            val r = Http.requete(URL_API, "POST", corps, mapOf("Authorization" to "Bearer $cle"))
            when {
                r.code == 200 -> {
                    val msg = JSONObject(r.texte).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                    return msg.optString("content")
                }
                r.code == 401 -> throw ErreurStudio("Clé Groq invalide : vérifie-la dans Réglages.")
                r.code == 429 && essai < 2 -> Thread.sleep(1000L * min(60, r.reessayerApres ?: 20))
                r.code == 429 -> throw ErreurStudio("Limite gratuite de Groq atteinte : réessaie dans quelques minutes.")
                r.code == 404 || r.texte.contains("model", ignoreCase = true) && r.code == 400 ->
                    throw ErreurStudio("Groq : modèle indisponible ($modele).")
                else -> throw ErreurStudio("Groq a répondu une erreur ${r.code} : ${r.texte.take(200)}")
            }
        }
        throw ErreurStudio("Groq ne répond pas.")
    }
}

/** Article et sujet d'actualité. */
class Article(val titre: String, val source: String, val url: String, val date: Long)
class Sujet(val titre: String, val articles: List<Article>, val sources: Set<String>, val chaleur: Double)

object Actus {
    private val MOTS_VIDES = setOf("le", "la", "les", "un", "une", "des", "de", "du", "et", "en", "au", "aux", "pour",
        "par", "sur", "dans", "avec", "qui", "que", "est", "son", "sa", "ses", "plus", "pas", "nouveau", "nouvelle",
        "the", "of", "and", "to", "in", "for", "on", "with", "is", "are", "new", "how", "what", "في", "من", "على")

    fun chercher(requete: String, langue: String, pays: String, jours: Int): List<Sujet> {
        val hl = when (langue) { "ar" -> "ar"; "en" -> "en-US"; else -> "fr" }
        val articles = mutableListOf<Article>()
        val vus = HashSet<String>()
        val requetes = requete.split(",", ";").map { it.trim() }.filter { it.isNotEmpty() }
        if (requetes.isEmpty()) throw ErreurStudio("Écris au moins un thème.")
        for (q in requetes) {
            val url = "https://news.google.com/rss/search?q=" + Http.enc("$q when:${jours}d") +
                "&hl=$hl&gl=$pays&ceid=$pays:${hl.substringBefore('-')}"
            val r = Http.requete(url)
            if (r.code != 200) throw ErreurStudio("Google Actualités ne répond pas (erreur ${r.code}).")
            for (a in lireRss(r.corps)) {
                val cle = a.titre.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.take(80) + a.source
                if (vus.add(cle)) articles.add(a)
            }
        }
        if (articles.isEmpty()) throw ErreurStudio("Aucune actualité trouvée : essaie d'autres mots.")
        return regrouper(articles)
    }

    private fun lireRss(xml: ByteArray): List<Article> {
        val res = mutableListOf<Article>()
        val p = Xml.newPullParser()
        p.setInput(xml.inputStream(), "UTF-8")
        var dansItem = false
        var titre = ""; var lien = ""; var source = ""; var date = 0L
        var balise = ""
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.ENGLISH)
        while (p.eventType != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    balise = p.name
                    if (balise == "item") { dansItem = true; titre = ""; lien = ""; source = ""; date = 0L }
                }
                XmlPullParser.TEXT -> if (dansItem) {
                    val t = p.text ?: ""
                    when (balise) {
                        "title" -> titre += t
                        "link" -> lien += t.trim()
                        "source" -> source += t
                        "pubDate" -> date = try { fmt.parse(t.trim())?.time ?: 0L } catch (e: Exception) { 0L }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (p.name == "item" && dansItem) {
                        dansItem = false
                        var tt = titre.trim()
                        if (source.isNotBlank() && tt.endsWith(" - ${source.trim()}")) tt = tt.dropLast(source.trim().length + 3)
                        res.add(Article(tt, source.trim().ifBlank { "Google Actualités" }, lien,
                            if (date > 0) date else System.currentTimeMillis()))
                    }
                    balise = ""
                }
            }
            p.next()
        }
        return res
    }

    private fun mots(t: String): Set<String> =
        Regex("[\\p{L}\\p{N}']+").findAll(t.lowercase(Locale.ROOT)).map { it.value }
            .filter { it.length > 2 && it !in MOTS_VIDES }.toSet()

    private fun regrouper(articles: List<Article>): List<Sujet> {
        class G(val titre: String, val motsTitre: Set<String>, val mots: MutableSet<String>, val arts: MutableList<Article>)
        val groupes = mutableListOf<G>()
        for (a in articles.sortedByDescending { it.date }) {
            val m = mots(a.titre)
            var meilleur: G? = null
            var score = 0.0
            for (g in groupes) {
                val commun = (m intersect g.mots).size
                val sim = commun.toDouble() / max(1, min(m.size, g.motsTitre.size))
                if (commun >= 2 && sim > score) { meilleur = g; score = sim }
            }
            if (meilleur != null && score >= 0.4) { meilleur.arts.add(a); meilleur.mots.addAll(m) }
            else groupes.add(G(a.titre, m, m.toMutableSet(), mutableListOf(a)))
        }
        val maintenant = System.currentTimeMillis()
        return groupes.map { g ->
            val sources = g.arts.map { it.source }.toSet()
            val heures = max(0.5, (maintenant - g.arts.maxOf { it.date }) / 3_600_000.0)
            Sujet(g.titre, g.arts.take(8), sources, (sources.size * 2.0 + g.arts.size) / (1 + heures / 24))
        }.sortedByDescending { it.chaleur }.take(25)
    }
}

/** Images : illustrations IA (Pollinations) ou photos libres (Pexels, Wikimedia Commons). */
object Images {
    private const val STYLE_3D = "3D animated movie still, cute stylized cartoon characters with big expressive eyes, " +
        "soft global illumination, vibrant saturated colors, cinematic lighting, highly detailed 3D render, " +
        "family friendly, no text, no letters, no watermark"

    private const val STYLE_DECOR = "3D animated movie background environment, vibrant saturated colors, soft global " +
        "illumination, cinematic lighting, highly detailed 3D render, wide open empty ground in the lower half of the " +
        "image, no characters, no people, no animals, no creatures, no text, no letters, no watermark"

    fun promptComplet(p: Projet, s: Scene): String {
        if (p.style == "anime") return "${s.prompt.trim().trimEnd('.')}. $STYLE_DECOR"
        var prompt = s.prompt.trim().trimEnd('.')
        for (perso in p.persos) {
            if (perso.description.isBlank()) continue
            val r = Regex("\\b" + Regex.escape(perso.nom) + "\\b")
            prompt = r.replaceFirst(prompt, Regex.escapeReplacement("${perso.nom} (${perso.description})"))
        }
        return "$prompt. $STYLE_3D"
    }

    /** Crée ou télécharge l'image de la scène. Renvoie le crédit. */
    fun produire(r: Reglages, p: Projet, s: Scene, fichier: File, journal: (String) -> Unit): String {
        return if (p.style == "photo") photo(r, s, fichier) else illustration(r, p, s, fichier, journal)
    }

    private fun illustration(r: Reglages, p: Projet, s: Scene, fichier: File, journal: (String) -> Unit): String {
        val prompt = Http.enc(promptComplet(p, s))
        val avecCle = r.pollinations.isNotBlank()
        val url = if (avecCle)
            "https://gen.pollinations.ai/image/$prompt?model=flux&width=768&height=1344&seed=${p.graine}&nologo=true"
        else
            "https://image.pollinations.ai/prompt/$prompt?width=576&height=1024&seed=${p.graine}&nologo=true"
        val entetes = if (avecCle) mapOf("Authorization" to "Bearer ${r.pollinations}") else emptyMap()
        for (essai in 0 until 4) {
            val rep = Http.requete(url, entetes = entetes)
            if (rep.code == 200 && rep.corps.size > 5000) {
                enregistrerImage(rep.corps, fichier)
                return "Illustration générée par IA (FLUX, Pollinations)"
            }
            if (rep.code in listOf(402, 429, 500, 502, 503) && essai < 3) {
                val attente = min(90, rep.reessayerApres ?: 46)
                journal("Limite gratuite Pollinations : attente $attente s…")
                Thread.sleep(attente * 1000L)
                continue
            }
            throw ErreurStudio("Pollinations : erreur ${rep.code}")
        }
        throw ErreurStudio("Pollinations ne répond pas.")
    }

    private fun photo(r: Reglages, s: Scene, fichier: File): String {
        val q = s.motsCles.ifBlank { s.prompt }.take(100)
        if (r.pexels.isNotBlank()) {
            val rep = Http.requete("https://api.pexels.com/v1/search?query=${Http.enc(q)}&orientation=portrait&per_page=5",
                entetes = mapOf("Authorization" to r.pexels))
            if (rep.code == 200) {
                val photos = JSONObject(rep.texte).optJSONArray("photos")
                if (photos != null && photos.length() > 0) {
                    val ph = photos.getJSONObject(0)
                    val img = Http.requete(ph.getJSONObject("src").getString("large2x"))
                    if (img.code == 200) {
                        enregistrerImage(img.corps, fichier)
                        return "Photo : ${ph.optString("photographer", "?")} / Pexels"
                    }
                }
            } else if (rep.code == 401) throw ErreurStudio("Clé Pexels invalide.")
        }
        // Wikimedia Commons : uniquement des licences libres
        val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6" +
            "&gsrlimit=15&prop=imageinfo&iiprop=url|size|extmetadata|mime&iiurlwidth=1600&gsrsearch=" +
            Http.enc("filetype:bitmap $q")
        val rep = Http.requete(url)
        if (rep.code != 200) throw ErreurStudio("Wikimedia : erreur ${rep.code}")
        val pages = JSONObject(rep.texte).optJSONObject("query")?.optJSONObject("pages")
            ?: throw ErreurStudio("Aucune photo libre trouvée pour « $q ».")
        val liste = pages.keys().asSequence().map { pages.getJSONObject(it) }.sortedBy { it.optInt("index", 99) }
        for (pg in liste) {
            val info = pg.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
            if (info.optString("mime") !in setOf("image/jpeg", "image/png")) continue
            if (min(info.optInt("width"), info.optInt("height")) < 700) continue
            val meta = info.optJSONObject("extmetadata") ?: continue
            val licence = sansHtml(meta.optJSONObject("LicenseShortName")?.optString("value") ?: "")
            val l = licence.lowercase(Locale.ROOT)
            if (listOf("cc0", "cc by", "cc-by", "public domain", "domaine public").none { l.contains(it) }) continue
            val auteur = sansHtml(meta.optJSONObject("Artist")?.optString("value") ?: "").ifBlank { "auteur inconnu" }.take(60)
            val img = Http.requete(info.optString("thumburl").ifBlank { info.getString("url") })
            if (img.code == 200) {
                enregistrerImage(img.corps, fichier)
                return "Image : $auteur / Wikimedia Commons ($licence)"
            }
        }
        throw ErreurStudio("Aucune photo libre trouvée pour « $q ». Ajoute une clé Pexels (gratuite) ou change les mots-clés.")
    }

    private fun sansHtml(s: String) = s.replace(Regex("<[^>]+>"), "").trim()

    private fun enregistrerImage(data: ByteArray, fichier: File) {
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw ErreurStudio("Image illisible reçue.")
        FileOutputStream(fichier).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
    }
}

/** Demande un script complet (JSON) à l'IA et le transforme en projet. */
object Ecrivain {
    fun prompt(sujet: String, style: String, langue: String, duree: Int, articles: List<Article>?, erreur: String?): String {
        val nomLangue = when (langue) { "ar" -> "arabe (darija marocaine compréhensible)"; "en" -> "anglais"; else -> "français" }
        val mots = (duree * 2.4).toInt()
        val sb = StringBuilder()
        sb.append("Écris le script d'un YouTube Short vertical de $duree secondes (environ $mots mots au total), en $nomLangue.\n")
        sb.append("Sujet : $sujet\n")
        if (!articles.isNullOrEmpty()) {
            val date = SimpleDateFormat("dd/MM/yyyy", Locale.FRANCE).format(Date())
            sb.append("\nSujet d'ACTUALITÉ repéré le $date. Articles trouvés :\n")
            articles.take(8).forEach { sb.append("- ${it.titre} (${it.source}) : ${it.url}\n") }
            sb.append("Vérifie et complète ces informations par des recherches web (croise au moins 2 sources fiables). ")
            sb.append("Si tu ne peux pas chercher sur le web, base-toi uniquement sur ces articles et n'invente aucun chiffre, ")
            sb.append("aucune date ni aucune citation.\n")
        }
        if (style == "photo") {
            sb.append("\nStyle : vidéo d'actualité ou d'explication avec des PHOTOS réelles et une voix off. ")
            sb.append("Pas de personnages : toutes les répliques ont \"speaker\": \"Narrateur\". ")
            sb.append("Pour chaque scène, \"stock_keywords_en\" = 2 à 5 mots-clés EN ANGLAIS décrivant une photo générique ")
            sb.append("de banque d'images (ex. \"person using smartphone\"), jamais de marque, de logo ni de personne célèbre.\n")
        } else if (style == "anime") {
            sb.append("\nStyle : dessin animé où deux personnages ORIGINAUX dialoguent (ils seront animés par l'appli). ")
            sb.append("Pour chaque personnage : \"color\" = couleur hexadécimale vive (ex. \"#F4A261\"), ")
            sb.append("\"shape\" = \"rond\", \"grand\" ou \"chat\" (choisis deux formes différentes). ")
            sb.append("Pour chaque scène, \"image_prompt_en\" décrit EN ANGLAIS uniquement le DÉCOR (lieu, ambiance, ")
            sb.append("lumière), SANS aucun personnage, personne ni animal. Le narrateur peut conclure.\n")
        } else {
            sb.append("\nStyle : dessin animé 3D. Deux personnages ORIGINAUX (jamais de personnages existants de films ou ")
            sb.append("de marques) dialoguent. \"description_en\" décrit leur apparence EN ANGLAIS (espèce ou forme, couleurs, ")
            sb.append("vêtements). \"image_prompt_en\" décrit EN ANGLAIS l'image fixe de la scène (qui, quoi, où, cadrage), ")
            sb.append("en utilisant les prénoms, sans texte dans l'image. Le narrateur peut conclure.\n")
        }
        sb.append("""
Exigences : accroche forte dans les 3 premières secondes, phrases courtes faites pour être dites à voix haute,
4 à 7 scènes, 1 à 4 répliques par scène (15 mots max chacune), informations exactes, ton bienveillant,
fin qui donne envie de s'abonner.

Réponds UNIQUEMENT avec ce JSON (pas de texte avant ou après, pas de markdown) :
{"title": "titre accrocheur (6 mots max)",
 "characters": [{"name": "Zaki", "gender": "male", "color": "#F4A261", "shape": "rond", "description_en": "a small round orange fox cub with big green eyes and a blue scarf"}],
 "scenes": [{"image_prompt_en": "...", "stock_keywords_en": "...", "lines": [{"speaker": "Zaki", "text": "..."}]}],
 "sources": ["https://adresse-reelle-de-chaque-source"],
 "youtube": {"title": "60 caractères max, honnête", "description": "2 à 4 phrases + 3 hashtags", "tags": ["10 mots-clés"]}}
""".trimIndent())
        if (erreur != null) sb.append("\n\nATTENTION : ta réponse précédente était refusée : $erreur. Respecte strictement le format JSON.")
        return sb.toString()
    }

    fun ecrire(r: Reglages, sujet: String, style: String, duree: Int, articles: List<Article>?,
               journal: (String) -> Unit): Projet {
        var erreur: String? = null
        for (essai in 0 until 3) {
            journal(if (essai == 0) "Écriture du script avec Groq…" else "Correction du script (essai ${essai + 1})…")
            val texte = Groq.ecrire(r.groq, prompt(sujet, style, r.langue, duree, articles, erreur), !articles.isNullOrEmpty(), journal)
            try {
                return versProjet(texte, style, articles)
            } catch (e: Exception) {
                erreur = e.message ?: "JSON invalide"
            }
        }
        throw ErreurStudio("L'IA n'a pas réussi à écrire un script valide : $erreur")
    }

    fun versProjet(brut: String, style: String, articles: List<Article>?): Projet {
        val nettoye = brut.replace(Regex("【[^】]*】"), "")
        val debut = nettoye.indexOf('{')
        val fin = nettoye.lastIndexOf('}')
        if (debut < 0 || fin <= debut) throw ErreurStudio("pas de JSON dans la réponse")
        val o = JSONObject(nettoye.substring(debut, fin + 1))
        val p = Projet.nouveau(o.optString("title", "Ma vidéo").take(80), style)
        o.optJSONArray("characters")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                val genre = if (it.optString("gender").lowercase(Locale.ROOT).startsWith("f")) "femme" else "homme"
                val forme = it.optString("shape").lowercase(Locale.ROOT).let { f -> if (f in Personnages.FORMES) f else Personnages.FORMES[i % 3] }
                val couleur = it.optString("color").takeIf { c -> Regex("#[0-9a-fA-F]{6}").matches(c) } ?: ""
                p.persos.add(Perso(it.optString("name").ifBlank { "Perso${i + 1}" }, genre, it.optString("description_en"), couleur, forme))
            }
        }
        val sc = o.optJSONArray("scenes") ?: throw ErreurStudio("il manque \"scenes\"")
        for (i in 0 until sc.length()) {
            val s = sc.getJSONObject(i)
            val reps = mutableListOf<Replique>()
            s.optJSONArray("lines")?.let { l ->
                for (j in 0 until l.length()) {
                    val ligne = l.getJSONObject(j)
                    val texte = ligne.optString("text").trim()
                    if (texte.isNotEmpty()) reps.add(Replique(p.persoDe(ligne.optString("speaker"))?.nom, texte))
                }
            }
            if (reps.isNotEmpty()) p.scenes.add(Scene(s.optString("image_prompt_en"), s.optString("stock_keywords_en"), reps))
        }
        if (p.scenes.size < 3) throw ErreurStudio("il faut au moins 3 scènes avec des répliques")
        if (style != "photo" && p.scenes.count { it.prompt.isBlank() } > 1) throw ErreurStudio("chaque scène doit avoir \"image_prompt_en\"")
        if (style == "anime" && p.persos.isEmpty()) throw ErreurStudio("il faut au moins un personnage dans \"characters\"")
        if (style == "photo" && p.scenes.count { it.motsCles.isBlank() } > 1) throw ErreurStudio("chaque scène doit avoir \"stock_keywords_en\"")
        p.sources.addAll(Projet.listeDe(o.optJSONArray("sources")).filter { it.startsWith("http") })
        if (p.sources.isEmpty() && !articles.isNullOrEmpty()) p.sources.addAll(articles.take(3).map { it.url })
        o.optJSONObject("youtube")?.let { y ->
            p.ytTitre = y.optString("title", p.titre).take(95)
            p.ytDescription = y.optString("description")
            p.ytTags.addAll(Projet.listeDe(y.optJSONArray("tags")).take(15))
        }
        if (p.ytTitre.isBlank()) p.ytTitre = p.titre
        return p
    }
}
