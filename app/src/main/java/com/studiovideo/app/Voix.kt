package com.studiovideo.app

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Morceau de voix prêt pour le montage : échantillons 44,1 kHz mono + mots minutés (en secondes). */
class Parole(val pcm: ShortArray, val mots: List<Pair<Double, String>>) {
    val duree: Double get() = pcm.size / Audio.TAUX.toDouble()
}

object Audio {
    const val TAUX = 44100

    /** Lit un fichier WAV 16 bits et le convertit en mono 44,1 kHz. */
    fun lireWav(f: File): ShortArray {
        RandomAccessFile(f, "r").use { raf ->
            val tout = ByteArray(raf.length().toInt())
            raf.readFully(tout)
            val b = ByteBuffer.wrap(tout).order(ByteOrder.LITTLE_ENDIAN)
            if (tout.size < 12 || String(tout, 0, 4) != "RIFF") throw ErreurStudio("Fichier de voix invalide.")
            var pos = 12
            var canaux = 1; var taux = 22050; var bits = 16
            var donnees: ShortArray? = null
            while (pos + 8 <= tout.size) {
                val id = String(tout, pos, 4)
                val taille = b.getInt(pos + 4)
                val debut = pos + 8
                if (id == "fmt ") {
                    canaux = b.getShort(debut + 2).toInt()
                    taux = b.getInt(debut + 4)
                    bits = b.getShort(debut + 14).toInt()
                } else if (id == "data") {
                    if (bits != 16) throw ErreurStudio("Format de voix non pris en charge ($bits bits).")
                    val n = minOf(taille, tout.size - debut) / 2
                    val s = ShortArray(n)
                    for (i in 0 until n) s[i] = b.getShort(debut + i * 2)
                    donnees = s
                    break
                }
                pos = debut + taille + (taille and 1)
            }
            val brut = donnees ?: throw ErreurStudio("Voix vide.")
            val mono = if (canaux <= 1) brut else ShortArray(brut.size / canaux) { i ->
                var somme = 0
                for (c in 0 until canaux) somme += brut[i * canaux + c]
                (somme / canaux).toShort()
            }
            return reechantillonner(mono, taux)
        }
    }

    fun reechantillonner(s: ShortArray, taux: Int): ShortArray {
        if (taux == TAUX || s.isEmpty()) return s
        val n = (s.size.toLong() * TAUX / taux).toInt()
        val r = ShortArray(n)
        val pas = taux.toDouble() / TAUX
        for (i in 0 until n) {
            val x = i * pas
            val i0 = x.toInt().coerceAtMost(s.size - 1)
            val i1 = (i0 + 1).coerceAtMost(s.size - 1)
            val f = x - i0
            r[i] = (s[i0] * (1 - f) + s[i1] * f).toInt().toShort()
        }
        return r
    }

    fun silence(secondes: Double) = ShortArray((secondes * TAUX).toInt())

    fun ecrireWav(f: File, pcm: ShortArray) {
        val b = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size * 2); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(TAUX)
        b.putInt(TAUX * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size * 2)
        for (v in pcm) b.putShort(v)
        f.writeBytes(b.array())
    }
}

/** Synthèse vocale du téléphone (gratuite, fonctionne aussi hors ligne selon les voix installées). */
class Voix(context: Context) {
    private val pret = CountDownLatch(1)
    private var ok = false
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { statut ->
        ok = statut == TextToSpeech.SUCCESS
        pret.countDown()
    }
    private val cache = File(context.cacheDir, "voix").apply { mkdirs() }

