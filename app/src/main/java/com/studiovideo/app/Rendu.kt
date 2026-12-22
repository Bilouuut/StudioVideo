package com.studiovideo.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fabrique la vidéo MP4 : voix, décor avec zoom lent, personnages animés (style « anime »),
 * sous-titres karaoké, bandeau de titre.
 *
 * Les images sont dessinées au rythme réel (30 par seconde) et horodatées par le système :
 * les sous-titres et la bouche des personnages restent synchronisés avec le son.
 */
class Rendu(private val ctx: Context, private val r: Reglages, private val voix: Voix) {
    companion object {
        const val IPS = 30
        private const val PAUSE_DEBUT = 0.6
        private const val PAUSE_ENTRE = 0.25
        private const val PAUSE_SCENE = 0.35
        private val JAUNE = Color.rgb(255, 214, 10)
    }

    private class Groupe(val debut: Double, val fin: Double, val mots: List<Pair<Double, String>>, val qui: String?)
    private class Plan(val index: Int, val debut: Double, val fin: Double)
    private class Ligne(val debut: Double, val fin: Double, val qui: String?, val texte: String = "",
                        val mots: List<Pair<Double, String>> = emptyList())

    @Volatile var annule = false

    /** Compte rendu des voix utilisées (affiché à la fin). */
    var rapportVoix = ""
        private set

