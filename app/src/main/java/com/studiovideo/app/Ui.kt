package com.studiovideo.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/** Petites briques d'interface (sans bibliothèque externe). */
object Couleurs {
    val FOND = Color.rgb(246, 244, 239)
    val CARTE = Color.WHITE
    val ENCRE = Color.rgb(29, 27, 22)
    val DOUX = Color.rgb(107, 102, 92)
    val LIGNE = Color.rgb(230, 225, 214)
    val JAUNE = Color.rgb(255, 214, 10)
    val ROUGE = Color.rgb(214, 69, 69)
}

fun Activity.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Activity.fondArrondi(couleur: Int, rayon: Int = 14, bord: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(couleur); cornerRadius = dp(rayon).toFloat()
        if (bord != null) setStroke(dp(1), bord)
    }

fun Activity.texte(t: String, taille: Float = 15f, gras: Boolean = false, couleur: Int = Couleurs.ENCRE): TextView =
    TextView(this).apply {
        text = t; textSize = taille; setTextColor(couleur)
        if (gras) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(2), 0, dp(2))
    }

fun Activity.bouton(t: String, style: String = "normal", action: () -> Unit): Button = Button(this).apply {
    text = t; isAllCaps = false; textSize = 15f
    when (style) {
        "principal" -> { background = fondArrondi(Couleurs.JAUNE, 12); setTextColor(Couleurs.ENCRE) }
        "noir" -> { background = fondArrondi(Couleurs.ENCRE, 12); setTextColor(Color.WHITE) }
        "danger" -> { background = fondArrondi(Color.WHITE, 12, Couleurs.ROUGE); setTextColor(Couleurs.ROUGE) }
        else -> { background = fondArrondi(Color.WHITE, 12, Couleurs.LIGNE); setTextColor(Couleurs.ENCRE) }
    }
    setPadding(dp(14), dp(10), dp(14), dp(10))
    setOnClickListener { action() }
}

fun Activity.champ(indice: String, valeur: String = "", lignes: Int = 1, secret: Boolean = false): EditText =
    EditText(this).apply {
        hint = indice; setText(valeur); textSize = 15f
        background = fondArrondi(Color.WHITE, 10, Couleurs.LIGNE)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        if (lignes > 1) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = lignes; gravity = Gravity.TOP or Gravity.START
        } else if (secret) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
    }

fun Activity.liste(options: List<String>, choisi: Int = 0): Spinner = Spinner(this).apply {
    adapter = ArrayAdapter(this@liste, android.R.layout.simple_spinner_dropdown_item, options)
    setSelection(choisi.coerceIn(0, (options.size - 1).coerceAtLeast(0)))
    background = fondArrondi(Color.WHITE, 10, Couleurs.LIGNE)
}

fun Activity.colonne(marge: Int = 0, espace: Int = 8): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(marge), dp(marge), dp(marge), dp(marge))
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    dividerDrawable = GradientDrawable().apply { setSize(1, dp(espace)); setColor(Color.TRANSPARENT) }
}

fun Activity.rangee(vararg vues: View): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    dividerDrawable = GradientDrawable().apply { setSize(dp(8), 1); setColor(Color.TRANSPARENT) }
    vues.forEach { addView(it) }
}

fun Activity.defilableHorizontal(contenu: View): HorizontalScrollView = HorizontalScrollView(this).apply {
    isHorizontalScrollBarEnabled = false
    addView(contenu)
}

fun Activity.carte(): LinearLayout = colonne(14, 8).apply {
    background = fondArrondi(Couleurs.CARTE, 14, Couleurs.LIGNE)
    elevation = dp(1).toFloat()
}

fun Activity.page(contenu: LinearLayout): ScrollView = ScrollView(this).apply {
    isFillViewport = true
    addView(contenu, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
}

fun Activity.pleineLargeur(v: View): View = v.apply {
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
}

fun Activity.info(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

fun Activity.alerte(titre: String, message: String) {
    if (isFinishing) return
    AlertDialog.Builder(this).setTitle(titre).setMessage(message).setPositiveButton("OK", null).show()
}

/** Suivi d'une tâche longue (dialogue avec barre de progression). */
class Suivi(private val activite: Activity, titre: String, private val surArret: () -> Unit) {
    @Volatile var arrete = false
    private val message = activite.texte("Préparation…", 15f)
    private val barre = ProgressBar(activite, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; isIndeterminate = true }
    private val dialogue: AlertDialog = AlertDialog.Builder(activite)
        .setTitle(titre)
        .setView(activite.colonne(20, 12).apply { addView(message); addView(barre) })
        .setCancelable(false)
        .setNegativeButton("Arrêter") { _, _ -> arrete = true; surArret() }
        .show()

    fun texte(t: String) = activite.runOnUiThread { message.text = t }

    fun avance(f: Float) = activite.runOnUiThread {
        barre.isIndeterminate = false
        barre.progress = (f.coerceIn(0f, 1f) * 1000).toInt()
    }

    fun fermer() = activite.runOnUiThread { try { dialogue.dismiss() } catch (_: Exception) {} }
}
