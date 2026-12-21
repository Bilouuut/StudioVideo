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

/** Fabrique la vidéo MP4 : voix, images avec zoom lent, sous-titres karaoké, bandeau de titre. */
class Rendu(private val ctx: Context, private val r: Reglages, private val voix: Voix) {
    companion object {
        const val IPS = 30
        private const val PAUSE_DEBUT = 0.3
        private const val PAUSE_ENTRE = 0.25
        private const val PAUSE_SCENE = 0.4
        private val JAUNE = Color.rgb(255, 214, 10)
    }

    private class Groupe(val debut: Double, val fin: Double, val mots: List<Pair<Double, String>>)
    private class Plan(val index: Int, val debut: Double, val fin: Double)

    @Volatile var annule = false

    fun creer(p: Projet, progres: (String, Float) -> Unit): Uri {
        // ---------- 1. voix
        val morceaux = mutableListOf(Audio.silence(PAUSE_DEBUT))
        var t = PAUSE_DEBUT
        val plans = mutableListOf<Plan>()
        val groupes = mutableListOf<Groupe>()
        val total = p.scenes.sumOf { it.repliques.size }.coerceAtLeast(1)
        var fait = 0
        val hommes = p.persos.filter { it.genre == "homme" }
        val femmes = p.persos.filter { it.genre == "femme" }
        p.scenes.forEachIndexed { i, s ->
            val debutScene = if (i == 0) 0.0 else t
            for (rep in s.repliques) {
                if (annule) throw ErreurStudio("Création annulée.")
                progres("Voix ${fait + 1}/$total…", 0.3f * fait / total)
                val perso = p.persoDe(rep.qui)
                val (nomVoix, hauteur) = when {
                    perso == null -> r.voixNarrateur to 1.0f
                    perso.genre == "femme" -> r.voixFemme to ((if (r.voixFemme.isBlank()) 1.25f else 1.1f) + 0.1f * femmes.indexOf(perso))
                    else -> r.voixHomme to ((if (r.voixHomme.isBlank()) 0.85f else 0.95f) - 0.08f * hommes.indexOf(perso))
                }
                val parole = voix.synthetiser(rep.texte, nomVoix, hauteur, r.vitesse, r.langue)
                morceaux.add(parole.pcm)
                groupes.addAll(grouper(parole.mots.map { (x, m) -> (t + x) to m }, t + parole.duree))
                t += parole.duree
                morceaux.add(Audio.silence(PAUSE_ENTRE)); t += PAUSE_ENTRE
                fait++
            }
            morceaux.add(Audio.silence(PAUSE_SCENE)); t += PAUSE_SCENE
            plans.add(Plan(i, debutScene, t))
        }
        morceaux.add(Audio.silence(0.5)); t += 0.5
        val duree = t
        val pcm = ShortArray(morceaux.sumOf { it.size })
        var pos = 0
        for (m in morceaux) { System.arraycopy(m, 0, pcm, pos, m.size); pos += m.size }

        // ---------- 2. son AAC
        progres("Encodage du son…", 0.32f)
        val (formatAudio, echantillonsAudio) = encoderAudio(pcm)

        // ---------- 3. image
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
                viderEncodeur(enc, mux, formatAudio, echantillonsAudio)
            } catch (e: Throwable) {
                erreurSortie = e
            }
        }
        sortie.start()

        val dessin = Dessin(p, W, H)
        val nbImages = (duree * IPS).toInt() + 1
        try {
            for (i in 0 until nbImages) {
                if (annule || erreurSortie != null) break
                val ti = i.toDouble() / IPS
                val plan = plans.lastOrNull { ti >= it.debut } ?: plans.first()
                val c = surface.lockHardwareCanvas()
                try {
                    dessin.image(c, plan.index, (ti - plan.debut) / max(0.1, plan.fin - plan.debut),
                        groupes.lastOrNull { ti >= it.debut && ti < it.fin }, ti)
                } finally {
                    surface.unlockCanvasAndPost(c)
                }
                if (i % IPS == 0) progres("Image ${(ti).toInt()} s / ${duree.toInt()} s…", 0.35f + 0.6f * i / nbImages)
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

        // ---------- 4. copie dans Films/StudioVideo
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

    /** Groupes de 3 mots maximum, coupés après la ponctuation. */
    private fun grouper(mots: List<Pair<Double, String>>, finLigne: Double): List<Groupe> {
        val paquets = mutableListOf<MutableList<Pair<Double, String>>>()
        var cur = mutableListOf<Pair<Double, String>>()
        for (m in mots) {
            cur.add(m)
            if (cur.size >= 3 || m.second.last() in ".!?,:;…؟") { paquets.add(cur); cur = mutableListOf() }
        }
        if (cur.isNotEmpty()) paquets.add(cur)
        return paquets.mapIndexed { i, g ->
            val fin = if (i + 1 < paquets.size) paquets[i + 1].first().first else finLigne + 0.15
            Groupe(g.first().first, max(fin, g.first().first + 0.3), g)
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

    private fun viderEncodeur(enc: MediaCodec, mux: MediaMuxer, formatAudio: MediaFormat,
                              audio: List<Triple<ByteArray, Long, Int>>) {
        val info = MediaCodec.BufferInfo()
        var pisteV = -1
        var demarre = false
        var n = 0L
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
                        // horodatage régulier : 30 images par seconde exactement
                        info.presentationTimeUs = n * 1_000_000L / IPS
                        n++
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
    private inner class Dessin(val p: Projet, val W: Int, val H: Int) {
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
        private val bandeau: StaticLayout? = if (p.titre.isNotBlank()) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = gras; textSize = W * 0.06f; color = Color.rgb(20, 20, 20) }
            StaticLayout.Builder.obtain(p.titre, 0, p.titre.length, tp, (W * 0.8f).toInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(3).build()
        } else null
        private val credit = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = W * 0.024f; color = Color.WHITE; setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }

        fun image(c: Canvas, scene: Int, avancement: Double, groupe: Groupe?, t: Double) {
            charger(scene)
            c.drawColor(Color.BLACK)
            val zoom = (if (scene % 2 == 0) 1.0 + 0.08 * avancement else 1.08 - 0.08 * avancement).toFloat()
            fond?.let {
                c.save()
                c.scale(zoom, zoom, W / 2f, H / 2f)
                c.drawBitmap(it, 0f, 0f, filtre)
                c.restore()
            }
            if (scene == 0 && bandeau != null) dessinerBandeau(c)
            val cr = p.scenes[scene].credit
            if (cr != null && !cr.contains("IA")) {
                c.drawText(cr, W * 0.04f, H * 0.80f, credit)
            }
            if (groupe != null) dessinerSousTitre(c, groupe, t)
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
            val mots = if (rtl) g.mots.reversed() else g.mots
            var echelle = 1f
            val espace = remplissage.measureText(" ")
            var largeur = mots.sumOf { remplissage.measureText(it.second).toDouble() }.toFloat() + espace * (mots.size - 1)
            if (largeur > W * 0.9f) { echelle = W * 0.9f / largeur; largeur *= echelle }
            remplissage.textSize = taille * echelle
            contour.textSize = taille * echelle
            contour.strokeWidth = taille * echelle * 0.16f
            val actif = g.mots.indexOfLast { it.first <= t }
            var x = (W - largeur) / 2f
            val y = H * 0.66f
            for (m in mots) {
                val indexReel = g.mots.indexOf(m)
                c.drawText(m.second, x, y, contour)
                remplissage.color = if (indexReel == actif) JAUNE else Color.WHITE
                c.drawText(m.second, x, y, remplissage)
                x += remplissage.measureText(m.second) + espace * echelle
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
                // fond flou (réduction puis agrandissement) + image entière au centre
                val mini = Bitmap.createScaledBitmap(src, max(1, W / 16), max(1, H / 16), true)
                c.drawBitmap(mini, null, RectF(0f, 0f, W.toFloat(), H.toFloat()), filtre)
                c.drawColor(Color.argb(70, 0, 0, 0))
                mini.recycle()
                val ajuster = min(W / src.width.toFloat(), H / src.height.toFloat()) * 0.96f
                val w = src.width * ajuster; val h = src.height * ajuster
                c.drawBitmap(src, null, RectF((W - w) / 2, (H - h) / 2, (W + w) / 2, (H + h) / 2), filtre)
            } else {
                val w = src.width * couvrir; val h = src.height * couvrir
                c.drawBitmap(src, null, RectF((W - w) / 2, (H - h) / 2, (W + w) / 2, (H + h) / 2), filtre)
            }
            src.recycle()
            fond = cible
        }

        fun liberer() { fond = null }
    }
}