    fun creer(p: Projet, progres: (String, Float) -> Unit): Uri {
        // ---------- 1. voix
        val geminiActif = r.moteurVoix == "gemini" && r.gemini.isNotBlank()
        val cacheVoix = File(ctx.cacheDir, "voix_gemini").apply { mkdirs() }
        val morceaux = mutableListOf(Audio.silence(PAUSE_DEBUT))
        var t = PAUSE_DEBUT
        val plans = mutableListOf<Plan>()
        val groupes = mutableListOf<Groupe>()
        val lignes = mutableListOf<Ligne>()
        val total = p.scenes.sumOf { it.repliques.size }.coerceAtLeast(1)
        var fait = 0
        var replisAndroid = 0
        var raisonRepli = ""
        val hommes = p.persos.filter { it.genre == "homme" }
        val femmes = p.persos.filter { it.genre == "femme" }
        p.scenes.forEachIndexed { i, s ->
            val debutScene = if (i == 0) 0.0 else t
            for (rep in s.repliques) {
                if (annule) throw ErreurStudio("Création annulée.")
                progres("Voix ${fait + 1}/$total…", 0.3f * fait / total)
                val perso = p.persoDe(rep.qui)
                val parole = if (geminiActif) {
                    val nomVoix = when {
                        perso == null -> r.geminiNarrateur
                        perso.genre == "femme" -> GeminiVoix.voixPour("femme", femmes.indexOf(perso), r.geminiFemme)
                        else -> GeminiVoix.voixPour("homme", hommes.indexOf(perso), r.geminiHomme)
                    }
                    try {
                        GeminiVoix.synthetiser(cacheVoix, r.gemini, rep.texte, nomVoix, r.styleVoix) { progres(it, 0.3f * fait / total) }
                    } catch (e: ErreurStudio) {
                        if (e.message?.contains("Clé Gemini") == true) throw e
                        replisAndroid++
                        raisonRepli = e.message ?: ""
                        voixAndroid(rep.texte, perso, hommes, femmes)
                    }
                } else voixAndroid(rep.texte, perso, hommes, femmes)
                morceaux.add(parole.pcm)
                lignes.add(Ligne(t, t + parole.duree, perso?.nom, rep.texte, parole.mots.map { (x, m) -> (t + x) to m }))
                groupes.addAll(grouper(parole.mots.map { (x, m) -> (t + x) to m }, t + parole.duree, perso?.nom))
                t += parole.duree
                morceaux.add(Audio.silence(PAUSE_ENTRE)); t += PAUSE_ENTRE
                fait++
            }
            morceaux.add(Audio.silence(PAUSE_SCENE)); t += PAUSE_SCENE
            plans.add(Plan(i, debutScene, t))
        }
        morceaux.add(Audio.silence(0.6)); t += 0.6
        val duree = t
        val pcm = ShortArray(morceaux.sumOf { it.size })
        var pos = 0
        for (m in morceaux) { System.arraycopy(m, 0, pcm, pos, m.size); pos += m.size }
        rapportVoix = when {
            !geminiActif && r.gemini.isBlank() ->
                "Voix utilisée : celle du téléphone (robotique). Pour des voix naturelles, colle une clé Gemini gratuite dans Réglages → 🔊 Voix."
            !geminiActif -> "Voix utilisée : celle du téléphone (choisie dans Réglages)."
            replisAndroid == 0 -> "Voix utilisée : Google Gemini ✔"
            replisAndroid == total -> "⚠️ Gemini n'a pas répondu : voix du téléphone utilisée. Raison : $raisonRepli"
            else -> "⚠️ $replisAndroid réplique(s) sur $total avec la voix du téléphone (Gemini : $raisonRepli)"
        }

        // ---------- 2. ouverture de la bouche : volume de la voix, 30 fois par seconde
        val niveaux = niveauxBouche(pcm, lignes)

        // ---------- 3. son AAC
        progres("Encodage du son…", 0.32f)
        val (formatAudio, echantillonsAudio) = encoderAudio(pcm)

        // ---------- 4. images, au rythme réel
        val (W, H) = tailleVideo()
        val temp = File(ctx.cacheDir, "rendu.mp4").apply { delete() }
        val mux = MediaMuxer(temp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (W >= 1080) 8_000_000 else 5_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, IPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()

        var erreurSortie: Throwable? = null
        val sortie = Thread {
            try {
                viderEncodeur(enc, mux, formatAudio, echantillonsAudio, duree)
            } catch (e: Throwable) {
                erreurSortie = e
            }
        }
        sortie.start()

        val dessin = Dessin(p, W, H, lignes, niveaux)
        val periode = 1_000_000_000L / IPS
        try {
            val depart = System.nanoTime()
            var i = 0L
            while (true) {
                if (annule || erreurSortie != null) break
                // attendre l'instant exact de l'image n° i (horloge réelle)
                val cible = depart + i * periode
                val attente = cible - System.nanoTime()
                if (attente > 0) Thread.sleep(attente / 1_000_000, (attente % 1_000_000).toInt())
                // si le téléphone prend du retard, on dessine l'instant réel (le son reste calé)
                val ti = max(i * periode, System.nanoTime() - depart) / 1e9
                if (ti > duree) break
                val plan = plans.lastOrNull { ti >= it.debut } ?: plans.first()
                val c = surface.lockHardwareCanvas()
                try {
                    dessin.image(c, plan.index, (ti - plan.debut) / max(0.1, plan.fin - plan.debut),
                        groupes.lastOrNull { ti >= it.debut && ti < it.fin }, ti)
                } finally {
                    surface.unlockCanvasAndPost(c)
                }
                i = ((System.nanoTime() - depart) / periode) + 1
                if (i % IPS == 0L) progres("Animation ${ti.toInt()} s / ${duree.toInt()} s…", 0.35f + 0.6f * (ti / duree).toFloat())
            }
            enc.signalEndOfInputStream()
            sortie.join(120_000)
        } finally {
            dessin.liberer()
            try { enc.stop() } catch (_: Exception) {}
            enc.release()
            surface.release()
            try { mux.release() } catch (_: Exception) {}
        }
        erreurSortie?.let { throw ErreurStudio("Erreur d'encodage vidéo : ${it.message}") }
        if (annule) throw ErreurStudio("Création annulée.")

        // ---------- 5. copie dans Films/StudioVideo
        progres("Enregistrement…", 0.97f)
        val nom = "StudioVideo_" + p.titre.replace(Regex("[^\\p{L}\\p{N}]+"), "_").take(40) + "_" +
            SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(Date()) + ".mp4"
        val res = ctx.contentResolver
        val valeurs = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, nom)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/StudioVideo")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = res.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), valeurs)
            ?: throw ErreurStudio("Impossible d'enregistrer la vidéo dans la galerie.")
        res.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
        valeurs.clear()
        valeurs.put(MediaStore.Video.Media.IS_PENDING, 0)
        res.update(uri, valeurs, null, null)
        temp.delete()
        progres("Terminé", 1f)
        return uri
    }

    private fun voixAndroid(texte: String, perso: Perso?, hommes: List<Perso>, femmes: List<Perso>): Parole {
        val (nomVoix, hauteur) = when {
            perso == null -> r.voixNarrateur to 1.0f
            perso.genre == "femme" -> r.voixFemme to ((if (r.voixFemme.isBlank()) 1.25f else 1.1f) + 0.1f * femmes.indexOf(perso))
            else -> r.voixHomme to ((if (r.voixHomme.isBlank()) 0.85f else 0.95f) - 0.08f * hommes.indexOf(perso))
        }
        return voix.synthetiser(texte, nomVoix, hauteur, r.vitesse, r.langue)
    }

