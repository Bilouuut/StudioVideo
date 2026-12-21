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
        val poids = mots.map { it.second.length + 2 }
        val total = poids.sum().toDouble()
        var t = 0.0
        return mots.mapIndexed { i, (_, mot) -> (t to mot).also { t += duree * poids[i] / total } }
    }

    fun fermer() { try { tts.shutdown() } catch (_: Exception) {} }
}
