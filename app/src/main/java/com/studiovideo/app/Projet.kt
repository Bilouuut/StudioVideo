package com.studiovideo.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/** Réglages enregistrés sur le téléphone (clés, langue, voix). */
class Reglages(context: Context) {
    private val p = context.getSharedPreferences("studio", Context.MODE_PRIVATE)

    var groq: String
        get() = p.getString("groq", "") ?: ""
        set(v) = p.edit().putString("groq", v.trim()).apply()
    var pexels: String
        get() = p.getString("pexels", "") ?: ""
        set(v) = p.edit().putString("pexels", v.trim()).apply()
    var pollinations: String
        get() = p.getString("pollinations", "") ?: ""
        set(v) = p.edit().putString("pollinations", v.trim()).apply()
    var langue: String
        get() = p.getString("langue", "fr") ?: "fr"
        set(v) = p.edit().putString("langue", v).apply()
    var pays: String
        get() = p.getString("pays", "MA") ?: "MA"
        set(v) = p.edit().putString("pays", v).apply()
    var voixNarrateur: String
        get() = p.getString("voixNarrateur", "") ?: ""
        set(v) = p.edit().putString("voixNarrateur", v).apply()
    var voixHomme: String
        get() = p.getString("voixHomme", "") ?: ""
        set(v) = p.edit().putString("voixHomme", v).apply()
    var voixFemme: String
        get() = p.getString("voixFemme", "") ?: ""
        set(v) = p.edit().putString("voixFemme", v).apply()
    var vitesse: Float
        get() = p.getFloat("vitesse", 1.05f)
        set(v) = p.edit().putFloat("vitesse", v).apply()

    // Voix Gemini (gratuites, clé sur aistudio.google.com)
    var gemini: String
        get() = p.getString("gemini", "") ?: ""
        set(v) = p.edit().putString("gemini", v.trim()).apply()
    var geminiNarrateur: String
        get() = p.getString("gNarrateur", "Charon") ?: "Charon"
        set(v) = p.edit().putString("gNarrateur", v).apply()
    var geminiHomme: String
        get() = p.getString("gHomme", "Puck") ?: "Puck"
        set(v) = p.edit().putString("gHomme", v).apply()
    var geminiFemme: String
        get() = p.getString("gFemme", "Kore") ?: "Kore"
        set(v) = p.edit().putString("gFemme", v).apply()
    var styleVoix: String
        get() = p.getString("styleVoix", "énergique et chaleureux, rythme vif de vidéo YouTube Short") ?: ""
        set(v) = p.edit().putString("styleVoix", v.trim()).apply()
    /** Sous-titres : "phrase" (phrase entière) ou "mots" (gros mots par mots) */
    var sousTitres: String
        get() = p.getString("sousTitres", "phrase") ?: "phrase"
        set(v) = p.edit().putString("sousTitres", v).apply()
    /** "bas", "milieu" ou "haut" */
    var positionST: String
        get() = p.getString("positionST", "bas") ?: "bas"
        set(v) = p.edit().putString("positionST", v).apply()
    var tailleST: Float
        get() = p.getFloat("tailleST", 0.052f)
        set(v) = p.edit().putFloat("tailleST", v).apply()

    /** "gemini" ou "android" */
    var moteurVoix: String
        get() = p.getString("moteurVoix", "gemini") ?: "gemini"
        set(v) = p.edit().putString("moteurVoix", v).apply()
}

class Perso(var nom: String, var genre: String, var description: String,
            var couleur: String = "", var forme: String = "rond")
class Replique(var qui: String?, var texte: String)
class Scene(
    var prompt: String,
    var motsCles: String,
    val repliques: MutableList<Replique>,
    var image: String? = null,
    var credit: String? = null,
)