    // minutage des mots reçu pendant la synthèse : identifiant → (position du caractère, image audio)
    private val plages = Collections.synchronizedMap(HashMap<String, MutableList<Pair<Int, Int>>>())
    private val finis = Collections.synchronizedMap(HashMap<String, CountDownLatch>())
    private val erreurs = Collections.synchronizedMap(HashMap<String, Int>())

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { utteranceId?.let { finis[it]?.countDown() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { utteranceId?.let { erreurs[it] = -1; finis[it]?.countDown() } }
            override fun onError(utteranceId: String?, errorCode: Int) {
                utteranceId?.let { erreurs[it] = errorCode; finis[it]?.countDown() }
            }
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                utteranceId?.let { plages.getOrPut(it) { mutableListOf() }.add(start to frame) }
            }
        })
    }

    fun attendre(): Boolean {
        pret.await(15, TimeUnit.SECONDS)
        return ok
    }

    fun voixDisponibles(langue: String): List<Voice> {
        if (!attendre()) return emptyList()
        return try {
            tts.voices?.filter { it.locale.language == Locale(langue).language && !it.features.contains("notInstalled") }
                ?.sortedBy { it.name } ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun direAVoixHaute(texte: String, nomVoix: String, hauteur: Float, vitesse: Float, langue: String) {
        if (!attendre()) return
        regler(nomVoix, hauteur, vitesse, langue)
        tts.speak(texte, TextToSpeech.QUEUE_FLUSH, null, "essai")
    }

    private fun regler(nomVoix: String, hauteur: Float, vitesse: Float, langue: String) {
        val v = if (nomVoix.isNotBlank()) tts.voices?.firstOrNull { it.name == nomVoix } else null
        if (v != null) tts.voice = v else tts.language = Locale(langue)
        tts.setPitch(hauteur)
        tts.setSpeechRate(vitesse)
    }

    /** Transforme une phrase en voix + minutage de chaque mot. */
    fun synthetiser(texte: String, nomVoix: String, hauteur: Float, vitesse: Float, langue: String): Parole {
        if (!attendre()) throw ErreurStudio("La synthèse vocale du téléphone ne démarre pas. Installe « Speech Services by Google ».")
        val id = "p" + System.nanoTime()
        val f = File(cache, "$id.wav")
        val fin = CountDownLatch(1)
        finis[id] = fin
        regler(nomVoix, hauteur, vitesse, langue)
        val r = tts.synthesizeToFile(texte, Bundle(), f, id)
        if (r != TextToSpeech.SUCCESS) throw ErreurStudio("La voix n'a pas pu être créée.")
        if (!fin.await(90, TimeUnit.SECONDS)) throw ErreurStudio("La voix met trop de temps à se créer.")
        finis.remove(id)
        erreurs.remove(id)?.let { throw ErreurStudio("Erreur de la synthèse vocale ($it). Vérifie que la voix est installée.") }
        val tauxOrigine = tauxWav(f)
        val pcm = Audio.lireWav(f)
        f.delete()
        val reçus = plages.remove(id)
        val duree = pcm.size / Audio.TAUX.toDouble()
        return Parole(pcm, minuter(texte, reçus, tauxOrigine, duree))
    }

    private fun tauxWav(f: File): Int = try {
        RandomAccessFile(f, "r").use { raf ->
            val h = ByteArray(36); raf.readFully(h)
            ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(24)
        }
    } catch (e: Exception) { 22050 }

    /** Associe chaque mot à son instant de début. */
    private fun minuter(texte: String, recus: List<Pair<Int, Int>>?, taux: Int, duree: Double): List<Pair<Double, String>> {
        val mots = Regex("\\S+").findAll(texte).map { it.range.first to it.value }.toList()
        if (mots.isEmpty()) return emptyList()
        if (recus != null && recus.size >= mots.size / 2 && taux > 0) {
            val res = mots.map { (pos, mot) ->
                val p = recus.lastOrNull { it.first <= pos } ?: recus.first()
                (p.second.toDouble() / taux) to mot
            }
            if (res.last().first <= duree + 0.5) return res
        }
        // sinon : répartition selon la longueur des mots
        return minutageProportionnel(texte, duree)
    }

    fun fermer() { try { tts.shutdown() } catch (_: Exception) {} }
}

/** Voix Google Gemini (gratuites avec une clé aistudio.google.com) : français, arabe, anglais… */
object GeminiVoix {
    /** Voix disponibles : nom → (genre, caractère) */
    val VOIX = linkedMapOf(
        "Charon" to ("homme" to "posée, informative"), "Puck" to ("homme" to "enjouée"),
        "Fenrir" to ("homme" to "énergique"), "Orus" to ("homme" to "ferme"),
        "Enceladus" to ("homme" to "douce, soufflée"), "Iapetus" to ("homme" to "claire"),
        "Umbriel" to ("homme" to "détendue"), "Algieba" to ("homme" to "fluide"),
        "Algenib" to ("homme" to "grave, rocailleuse"), "Rasalgethi" to ("homme" to "informative"),
        "Alnilam" to ("homme" to "ferme"), "Schedar" to ("homme" to "égale"),
        "Achird" to ("homme" to "amicale"), "Zubenelgenubi" to ("homme" to "décontractée"),
        "Sadachbia" to ("homme" to "vive"), "Sadaltager" to ("homme" to "experte"),
        "Kore" to ("femme" to "ferme"), "Zephyr" to ("femme" to "lumineuse"),
        "Leda" to ("femme" to "jeune"), "Aoede" to ("femme" to "légère"),
        "Callirrhoe" to ("femme" to "détendue"), "Autonoe" to ("femme" to "lumineuse"),
        "Despina" to ("femme" to "fluide"), "Erinome" to ("femme" to "claire"),
        "Laomedeia" to ("femme" to "enjouée"), "Achernar" to ("femme" to "douce"),
        "Gacrux" to ("femme" to "mûre"), "Pulcherrima" to ("femme" to "directe"),
        "Vindemiatrix" to ("femme" to "gentille"), "Sulafat" to ("femme" to "chaleureuse"),
    )
    private val MODELES = listOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-3.1-flash-tts-preview")

    fun libelle(nom: String): String = VOIX[nom]?.let { "$nom (${if (it.first == "femme") "F" else "H"}, ${it.second})" } ?: nom

    fun autres(genre: String): List<String> = VOIX.filter { it.value.first == genre }.keys.toList()

    /** Une voix différente pour chaque personnage du même genre. */
    fun voixPour(genre: String, rang: Int, prefere: String): String {
        if (rang == 0) return prefere
        val liste = autres(genre).filter { it != prefere }
        return liste[(rang - 1) % liste.size]
    }

    fun synthetiser(dossierCache: File, cle: String, texte: String, voix: String, style: String,
                    journal: (String) -> Unit): Parole {
        if (cle.isBlank()) throw ErreurStudio("Ajoute ta clé Gemini dans Réglages (gratuite sur aistudio.google.com).")
        val id = Integer.toHexString((texte + voix + style).hashCode())
        val f = File(dossierCache, "g_$id.wav")
        if (!f.exists()) {
            var derniere = "réponse vide"
            var reussi = false
            modeles@ for (modele in MODELES) {
                for (forme in 0..1) {
                    val rep = appel(cle, modele, texte, voix, style, forme, journal)
                    if (rep.code == 200) {
                        val b64 = trouverAudio(rep.texte) ?: run { derniere = "pas d'audio"; null }
                        if (b64 != null) {
                            val brut = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                            f.writeBytes(if (brut.size > 4 && String(brut, 0, 4) == "RIFF") brut else enteteWav(brut, 24000))
                            reussi = true
                            break@modeles
                        }
                    } else if (rep.code == 401 || rep.code == 403 && rep.texte.contains("API key", true)) {
                        throw ErreurStudio("Clé Gemini invalide : vérifie-la dans Réglages.")
                    } else if (rep.code == 429) {
                        throw ErreurStudio("Limite gratuite des voix Gemini atteinte. Réessaie plus tard, ou choisis « Voix du téléphone » dans Réglages.")
                    } else {
                        derniere = "erreur ${rep.code} : ${rep.texte.take(160)}"
                        if (rep.code != 400) continue@modeles
                    }
                }
            }
            if (!reussi) throw ErreurStudio("Voix Gemini indisponible ($derniere).")
        }
        val pcm = Audio.lireWav(f)
        val duree = pcm.size / Audio.TAUX.toDouble()
        return Parole(pcm, minutageProportionnel(texte, duree))
    }

    private fun appel(cle: String, modele: String, texte: String, voix: String, style: String, forme: Int,
                      journal: (String) -> Unit): Http.Reponse {
        val part = org.json.JSONObject().put("text", texte)
        if (style.isNotBlank()) part.put("speech_metadata", org.json.JSONObject().put("style", style))
        val voiceConfig = if (forme == 0) org.json.JSONObject().put("voice", voix)
        else org.json.JSONObject().put("prebuiltVoiceConfig", org.json.JSONObject().put("voiceName", voix))
        val corps = org.json.JSONObject()
            .put("contents", org.json.JSONArray().put(org.json.JSONObject().put("role", "user")
                .put("parts", org.json.JSONArray().put(if (forme == 0) part else org.json.JSONObject().put("text", texte)))))
            .put("generationConfig", org.json.JSONObject()
                .put("responseModalities", org.json.JSONArray().put("AUDIO"))
                .put("speechConfig", org.json.JSONObject().put("voiceConfig", voiceConfig)))
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$modele:generateContent"
        for (essai in 0 until 3) {
            val r = Http.requete(url, "POST", corps.toString(), mapOf("x-goog-api-key" to cle))
            if (r.code == 429 && essai < 2) {
                val attente = (r.reessayerApres ?: 25).coerceIn(5, 60)
                journal("Limite des voix Gemini : attente $attente s…")
                Thread.sleep(attente * 1000L)
                continue
            }
            return r
        }
        return Http.Reponse(429, ByteArray(0), null)
    }

    private fun trouverAudio(json: String): String? = try {
        val parts = org.json.JSONObject(json).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        (0 until parts.length()).asSequence().mapNotNull {
            parts.getJSONObject(it).optJSONObject("inlineData")?.optString("data")?.takeIf { d -> d.isNotEmpty() }
        }.firstOrNull()
    } catch (e: Exception) {
        null
    }

    private fun enteteWav(pcm: ByteArray, taux: Int): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(taux)
        b.putInt(taux * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size); b.put(pcm)
        return b.array()
    }
}

/** Minutage des mots réparti selon leur longueur (quand la voix ne le fournit pas). */
fun minutageProportionnel(texte: String, duree: Double): List<Pair<Double, String>> {
    val mots = Regex("\\S+").findAll(texte).map { it.value }.toList()
    if (mots.isEmpty()) return emptyList()
    // on laisse un petit silence au début et à la fin, comme dans la voix réelle
    val debut = minOf(0.12, duree * 0.05)
    val utile = (duree - debut - minOf(0.15, duree * 0.06)).coerceAtLeast(0.1)
    val poids = mots.map { it.length + 2.5 + (if (it.last() in ".,!?;:…") 3.0 else 0.0) }
    val total = poids.sum()
    var t = debut
    return mots.mapIndexed { i, m -> (t to m).also { t += utile * poids[i] / total } }
}
