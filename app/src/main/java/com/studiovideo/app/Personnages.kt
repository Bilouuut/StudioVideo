package com.studiovideo.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Personnages dessinés par l'appli, avec un modelé « 3D » (dégradés, reflets, ombre douce).
 * Ils bougent : entrée en sautant, respiration, clignements, regard vers celui qui parle,
 * bouche qui suit la voix, petits sauts quand ils parlent.
 */
object Personnages {
    val FORMES = listOf("rond", "grand", "chat")
    private val COULEURS = listOf("#F4A261", "#8AC926", "#6A9CFF", "#FF6B9A", "#B388EB", "#FFCA3A", "#4CC9F0", "#FF8C42")

    fun couleurDe(p: Perso, index: Int): Int = try {
        Color.parseColor(p.couleur.ifBlank { COULEURS[index % COULEURS.size] })
    } catch (e: Exception) {
        Color.parseColor(COULEURS[index % COULEURS.size])
    }

    private fun melange(c: Int, vers: Int, f: Float): Int = Color.rgb(
        (Color.red(c) + (Color.red(vers) - Color.red(c)) * f).toInt(),
        (Color.green(c) + (Color.green(vers) - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (Color.blue(vers) - Color.blue(c)) * f).toInt())

    fun clair(c: Int, f: Float = 0.45f) = melange(c, Color.WHITE, f)
    fun fonce(c: Int, f: Float = 0.45f) = melange(c, Color.BLACK, f)

    /** État d'un personnage pour une image de la vidéo. */
    class Pose(
        val regard: Float,      // -1 = gauche, 0 = face, 1 = droite
        val yeuxFermes: Boolean,
        val bouche: Int,        // 0 = fermée … 4 = grande ouverte
        val parle: Boolean,
        val temps: Double,
    )

    /**
     * Dessine le personnage, pieds posés en (cx, sol), hauteur h pixels.
     */
    fun dessiner(c: Canvas, forme: String, couleur: Int, cx: Float, sol: Float, h: Float, pose: Pose) {
        val u = h / 125f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val trait = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.5f; color = fonce(couleur, 0.55f)
            strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        }

        // ombre au sol
        paint.shader = RadialGradient(cx, sol, 45 * u, Color.argb(110, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawOval(RectF(cx - 45 * u, sol - 7 * u, cx + 45 * u, sol + 7 * u), paint)
        paint.shader = null

        // léger écrasement / étirement quand il parle (effet « cartoon »)
        val etire = if (pose.parle) 1f + 0.035f * sin(pose.temps * 2 * PI * 3.2).toFloat() else
            1f + 0.012f * sin(pose.temps * 2 * PI * 0.5).toFloat()
        c.save()
        c.translate(cx - 50 * u, sol - 125 * u * etire)
        c.scale(u * (2f - etire), u * etire)
        // à partir d'ici : coordonnées en « unités » (boîte 100 × 125)

        val corps = couleur
        val ombre = fonce(couleur, 0.35f)

        // pieds et bras (derrière le corps)
        paint.color = ombre
        for (x in listOf(24f, 56f)) { c.drawOval(RectF(x, 106f, x + 20f, 122f), paint); c.drawOval(RectF(x, 106f, x + 20f, 122f), trait) }
        val brasY = if (forme == "grand") 60f else 74f
        val balancement = (if (pose.parle) 6f else 2f) * sin(pose.temps * 2 * PI * (if (pose.parle) 2.2 else 0.6)).toFloat()
        paint.shader = LinearGradient(0f, brasY, 0f, brasY + 22f, clair(corps, 0.2f), fonce(corps, 0.2f), Shader.TileMode.CLAMP)
        c.drawOval(RectF(2f, brasY - balancement, 17f, brasY + 22f - balancement), paint)
        c.drawOval(RectF(83f, brasY + balancement, 98f, brasY + 22f + balancement), paint)
        paint.shader = null
        c.drawOval(RectF(2f, brasY - balancement, 17f, brasY + 22f - balancement), trait)
        c.drawOval(RectF(83f, brasY + balancement, 98f, brasY + 22f + balancement), trait)

        // oreilles de chat
        if (forme == "chat") {
            for ((ext, int) in listOf(
                floatArrayOf(16f, 58f, 20f, 14f, 46f, 40f) to floatArrayOf(23f, 49f, 25f, 25f, 40f, 40f),
                floatArrayOf(84f, 58f, 80f, 14f, 54f, 40f) to floatArrayOf(77f, 49f, 75f, 25f, 60f, 40f))) {
                val pe = Path().apply { moveTo(ext[0], ext[1]); lineTo(ext[2], ext[3]); lineTo(ext[4], ext[5]); close() }
                paint.color = corps; c.drawPath(pe, paint); c.drawPath(pe, trait)
                val pi = Path().apply { moveTo(int[0], int[1]); lineTo(int[2], int[3]); lineTo(int[4], int[5]); close() }
                paint.color = Color.rgb(255, 160, 175); c.drawPath(pi, paint)
            }
        }

        // corps avec modelé : lumière en haut à gauche, ombre en bas à droite
        val boite = if (forme == "grand") RectF(17f, 6f, 83f, 112f) else RectF(10f, 32f, 90f, 112f)
        paint.shader = RadialGradient(boite.left + boite.width() * 0.35f, boite.top + boite.height() * 0.3f,
            boite.height() * 0.95f, intArrayOf(clair(corps, 0.4f), corps, fonce(corps, 0.35f)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        if (forme == "grand") c.drawRoundRect(boite, 30f, 30f, paint) else c.drawOval(boite, paint)
        paint.shader = null
        trait.strokeWidth = 1.6f
        if (forme == "grand") c.drawRoundRect(boite, 30f, 30f, trait) else c.drawOval(boite, trait)

        // ventre et reflet brillant
        paint.color = Color.argb(150, 255, 255, 255)
        if (forme == "grand") c.drawOval(RectF(31f, 74f, 69f, 108f), paint) else c.drawOval(RectF(32f, 92f, 68f, 110f), paint)
        paint.color = Color.argb(140, 255, 255, 255)
        val ry = if (forme == "grand") 14f else 40f
        c.drawOval(RectF(26f, ry, 42f, ry + 8f), paint)
        paint.color = Color.argb(200, 255, 255, 255)
        c.drawOval(RectF(29f, ry + 1.5f, 34f, ry + 4f), paint)

        val yy = if (forme == "grand") 36f else 62f   // hauteur des yeux
        val yb = if (forme == "grand") 60f else 85f   // hauteur de la bouche

        // joues
        paint.color = Color.argb(110, 255, 110, 130)
        c.drawOval(RectF(21f, yy + 11f, 33f, yy + 18f), paint)
        c.drawOval(RectF(67f, yy + 11f, 79f, yy + 18f), paint)

        // yeux
        for (x in listOf(38f, 62f)) {
            if (pose.yeuxFermes) {
                val t = Paint(trait).apply { color = Color.rgb(40, 25, 30); strokeWidth = 2.2f }
                c.drawArc(RectF(x - 8f, yy - 6f, x + 8f, yy + 6f), 15f, 150f, false, t)
            } else {
                paint.color = Color.WHITE
                c.drawOval(RectF(x - 9f, yy - 11f, x + 9f, yy + 11f), paint)
                c.drawOval(RectF(x - 9f, yy - 11f, x + 9f, yy + 11f), Paint(trait).apply { strokeWidth = 1f })
                val dx = 3.2f * pose.regard
                paint.color = Color.rgb(30, 20, 30)
                c.drawOval(RectF(x + dx - 5f, yy - 4f, x + dx + 5f, yy + 6f), paint)
                paint.color = Color.WHITE
                c.drawOval(RectF(x + dx - 3f, yy - 3f, x + dx - 0.5f, yy - 0.5f), paint)
            }
        }

        // bouche
        val tb = Paint(trait).apply { color = Color.rgb(70, 25, 35); strokeWidth = 2f }
        if (pose.bouche <= 0) {
            c.drawArc(RectF(42f, yb - 7f, 58f, yb + 3f), 20f, 140f, false, tb)
        } else {
            val w = 5f + 1.8f * pose.bouche
            val hb = 2.5f + 2.6f * pose.bouche
            val ovale = RectF(50f - w, yb - hb * 0.45f, 50f + w, yb + hb * 0.95f)
            paint.color = Color.rgb(90, 20, 35)
            c.drawOval(ovale, paint)
            c.save()
            c.clipPath(Path().apply { addOval(ovale, Path.Direction.CW) })
            paint.color = Color.rgb(240, 110, 130)
            c.drawOval(RectF(50f - w * 0.7f, yb + hb * 0.25f, 50f + w * 0.7f, yb + hb * 1.4f), paint)
            c.restore()
            c.drawOval(ovale, Paint(tb).apply { strokeWidth = 1.2f })
        }

        // moustaches de chat
        if (forme == "chat") {
            val tm = Paint(trait).apply { strokeWidth = 0.9f; color = fonce(corps, 0.6f) }
            for (sgn in listOf(-1f, 1f)) for (dy in listOf(-3f, 2f)) {
                c.drawLine(50f + sgn * 14f, yb - 2f, 50f + sgn * 30f, yb - 2f + dy * 1.6f, tm)
            }
        }
        c.restore()
    }

    /** Petit sautillement d'entrée (courbe « ease out back »). */
    fun entree(t: Double, retard: Double): Float {
        val x = ((t - retard) / 0.55).coerceIn(0.0, 1.0)
        val c1 = 1.70158
        val e = 1 + (c1 + 1) * Math.pow(x - 1, 3.0) + c1 * Math.pow(x - 1, 2.0)
        return (1 - e).toFloat()
    }

    /** Hauteur du saut quand le personnage parle. */
    fun saut(t: Double, debutReplique: Double): Float =
        abs(sin((t - debutReplique) * 2 * PI * 1.7)).toFloat()
}