    /** Niveau d'ouverture de la bouche (0 à 4) pour chaque 1/30 s, calculé sur la voix réelle. */
    private fun niveauxBouche(pcm: ShortArray, lignes: List<Ligne>): IntArray {
        val n = pcm.size * IPS / Audio.TAUX + 1
        val ech = Audio.TAUX / IPS
        val rms = DoubleArray(n)
        for (k in 0 until n) {
            var somme = 0.0
            val a = k * ech
            val b = min(pcm.size, a + ech)
            for (j in a until b) { val v = pcm[j].toDouble(); somme += v * v }
            rms[k] = if (b > a) sqrt(somme / (b - a)) else 0.0
        }
        val niveaux = IntArray(n)
        for (l in lignes) {
            val i0 = (l.debut * IPS).toInt().coerceIn(0, n - 1)
            val i1 = (l.fin * IPS).toInt().coerceIn(i0, n - 1)
            val tri = rms.copyOfRange(i0, i1 + 1).sorted()
            val ref = tri[(tri.size * 0.9).toInt().coerceAtMost(tri.size - 1)]
            if (ref <= 0) continue
            for (k in i0..i1) {
                val x = rms[k] / ref
                niveaux[k] = when { x < 0.15 -> 0; x < 0.38 -> 1; x < 0.6 -> 2; x < 0.85 -> 3; else -> 4 }
            }
        }
        return niveaux
    }

    /** Groupes de 3 mots maximum, coupés après la ponctuation. */
    private fun grouper(mots: List<Pair<Double, String>>, finLigne: Double, qui: String?): List<Groupe> {
        val paquets = mutableListOf<MutableList<Pair<Double, String>>>()
        var cur = mutableListOf<Pair<Double, String>>()
        for (m in mots) {
            cur.add(m)
            if (cur.size >= 3 || m.second.last() in ".!?,:;…؟") { paquets.add(cur); cur = mutableListOf() }
        }
        if (cur.isNotEmpty()) paquets.add(cur)
        return paquets.mapIndexed { i, g ->
            val fin = if (i + 1 < paquets.size) paquets[i + 1].first().first else finLigne + 0.15
            Groupe(g.first().first, max(fin, g.first().first + 0.3), g, qui)
        }
    }