/** Un projet de vidéo : personnages, scènes, sources et métadonnées YouTube. */
class Projet(
    val id: String,
    var titre: String,
    var style: String, // "anime" (personnages animés), "3d" (illustrations fixes) ou "photo"
    var graine: Int,
    val persos: MutableList<Perso>,
    val scenes: MutableList<Scene>,
    val sources: MutableList<String>,
    var ytTitre: String,
    var ytDescription: String,
    val ytTags: MutableList<String>,
    var video: String? = null,
    var modifie: Long = System.currentTimeMillis(),
) {
    fun dossier(ctx: Context): File = File(File(ctx.filesDir, "projets"), id).apply { mkdirs() }

    fun persoDe(nom: String?): Perso? =
        if (nom == null) null else persos.firstOrNull { it.nom.equals(nom.trim(), ignoreCase = true) }

    /** Description complète pour YouTube : texte + sources + crédits des images. */
    fun descriptionComplete(): String {
        val sb = StringBuilder(ytDescription.trim())
        if (!sb.contains("#Shorts", ignoreCase = true)) sb.append(" #Shorts")
        if (sources.isNotEmpty()) {
            sb.append("\n\nSources :\n")
            sources.take(6).forEach { sb.append("- ").append(it).append('\n') }
        }
        val credits = scenes.mapNotNull { it.credit }.distinct()
        if (credits.isNotEmpty()) {
            sb.append("\nCrédits images :\n")
            credits.forEach { sb.append("- ").append(it).append('\n') }
        }
        if (ytTags.isNotEmpty()) sb.append("\nTags : ").append(ytTags.joinToString(", "))
        return sb.toString().trim()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("titre", titre); put("style", style); put("graine", graine)
        put("modifie", modifie); put("video", video ?: "")
        put("persos", JSONArray().apply {
            persos.forEach {
                put(JSONObject().put("nom", it.nom).put("genre", it.genre).put("description", it.description)
                    .put("couleur", it.couleur).put("forme", it.forme))
            }
        })
        put("scenes", JSONArray().apply {
            scenes.forEach { s ->
                put(JSONObject().apply {
                    put("prompt", s.prompt); put("motsCles", s.motsCles)
                    put("image", s.image ?: ""); put("credit", s.credit ?: "")
                    put("repliques", JSONArray().apply {
                        s.repliques.forEach { r -> put(JSONObject().put("qui", r.qui ?: "").put("texte", r.texte)) }
                    })
                })
            }
        })
        put("sources", JSONArray(sources))
        put("yt", JSONObject().put("titre", ytTitre).put("description", ytDescription).put("tags", JSONArray(ytTags)))
    }

    fun enregistrer(ctx: Context) {
        modifie = System.currentTimeMillis()
        File(dossier(ctx), "projet.json").writeText(toJson().toString(2))
    }

    companion object {
        fun nouveau(titre: String, style: String): Projet = Projet(
            UUID.randomUUID().toString().take(8), titre, style, (1000..99999).random(),
            mutableListOf(), mutableListOf(), mutableListOf(), titre, "", mutableListOf(),
        )

        fun depuisJson(o: JSONObject): Projet {
            val persos = mutableListOf<Perso>()
            o.optJSONArray("persos")?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let {
                    persos.add(Perso(it.optString("nom"), it.optString("genre", "homme"), it.optString("description"),
                        it.optString("couleur"), it.optString("forme", "rond")))
                }
            }
            val scenes = mutableListOf<Scene>()
            o.optJSONArray("scenes")?.let { a ->
                for (i in 0 until a.length()) {
                    val s = a.getJSONObject(i)
                    val reps = mutableListOf<Replique>()
                    s.optJSONArray("repliques")?.let { r ->
                        for (j in 0 until r.length()) r.getJSONObject(j).let {
                            reps.add(Replique(it.optString("qui").ifBlank { null }, it.optString("texte")))
                        }
                    }
                    scenes.add(Scene(s.optString("prompt"), s.optString("motsCles"), reps,
                        s.optString("image").ifBlank { null }, s.optString("credit").ifBlank { null }))
                }
            }
            val yt = o.optJSONObject("yt") ?: JSONObject()
            return Projet(
                o.getString("id"), o.optString("titre"), o.optString("style", "3d"), o.optInt("graine", 1234),
                persos, scenes, listeDe(o.optJSONArray("sources")), yt.optString("titre"),
                yt.optString("description"), listeDe(yt.optJSONArray("tags")),
                o.optString("video").ifBlank { null }, o.optLong("modifie"),
            )
        }

        fun listeDe(a: JSONArray?): MutableList<String> {
            val l = mutableListOf<String>()
            if (a != null) for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { l.add(it) }
            return l
        }

        fun tous(ctx: Context): List<Projet> {
            val d = File(ctx.filesDir, "projets")
            return (d.listFiles() ?: emptyArray()).mapNotNull { f ->
                try {
                    depuisJson(JSONObject(File(f, "projet.json").readText()))
                } catch (e: Exception) {
                    null
                }
            }.sortedByDescending { it.modifie }
        }

        fun charger(ctx: Context, id: String): Projet? = tous(ctx).firstOrNull { it.id == id }

        fun supprimer(ctx: Context, id: String) {
            File(File(ctx.filesDir, "projets"), id).deleteRecursively()
        }
    }
}

/** Texte de l'éditeur ⇄ répliques : une réplique par ligne, « Nom: texte » ou texte seul (narrateur). */
object FormatRepliques {
    fun versTexte(p: Projet, s: Scene): String = s.repliques.joinToString("\n") { r ->
        val perso = p.persoDe(r.qui)
        if (perso != null) "${perso.nom}: ${r.texte}" else r.texte
    }

    fun depuisTexte(p: Projet, texte: String): MutableList<Replique> {
        val l = mutableListOf<Replique>()
        for (brut in texte.lines()) {
            val ligne = brut.trim()
            if (ligne.isEmpty()) continue
            val i = ligne.indexOf(':')
            if (i in 1..30) {
                val nom = ligne.substring(0, i).trim()
                val reste = ligne.substring(i + 1).trim()
                val perso = p.persoDe(nom)
                if (perso != null) { l.add(Replique(perso.nom, reste)); continue }
                if (nom.lowercase(Locale.ROOT) in setOf("narrateur", "narratrice", "voix off")) {
                    l.add(Replique(null, reste)); continue
                }
            }
            l.add(Replique(null, ligne))
        }
        return l
    }

    /** Une ligne par personnage : Nom | homme/femme | couleur | forme | description en anglais */
    fun persosVersTexte(p: Projet): String =
        p.persos.joinToString("\n") { "${it.nom} | ${it.genre} | ${it.couleur.ifBlank { "auto" }} | ${it.forme} | ${it.description}" }

    fun persosDepuisTexte(texte: String): MutableList<Perso> = texte.lines().mapNotNull { l ->
        val parts = l.split("|").map { it.trim() }
        if (parts.isEmpty() || parts[0].isEmpty()) return@mapNotNull null
        val genre = parts.getOrNull(1)?.lowercase(Locale.ROOT)?.let { if (it.startsWith("f")) "femme" else "homme" } ?: "homme"
        var couleur = ""; var forme = "rond"; val desc = StringBuilder()
        for (x in parts.drop(2)) {
            val b = x.lowercase(Locale.ROOT)
            when {
                b.startsWith("#") && b.length in 4..9 -> couleur = x
                b == "auto" -> {}
                b in Personnages.FORMES -> forme = b
                else -> { if (desc.isNotEmpty()) desc.append(", "); desc.append(x) }
            }
        }
        Perso(parts[0], genre, desc.toString(), couleur, forme)
    }.toMutableList()
}