    private fun tailleVideo(): Pair<Int, Int> {
        try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (ci in infos) {
                if (!ci.isEncoder || MediaFormat.MIMETYPE_VIDEO_AVC !in ci.supportedTypes) continue
                val cap = ci.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                if (cap.isSizeSupported(1080, 1920)) return 1080 to 1920
            }
        } catch (_: Exception) {}
        return 720 to 1280 // certains téléphones n'encodent pas le 1080 vertical
    }

    private fun encoderAudio(pcm: ShortArray): Pair<MediaFormat, List<Triple<ByteArray, Long, Int>>> {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Audio.TAUX, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val ae = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        ae.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        ae.start()
        val info = MediaCodec.BufferInfo()
        val res = mutableListOf<Triple<ByteArray, Long, Int>>()
        var formatSortie: MediaFormat? = null
        var pos = 0
        var entreeFinie = false
        try {
            while (true) {
                if (!entreeFinie) {
                    val i = ae.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val b = ae.getInputBuffer(i)!!
                        b.clear()
                        b.order(ByteOrder.nativeOrder())
                        val n = min(b.remaining() / 2, pcm.size - pos)
                        val pts = pos * 1_000_000L / Audio.TAUX
                        if (n <= 0) {
                            ae.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entreeFinie = true
                        } else {
                            b.asShortBuffer().put(pcm, pos, n)
                            ae.queueInputBuffer(i, 0, n * 2, pts, 0)
                            pos += n
                        }
                    }
                }
                val o = ae.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    formatSortie = ae.outputFormat
                } else if (o >= 0) {
                    val b = ae.getOutputBuffer(o)!!
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val data = ByteArray(info.size)
                        b.position(info.offset); b.get(data, 0, info.size)
                        res.add(Triple(data, info.presentationTimeUs, info.flags))
                    }
                    ae.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            try { ae.stop() } catch (_: Exception) {}
            ae.release()
        }
        return (formatSortie ?: throw ErreurStudio("Encodage du son impossible.")) to res
    }

    /** Écrit les images encodées. Horodatage = instant réel où l'image a été dessinée. */
    private fun viderEncodeur(enc: MediaCodec, mux: MediaMuxer, formatAudio: MediaFormat,
                              audio: List<Triple<ByteArray, Long, Int>>, duree: Double) {
        val info = MediaCodec.BufferInfo()
        var pisteV = -1
        var demarre = false
        var premier = -1L
        var dernier = -1L
        val maxUs = (duree * 1_000_000).toLong() + 1_000_000
        while (true) {
            val o = enc.dequeueOutputBuffer(info, 10_000)
            when {
                o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (annule) return
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    pisteV = mux.addTrack(enc.outputFormat)
                    val pisteA = mux.addTrack(formatAudio)
                    mux.start()
                    demarre = true
                    val ia = MediaCodec.BufferInfo()
                    for ((data, pts, flags) in audio) {
                        ia.set(0, data.size, pts, flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                        mux.writeSampleData(pisteA, ByteBuffer.wrap(data), ia)
                    }
                }
                o >= 0 -> {
                    val b = enc.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && demarre) {
                        if (premier < 0) premier = info.presentationTimeUs
                        var pts = info.presentationTimeUs - premier
                        // sécurité : horodatage toujours croissant et raisonnable
                        if (pts <= dernier || pts > maxUs) pts = dernier + 1_000_000L / IPS
                        dernier = pts
                        info.presentationTimeUs = pts
                        b.position(info.offset); b.limit(info.offset + info.size)
                        mux.writeSampleData(pisteV, b, info)
                    }
                    enc.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        if (demarre) mux.stop()
                        return
                    }
                }
            }
        }
    }

    /** Dessin d'une image de la vidéo. */
    private inner class Dessin(val p: Projet, val W: Int, val H: Int, val lignes: List<Ligne>, val niveaux: IntArray) {
        private var indexCharge = -1
        private var fond: Bitmap? = null
        private val filtre = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val gras = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        private val taille = W * 0.085f
        private val remplissage = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = gras; textSize = taille }
        private val contour = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = gras; textSize = taille; style = Paint.Style.STROKE
            strokeWidth = taille * 0.16f; strokeJoin = Paint.Join.ROUND; color = Color.BLACK
        }
        private val anime = p.style == "anime"
        private val acteurs = if (anime) p.persos.take(3) else emptyList()
        private val couleurs = acteurs.mapIndexed { i, a -> Personnages.couleurDe(a, i) }
        private val positions = when (acteurs.size) { 1 -> listOf(0.5f); 2 -> listOf(0.27f, 0.73f); else -> listOf(0.18f, 0.5f, 0.82f) }
        private val hauteurPerso = H * (if (acteurs.size >= 3) 0.25f else 0.30f)
        private val modePhrase = r.sousTitres == "phrase"
        private val position = r.positionST
        private val sol = H * (if (modePhrase && position == "bas") 0.74f else 0.83f)
        private val texteST = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); textSize = W * r.tailleST; color = Color.WHITE
        }
        private var cleST = ""
        private var mepST: StaticLayout? = null
        private val fondST = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(175, 10, 10, 15) }
        private val clignements: List<List<Double>> = acteurs.map { a ->
            val rnd = java.util.Random(a.nom.hashCode().toLong())
            val l = mutableListOf<Double>()
            var x = 1.0 + rnd.nextDouble() * 2
            while (x < 600) { l.add(x); x += 2.2 + rnd.nextDouble() * 2.6 }
            l
        }
        private val bandeau: StaticLayout? = if (p.titre.isNotBlank()) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = gras; textSize = W * 0.06f; color = Color.rgb(20, 20, 20) }
            StaticLayout.Builder.obtain(p.titre, 0, p.titre.length, tp, (W * 0.8f).toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(3).build()
        } else null
        private val credit = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = W * 0.024f; color = Color.WHITE; setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        private val etiquette = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = gras; textSize = W * 0.042f; color = Color.WHITE }

        fun image(c: Canvas, scene: Int, avancement: Double, groupe: Groupe?, t: Double) {
            charger(scene)
            c.drawColor(Color.BLACK)
            val zoom = (if (scene % 2 == 0) 1.0 + 0.06 * avancement else 1.06 - 0.06 * avancement).toFloat()
            fond?.let {
                c.save()
                c.scale(zoom, zoom, W / 2f, H / 2f)
                c.drawBitmap(it, 0f, 0f, filtre)
                c.restore()
            }
            if (anime) dessinerActeurs(c, t)
            if (scene == 0 && bandeau != null) dessinerBandeau(c)
            val cr = p.scenes[scene].credit
            if (cr != null && !cr.contains("IA")) c.drawText(cr, W * 0.04f, H * 0.80f, credit)
            if (modePhrase) dessinerPhrase(c, t)
            else if (groupe != null) dessinerSousTitre(c, groupe, t)
        }

        /** Phrase entière, lisible, sur fond sombre ; le mot prononcé est en jaune. */
        private fun dessinerPhrase(c: Canvas, t: Double) {
            val l = lignes.lastOrNull { t >= it.debut && t < it.fin + 0.2 } ?: return
            if (l.texte.isBlank()) return
            val actif = l.mots.indexOfLast { it.first <= t }
            val cle = "${l.debut}|$actif"
            if (cle != cleST) {
                cleST = cle
                val sp = android.text.SpannableString(l.texte)
                val mots = Regex("\\S+").findAll(l.texte).toList()
                if (actif in mots.indices) {
                    sp.setSpan(android.text.style.ForegroundColorSpan(JAUNE), mots[actif].range.first,
                        mots[actif].range.last + 1, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                mepST = StaticLayout.Builder.obtain(sp, 0, sp.length, texteST, (W * 0.84f).toInt())
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.08f).setMaxLines(4).build()
            }
            val mep = mepST ?: return
            val marge = W * 0.035f
            val largeur = (0 until mep.lineCount).maxOf { mep.getLineWidth(it) } + marge * 2
            val hauteur = mep.height + marge * 1.4f
            val haut = when (position) {
                "haut" -> H * 0.22f
                "milieu" -> H * 0.5f - hauteur / 2
                else -> H * 0.88f - hauteur
            }
            val gauche = (W - largeur) / 2
            c.drawRoundRect(RectF(gauche, haut, gauche + largeur, haut + hauteur), marge, marge, fondST)
            // nom de celui qui parle, dans sa couleur
            val j = acteurs.indexOfFirst { it.nom.equals(l.qui ?: "", ignoreCase = true) }
            if (j >= 0) {
                val nom = acteurs[j].nom
                val lw = etiquette.measureText(nom) + W * 0.05f
                val lh = etiquette.textSize * 1.55f
                val top = haut - lh * 0.6f
                c.drawRoundRect(RectF(gauche + marge, top, gauche + marge + lw, top + lh), lh / 2, lh / 2,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = couleurs[j] })
                c.drawText(nom, gauche + marge + W * 0.025f, top + lh * 0.7f, etiquette)
            }
            c.save()
            c.translate((W - mep.width) / 2f, haut + marge * 0.7f)
            mep.draw(c)
            c.restore()
        }

        private fun dessinerActeurs(c: Canvas, t: Double) {
            val ligne = lignes.lastOrNull { t >= it.debut && t < it.fin }
            val parle = ligne?.qui
            val k = (t * IPS).toInt().coerceIn(0, niveaux.size - 1)
            acteurs.forEachIndexed { i, a ->
                val cx = W * positions[i]
                val luiParle = parle != null && parle.equals(a.nom, ignoreCase = true)
                val regard = when {
                    parle == null || luiParle -> 0f
                    else -> {
                        val j = acteurs.indexOfFirst { it.nom.equals(parle, ignoreCase = true) }
                        if (j < 0) 0f else if (positions[j] > positions[i]) 1f else -1f
                    }
                }
                val cligne = clignements[i].any { t - it in 0.0..0.13 }
                var dy = (sin(t * 2 * Math.PI * 0.5 + i * 2.1) * H * 0.004).toFloat()
                if (luiParle && ligne != null) dy -= Personnages.saut(t, ligne.debut) * H * 0.012f
                dy += Personnages.entree(t, 0.12 * i) * hauteurPerso * 1.3f
                Personnages.dessiner(c, a.forme, couleurs[i], cx, sol + dy, hauteurPerso,
                    Personnages.Pose(regard, cligne, if (luiParle) niveaux[k] else 0, luiParle, t))
            }
        }

        private fun dessinerBandeau(c: Canvas) {
            val l = bandeau ?: return
            val marge = W * 0.04f
            val largeur = (0 until l.lineCount).maxOf { l.getLineWidth(it) } + marge * 2
            val hauteur = l.height + marge * 1.4f
            val x = (W - largeur) / 2f
            val y = H * 0.09f
            val fondB = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = JAUNE }
            val ombre = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 0, 0, 0) }
            c.drawRoundRect(RectF(x + 8, y + 8, x + largeur + 8, y + hauteur + 8), 28f, 28f, ombre)
            c.drawRoundRect(RectF(x, y, x + largeur, y + hauteur), 28f, 28f, fondB)
            c.save()
            c.translate((W - l.width) / 2f, y + marge * 0.7f)
            l.draw(c)
            c.restore()
        }

        private fun dessinerSousTitre(c: Canvas, g: Groupe, t: Double) {
            val rtl = g.mots.any { (_, m) -> m.any { ch -> Character.getDirectionality(ch).let {
                it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } } }
            val ordre = if (rtl) g.mots.indices.reversed() else g.mots.indices
            val espace = remplissage.measureText(" ")
            var largeur = g.mots.sumOf { remplissage.measureText(it.second).toDouble() }.toFloat() + espace * (g.mots.size - 1)
            var echelle = 1f
            if (largeur > W * 0.9f) { echelle = W * 0.9f / largeur; largeur *= echelle }
            remplissage.textSize = taille * echelle
            contour.textSize = taille * echelle
            contour.strokeWidth = taille * echelle * 0.16f
            val actif = g.mots.indexOfLast { it.first <= t }
            val y = if (anime) H * 0.42f else H * 0.66f
            // étiquette du nom de celui qui parle (couleur du personnage)
            val j = acteurs.indexOfFirst { it.nom.equals(g.qui ?: "", ignoreCase = true) }
            if (j >= 0) {
                val nom = acteurs[j].nom
                val lw = etiquette.measureText(nom) + W * 0.05f
                val lh = etiquette.textSize * 1.6f
                val top = y - taille * echelle - lh - 12
                c.drawRoundRect(RectF((W - lw) / 2, top, (W + lw) / 2, top + lh), lh / 2, lh / 2,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = couleurs[j] })
                c.drawText(nom, (W - etiquette.measureText(nom)) / 2, top + lh * 0.7f, etiquette)
            }
            var x = (W - largeur) / 2f
            for (idx in ordre) {
                val m = g.mots[idx].second
                c.drawText(m, x, y, contour)
                remplissage.color = if (idx == actif) JAUNE else Color.WHITE
                c.drawText(m, x, y, remplissage)
                x += remplissage.measureText(m) + espace * echelle
            }
            remplissage.textSize = taille
            contour.textSize = taille
        }

        /** Prépare l'image de fond de la scène (recadrée, ou sur fond flou si le format ne va pas). */
        private fun charger(scene: Int) {
            if (scene == indexCharge) return
            fond = null // pas de recycle() : l'image peut encore servir au dessin matériel en cours
            indexCharge = scene
            val chemin = p.scenes[scene].image?.let { File(p.dossier(ctx), it) }
            val cible = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val c = Canvas(cible)
            if (chemin == null || !chemin.exists()) {
                c.drawColor(Color.rgb(30, 60, 114))
                fond = cible
                return
            }
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(chemin.absolutePath, opts)
            var echant = 1
            while (opts.outWidth / (echant * 2) >= W && opts.outHeight / (echant * 2) >= H) echant *= 2
            val src = BitmapFactory.decodeFile(chemin.absolutePath, BitmapFactory.Options().apply { inSampleSize = echant })
            if (src == null) { c.drawColor(Color.rgb(30, 60, 114)); fond = cible; return }
            val couvrir = max(W / src.width.toFloat(), H / src.height.toFloat())
            val ecartFormat = abs(ln((src.width / src.height.toFloat()) / (W / H.toFloat())))
            if (ecartFormat > 0.45f) {
                val mini = Bitmap.createScaledBitmap(src, max(1, W / 16), max(1, H / 16), true)
                c.drawBitmap(mini, null, RectF(0f, 0f, W.toFloat(), H.toFloat()), filtre)
                c.drawColor(Color.argb(70, 0, 0, 0))
                val ajuster = min(W / src.width.toFloat(), H / src.height.toFloat()) * 0.96f
                val w = src.width * ajuster; val h = src.height * ajuster
                c.drawBitmap(src, null, RectF((W - w) / 2, (H - h) / 2, (W + w) / 2, (H + h) / 2), filtre)
            } else {
                val w = src.width * couvrir; val h = src.height * couvrir
                c.drawBitmap(src, null, RectF((W - w) / 2, (H - h) / 2, (W + w) / 2, (H + h) / 2), filtre)
            }
            fond = cible
        }

        fun liberer() { fond = null }
    }
}
