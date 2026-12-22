package com.studiovideo.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var reglages: Reglages
    private lateinit var voix: Voix
    private lateinit var contenu: FrameLayout
    private lateinit var barreOnglets: LinearLayout
    private var onglet = "creer"
    private var projet: Projet? = null          // projet ouvert dans l'éditeur
    private var champsEditeur: ChampsEditeur? = null
    private var dernierSujets: List<Sujet> = emptyList()

    private val ONGLETS = listOf("actus" to "📰 Actus", "creer" to "✏️ Créer", "videos" to "📺 Vidéos", "reglages" to "⚙️ Réglages")
    private val DUREES = listOf(30, 45, 60, 90, 180)
    private val LANGUES = listOf("fr" to "Français", "ar" to "Arabe", "en" to "Anglais")
    private val PAYS = listOf("MA" to "Maroc", "FR" to "France", "BE" to "Belgique", "CA" to "Canada",
        "DZ" to "Algérie", "TN" to "Tunisie", "SN" to "Sénégal", "US" to "États-Unis")
    private val PRESETS = listOf("Intelligence artificielle", "Astuces IA", "Nouveautés ChatGPT", "Google Gemini",
        "Outils IA gratuits", "Astuces smartphone", "Cybersécurité", "Technologie Maroc")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reglages = Reglages(this)
        voix = Voix(this)

        val racine = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Couleurs.FOND) }
        val entete = texte("🎬  Studio Vidéo", 19f, true, Color.WHITE).apply {
            setBackgroundColor(Couleurs.ENCRE); setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        contenu = FrameLayout(this)
        barreOnglets = LinearLayout(this).apply { setBackgroundColor(Couleurs.ENCRE); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        for ((cle, nom) in ONGLETS) {
            barreOnglets.addView(Button(this).apply {
                text = nom; isAllCaps = false; textSize = 13f; tag = cle
                setBackgroundColor(Color.TRANSPARENT)
                setOnClickListener { afficher(cle) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        racine.addView(entete)
        racine.addView(contenu, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        racine.addView(barreOnglets)
        racine.setOnApplyWindowInsetsListener { v, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            }
            ins
        }
        setContentView(racine)
        afficher(if (reglages.groq.isBlank()) "reglages" else "creer")
        if (reglages.groq.isBlank()) info("Bienvenue ! Commence par coller ta clé Groq (gratuite).")
    }

    override fun onDestroy() {
        voix.fermer()
        super.onDestroy()
    }

    private fun retourProjets() { enregistrerEditeur(false); projet = null; afficher("creer") }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (projet != null) retourProjets()
        else if (onglet != "creer") afficher("creer")
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun afficher(cle: String) {
        if (projet != null && cle != "editeur") { enregistrerEditeur(false); projet = null }
        onglet = cle
        for (i in 0 until barreOnglets.childCount) {
            val b = barreOnglets.getChildAt(i) as Button
            val actif = b.tag == cle || (cle == "editeur" && b.tag == "creer")
            b.setTextColor(if (actif) Couleurs.ENCRE else Color.rgb(207, 202, 192))
            b.background = if (actif) fondArrondi(Couleurs.JAUNE, 10) else null
        }
        contenu.removeAllViews()
        val vue = when (cle) {
            "actus" -> ecranActus()
            "videos" -> ecranVideos()
            "reglages" -> ecranReglages()
            "editeur" -> ecranEditeur()
            else -> ecranProjets()
        }
        contenu.addView(vue)
    }

    // ------------------------------------------------------------------ tâches de fond

    private fun <T> enFond(titre: String, travail: (Suivi) -> T, fini: (T) -> Unit, surArret: () -> Unit = {}) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val suivi = Suivi(this, titre, surArret)
        Thread {
            try {
                val r = travail(suivi)
                runOnUiThread {
                    suivi.fermer()
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (!suivi.arrete) fini(r)
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    suivi.fermer()
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (!suivi.arrete) {
                        val msg = if (e is ErreurStudio) e.message ?: "Erreur" else "Erreur inattendue : ${e.javaClass.simpleName} ${e.message ?: ""}"
                        alerte("Oups", msg)
                    }
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ ACTUS

    private fun ecranActus(): View {
        val c = colonne(16, 12)
        c.addView(texte("📰 Sujets d'actualité", 20f, true))
        c.addView(texte("Les articles qui parlent du même sujet sont regroupés. Plus un sujet est repris par des sources récentes, plus il est 🔥.", 13f, couleur = Couleurs.DOUX))
        val requete = champ("Thèmes, séparés par des virgules", "Intelligence artificielle, Astuces IA")
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in PRESETS) {
            presets.addView(bouton(p) {
                val actuels = requete.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                if (p !in actuels) actuels.add(p)
                requete.setText(actuels.joinToString(", "))
            }.apply { textSize = 13f }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        val jours = liste(listOf("24 heures", "3 jours", "7 jours"), 1)
        val resultats = colonne(0, 10)
        c.addView(pleineLargeur(requete))
        c.addView(defilableHorizontal(presets))
        c.addView(rangee(texte("Période :"), jours))
        c.addView(pleineLargeur(bouton("🔎 Chercher", "principal") {
            val q = requete.text.toString()
            val j = listOf(1, 3, 7)[jours.selectedItemPosition]
            enFond("Recherche des actualités", { s ->
                s.texte("Lecture de Google Actualités…")
                Actus.chercher(q, reglages.langue, reglages.pays, j)
            }, { sujets ->
                dernierSujets = sujets
                afficherSujets(resultats, sujets)
            })
        }))
        c.addView(resultats)
        if (dernierSujets.isNotEmpty()) afficherSujets(resultats, dernierSujets)
        return page(c)
    }

    private fun afficherSujets(zone: LinearLayout, sujets: List<Sujet>) {
        zone.removeAllViews()
        for (s in sujets) {
            val k = carte()
            val flammes = "🔥".repeat(s.chaleur.toInt().coerceIn(1, 5))
            k.addView(texte(s.titre, 16f, true))
            k.addView(texte("$flammes · ${s.sources.size} source(s) · ${ilYa(s.articles.maxOf { it.date })}", 13f, couleur = Couleurs.DOUX))
            for (a in s.articles.take(3)) {
                k.addView(texte("• ${a.titre} — ${a.source}", 13f, couleur = Color.rgb(59, 111, 224)).apply {
                    setOnClickListener { ouvrirLien(a.url) }
                })
            }
            k.addView(bouton("🎬 Faire une vidéo", "principal") { dialogueNouveau(s.titre, s.articles) })
            zone.addView(k)
        }
        if (sujets.isEmpty()) zone.addView(texte("Aucun sujet trouvé.", couleur = Couleurs.DOUX))
    }

    private fun ilYa(t: Long): String {
        val h = (System.currentTimeMillis() - t) / 3_600_000.0
        return when {
            h < 1 -> "il y a moins d'1 h"
            h < 24 -> "il y a ${h.toInt()} h"
            else -> "il y a ${(h / 24).toInt()} j"
        }
    }

    private fun ouvrirLien(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { info("Impossible d'ouvrir le lien.") }
    }

    // ------------------------------------------------------------------ NOUVEAU PROJET AVEC L'IA

    private fun dialogueNouveau(sujetInitial: String, articles: List<Article>?) {
        val c = colonne(20, 10)
        val sujet = champ("Sujet de la vidéo", sujetInitial)
        val styles = RadioGroup(this)
        val rAnime = RadioButton(this).apply { text = "Dessin animé : personnages qui bougent et parlent"; id = View.generateViewId() }
        val r3d = RadioButton(this).apply { text = "Illustrations 3D (images fixes)"; id = View.generateViewId() }
        val rPhoto = RadioButton(this).apply { text = "Photos réelles + voix off"; id = View.generateViewId() }
        styles.addView(rAnime); styles.addView(r3d); styles.addView(rPhoto)
        styles.check(rAnime.id)
        val duree = liste(DUREES.map { if (it < 60) "$it s" else "${it / 60} min${if (it % 60 != 0) " 30" else ""}" }, 2)
        c.addView(sujet); c.addView(texte("Style", 13f, true, Couleurs.DOUX)); c.addView(styles)
        c.addView(rangee(texte("Durée :"), duree))
        if (articles != null) c.addView(texte("L'IA vérifie l'info sur le web et cite ses sources.", 13f, couleur = Couleurs.DOUX))
        AlertDialog.Builder(this).setTitle(if (articles != null) "Vidéo sur cette actu" else "Nouvelle vidéo avec l'IA")
            .setView(page(c))
            .setNegativeButton("Annuler", null)
            .setPositiveButton("✨ Écrire") { _, _ ->
                val s = sujet.text.toString().trim()
                if (s.isEmpty()) { info("Indique un sujet."); return@setPositiveButton }
                val style = when (styles.checkedRadioButtonId) { rPhoto.id -> "photo"; r3d.id -> "3d"; else -> "anime" }
                val d = DUREES[duree.selectedItemPosition]
                enFond("Écriture du script", { suivi ->
                    Ecrivain.ecrire(reglages, s, style, d, articles) { suivi.texte(it) }.also { it.enregistrer(this) }
                }, { p ->
                    ouvrirEditeur(p)
                    AlertDialog.Builder(this).setTitle("Script prêt ✔")
                        .setMessage("Relis le script, puis crée les images et la vidéo.")
                        .setPositiveButton("🖼️ Créer les images maintenant") { _, _ -> creerImages(false) }
                        .setNegativeButton("Plus tard", null).show()
                })
            }.show()
    }

    // ------------------------------------------------------------------ PROJETS

    private fun ecranProjets(): View {
        val c = colonne(16, 12)
        c.addView(texte("✏️ Mes vidéos en préparation", 20f, true))
        c.addView(pleineLargeur(bouton("✨ Nouvelle vidéo avec l'IA", "principal") { dialogueNouveau("", null) }))
        c.addView(pleineLargeur(bouton("＋ Projet vide") {
            val p = Projet.nouveau("Ma vidéo", "anime")
            p.persos.add(Perso("Zaki", "homme", "", "#F4A261", "rond"))
            p.persos.add(Perso("Lina", "femme", "", "#8AC926", "chat"))
            p.scenes.add(Scene("a sunny park with green hills, trees and flowers", "", mutableListOf(
                Replique("Zaki", "Lina ! Tu sais quoi ?"), Replique("Lina", "Non, raconte !"))))
            p.enregistrer(this)
            ouvrirEditeur(p)
        }))
        val projets = Projet.tous(this)
        if (projets.isEmpty()) c.addView(texte("Aucun projet pour l'instant.", couleur = Couleurs.DOUX))
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
        for (p in projets) {
            val k = carte()
            k.addView(texte(p.titre.ifBlank { "Sans titre" }, 16f, true))
            val etat = if (p.video != null) "🎬 vidéo prête" else "${p.scenes.count { it.image != null }}/${p.scenes.size} images"
            k.addView(texte("${nomStyle(p.style)} · ${p.scenes.size} scènes · $etat · ${fmt.format(Date(p.modifie))}", 13f, couleur = Couleurs.DOUX))
            k.addView(rangee(
                bouton("Ouvrir", "noir") { ouvrirEditeur(p) },
                bouton("Supprimer", "danger") {
                    AlertDialog.Builder(this).setMessage("Supprimer « ${p.titre} » ? (la vidéo déjà créée reste dans ta galerie)")
                        .setPositiveButton("Supprimer") { _, _ -> Projet.supprimer(this, p.id); afficher("creer") }
                        .setNegativeButton("Annuler", null).show()
                }))
            c.addView(k)
        }
        return page(c)
    }

    private fun nomStyle(s: String) = when (s) { "photo" -> "Photos"; "3d" -> "Illustrations 3D"; else -> "Dessin animé" }

    private val STYLES = listOf("anime", "3d", "photo")

    private fun ouvrirEditeur(p: Projet) {
        projet = p
        afficher("editeur")
    }

    // ------------------------------------------------------------------ ÉDITEUR

    private class ChampsScene(val prompt: EditText, val repliques: EditText)
    private class ChampsEditeur(val titre: EditText, val style: Spinner, val persos: EditText,
                                val scenes: List<ChampsScene>, val sources: EditText,
                                val ytTitre: EditText, val ytDescription: EditText)

    private fun ecranEditeur(): View {
        val p = projet ?: return ecranProjets()
        val c = colonne(16, 10)
        c.addView(rangee(bouton("← Projets") { retourProjets() }, texte("Modifier la vidéo", 18f, true)))
        val titre = champ("Titre (bandeau jaune)", p.titre)
        val style = liste(listOf("Dessin animé (personnages animés)", "Illustrations 3D (images fixes)", "Photos réelles"),
            STYLES.indexOf(p.style).coerceAtLeast(0))
        val persos = champ("Nom | homme/femme | #couleur | rond/grand/chat | description", FormatRepliques.persosVersTexte(p), 2)
        c.addView(texte("Titre", 13f, true, Couleurs.DOUX)); c.addView(pleineLargeur(titre))
        c.addView(texte("Style des images", 13f, true, Couleurs.DOUX)); c.addView(pleineLargeur(style))
        c.addView(texte("Personnages (un par ligne) : Nom | homme/femme | #couleur | forme (rond, grand, chat) | description en anglais (pour les illustrations 3D)", 13f, true, Couleurs.DOUX))
        c.addView(pleineLargeur(persos))

        val champsScenes = mutableListOf<ChampsScene>()
        p.scenes.forEachIndexed { i, s ->
            val k = carte()
            k.addView(rangee(texte("Scène ${i + 1}", 16f, true),
                bouton("↑") { deplacer(i, -1) }, bouton("↓") { deplacer(i, 1) }, bouton("✕", "danger") { supprimerScene(i) }))
            val img = ImageView(this).apply {
                adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP
                background = fondArrondi(Color.rgb(236, 232, 222), 10)
            }
            val f = s.image?.let { File(p.dossier(this), it) }
            if (f != null && f.exists()) {
                val o = BitmapFactory.Options().apply { inSampleSize = 4 }
                img.setImageBitmap(BitmapFactory.decodeFile(f.absolutePath, o))
                k.addView(img, LinearLayout.LayoutParams(dp(150), dp(266)))
            } else {
                k.addView(texte("Pas encore d'image", 13f, couleur = Couleurs.DOUX))
            }
            val prompt = champ(when (p.style) { "photo" -> "Mots-clés de la photo (en anglais)"; "anime" -> "Décor de la scène (en anglais, sans personnage)"; else -> "Description de l'image (en anglais)" },
                if (p.style == "photo") s.motsCles else s.prompt, 2)
            val reps = champ("Une réplique par ligne : « Nom: texte » (sans nom = narrateur)", FormatRepliques.versTexte(p, s), 3)
            k.addView(pleineLargeur(prompt))
            k.addView(texte("Répliques", 13f, true, Couleurs.DOUX))
            k.addView(pleineLargeur(reps))
            k.addView(bouton("🖼️ ${if (f != null && f.exists()) "Refaire l'image" else "Créer l'image"}") { creerImages(true, i) })
            c.addView(k)
            champsScenes.add(ChampsScene(prompt, reps))
        }
        c.addView(pleineLargeur(bouton("＋ Ajouter une scène") {
            enregistrerEditeur(false)
            p.scenes.add(Scene("", "", mutableListOf()))
            afficher("editeur")
        }))
        val sources = champ("Sources (une adresse par ligne)", p.sources.joinToString("\n"), 2)
        val ytTitre = champ("Titre YouTube", p.ytTitre)
        val ytDesc = champ("Description YouTube", p.ytDescription, 3)
        c.addView(texte("Sources", 13f, true, Couleurs.DOUX)); c.addView(pleineLargeur(sources))
        c.addView(texte("YouTube", 13f, true, Couleurs.DOUX)); c.addView(pleineLargeur(ytTitre)); c.addView(pleineLargeur(ytDesc))

        champsEditeur = ChampsEditeur(titre, style, persos, champsScenes, sources, ytTitre, ytDesc)
        c.addView(pleineLargeur(bouton("💾 Enregistrer", "noir") { enregistrerEditeur(true) }))
        c.addView(pleineLargeur(bouton("🖼️ Créer toutes les images manquantes") { creerImages(false) }))
        c.addView(pleineLargeur(bouton("🎬 Créer la vidéo", "principal") { creerVideo() }))
        if (p.video != null) c.addView(pleineLargeur(bouton("▶️ Voir la dernière vidéo") { voirVideo(p) }))
        return page(c)
    }

    private fun enregistrerEditeur(confirmer: Boolean) {
        val p = projet ?: return
        val ch = champsEditeur ?: return
        p.titre = ch.titre.text.toString().trim()
        val ancienStyle = p.style
        p.style = STYLES.getOrElse(ch.style.selectedItemPosition) { "anime" }
        p.persos.clear(); p.persos.addAll(FormatRepliques.persosDepuisTexte(ch.persos.text.toString()))
        ch.scenes.forEachIndexed { i, cs ->
            if (i >= p.scenes.size) return@forEachIndexed
            val s = p.scenes[i]
            val t = cs.prompt.text.toString().trim()
            if (ancienStyle == "photo") s.motsCles = t else s.prompt = t
            s.repliques.clear(); s.repliques.addAll(FormatRepliques.depuisTexte(p, cs.repliques.text.toString()))
        }
        p.sources.clear(); p.sources.addAll(ch.sources.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() })
        p.ytTitre = ch.ytTitre.text.toString().trim()
        p.ytDescription = ch.ytDescription.text.toString().trim()
        p.enregistrer(this)
        if (confirmer) info("Enregistré ✔")
        if (ancienStyle != p.style) afficher("editeur")
    }

    private fun deplacer(i: Int, sens: Int) {
        val p = projet ?: return
        enregistrerEditeur(false)
        val j = i + sens
        if (j !in p.scenes.indices) return
        val s = p.scenes.removeAt(i); p.scenes.add(j, s)
        p.enregistrer(this); afficher("editeur")
    }

    private fun supprimerScene(i: Int) {
        val p = projet ?: return
        AlertDialog.Builder(this).setMessage("Supprimer la scène ${i + 1} ?")
            .setPositiveButton("Supprimer") { _, _ ->
                enregistrerEditeur(false)
                if (i in p.scenes.indices) p.scenes.removeAt(i)
                p.enregistrer(this); afficher("editeur")
            }.setNegativeButton("Annuler", null).show()
    }

    /** Crée les images : une seule scène (forcer) ou toutes celles qui manquent. */
    private fun creerImages(forcer: Boolean, seule: Int? = null) {
        val p = projet ?: return
        enregistrerEditeur(false)
        val cibles = p.scenes.indices.filter { i ->
            if (seule != null) i == seule
            else forcer || p.scenes[i].image == null || !File(p.dossier(this), p.scenes[i].image!!).exists()
        }
        if (cibles.isEmpty()) { info("Toutes les images sont déjà prêtes."); return }
        enFond("Création des images", { suivi ->
            if (p.style == "3d" && reglages.pollinations.isBlank() && cibles.size > 1)
                suivi.texte("Sans clé Pollinations : environ 45 s par image…")
            cibles.forEachIndexed { k, i ->
                if (suivi.arrete) return@forEachIndexed
                suivi.texte("Image ${k + 1}/${cibles.size}…")
                suivi.avance(k.toFloat() / cibles.size)
                val s = p.scenes[i]
                val nom = "scene_${i}_${System.currentTimeMillis()}.jpg"
                val credit = Images.produire(reglages, p, s, File(p.dossier(this), nom)) { suivi.texte(it) }
                s.image?.let { File(p.dossier(this), it).delete() }
                s.image = nom; s.credit = credit
                p.enregistrer(this)
                if (p.style == "3d" && reglages.pollinations.isBlank() && k < cibles.size - 1) Thread.sleep(16_000)
            }
        }, { afficher("editeur"); info("Images prêtes ✔") })
    }

    private fun creerVideo() {
        val p = projet ?: return
        enregistrerEditeur(false)
        if (p.scenes.isEmpty() || p.scenes.all { it.repliques.isEmpty() }) { alerte("Vidéo vide", "Ajoute au moins une réplique."); return }
        val manquantes = p.scenes.count { it.image == null || !File(p.dossier(this), it.image!!).exists() }
        if (manquantes > 0) {
            AlertDialog.Builder(this).setTitle("Images manquantes")
                .setMessage("$manquantes scène(s) n'ont pas d'image. Les créer d'abord ?")
                .setPositiveButton("Créer les images") { _, _ -> creerImages(false) }
                .setNegativeButton("Continuer sans") { _, _ -> lancerRendu(p) }
                .show()
            return
        }
        lancerRendu(p)
    }

    private fun lancerRendu(p: Projet) {
        if (reglages.moteurVoix == "gemini" && reglages.gemini.isBlank()) {
            AlertDialog.Builder(this).setTitle("Voix du téléphone")
                .setMessage("Aucune clé Gemini : la vidéo utilisera la voix du téléphone, qui sonne robotique.\n\nPour des voix naturelles (gratuites), colle une clé Gemini dans Réglages → 🔊 Voix.")
                .setPositiveButton("Aller aux Réglages") { _, _ -> afficher("reglages") }
                .setNegativeButton("Continuer quand même") { _, _ -> rendre(p) }.show()
            return
        }
        rendre(p)
    }

    private fun rendre(p: Projet) {
        val rendu = Rendu(this, reglages, voix)
        enFond("Création de la vidéo", { suivi ->
            suivi.texte("Préparation… garde l'appli ouverte.")
            rendu.creer(p) { t, f -> suivi.texte(t); suivi.avance(f) }
        }, { uri ->
            p.video = uri.toString(); p.enregistrer(this)
            afficher("editeur")
            AlertDialog.Builder(this).setTitle("Vidéo prête 🎬")
                .setMessage("Enregistrée dans ta galerie (dossier Films/StudioVideo).\n\n${rendu.rapportVoix}")
                .setPositiveButton("▶️ Voir") { _, _ -> voirVideo(p) }
                .setNeutralButton("📤 Partager") { _, _ -> partagerVideo(p) }
                .setNegativeButton("Fermer", null).show()
        }, surArret = { rendu.annule = true })
    }

    // ------------------------------------------------------------------ VIDÉOS

    private fun ecranVideos(): View {
        val c = colonne(16, 12)
        c.addView(texte("📺 Mes vidéos", 20f, true))
        val avecVideo = Projet.tous(this).filter { it.video != null }
        if (avecVideo.isEmpty()) c.addView(texte("Aucune vidéo pour l'instant. Crée-en une dans l'onglet Créer.", couleur = Couleurs.DOUX))
        for (p in avecVideo) {
            val k = carte()
            k.addView(texte(p.ytTitre.ifBlank { p.titre }, 16f, true))
            k.addView(rangee(bouton("▶️ Voir", "noir") { voirVideo(p) }, bouton("📤 Partager") { partagerVideo(p) }))
            k.addView(rangee(bouton("📋 Copier titre + description") { copierDescription(p) }, bouton("✏️") { ouvrirEditeur(p) }))
            c.addView(k)
        }
        c.addView(texte("Pour publier : « Partager » → YouTube, puis colle la description copiée. Relis toujours une vidéo d'actu avant de la publier.", 13f, couleur = Couleurs.DOUX))
        return page(c)
    }

    private fun voirVideo(p: Projet) {
        val u = p.video ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(u), "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) { info("Aucune appli pour lire la vidéo, ou la vidéo a été supprimée.") }
    }

    private fun partagerVideo(p: Projet) {
        val u = p.video ?: return
        copierDescription(p)
        val i = Intent(Intent.ACTION_SEND).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse(u))
            .putExtra(Intent.EXTRA_TITLE, p.ytTitre)
            .putExtra(Intent.EXTRA_TEXT, p.descriptionComplete())
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Partager la vidéo"))
    }

    private fun copierDescription(p: Projet) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("YouTube", p.ytTitre + "\n\n" + p.descriptionComplete()))
        info("Titre et description copiés ✔")
    }

    private var lecteur: android.media.MediaPlayer? = null

    /** Fait écouter une voix Gemini (phrase d'essai dans la langue choisie). */
    private fun ecouterGemini(cle: String, nomVoix: String) {
        if (cle.isBlank()) { alerte("Clé Gemini", "Colle d'abord ta clé Gemini (gratuite sur aistudio.google.com)."); return }
        val phrase = when (reglages.langue) {
            "ar" -> "مرحبا! هذا هو صوتي لفيديوهاتك."
            "en" -> "Hi! This is my voice for your videos."
            else -> "Salut ! Voici ma voix pour tes vidéos. Abonne-toi !"
        }
        enFond("Écoute de $nomVoix", { suivi ->
            suivi.texte("Création de l'extrait…")
            val dossier = File(cacheDir, "voix_gemini").apply { mkdirs() }
            val parole = GeminiVoix.synthetiser(dossier, cle, phrase, nomVoix, reglages.styleVoix) { suivi.texte(it) }
            val f = File(cacheDir, "essai_voix.wav")
            Audio.ecrireWav(f, parole.pcm)
            f
        }, { f ->
            try {
                lecteur?.release()
                lecteur = android.media.MediaPlayer().apply { setDataSource(f.absolutePath); prepare(); start() }
            } catch (e: Exception) { info("Lecture impossible : ${e.message}") }
        })
    }

    // ------------------------------------------------------------------ RÉGLAGES

    private fun ecranReglages(): View {
        val c = colonne(16, 10)
        c.addView(texte("⚙️ Réglages", 20f, true))

        val k1 = carte()
        k1.addView(texte("Écriture des scripts : Groq (gratuit)", 16f, true))
        val groq = champ(if (reglages.groq.isBlank()) "Clé Groq (gsk_…)" else "Clé enregistrée ✔ (laisser vide pour la garder)", "", secret = true)
        k1.addView(pleineLargeur(groq))
        k1.addView(texte("Gratuite sur console.groq.com → API Keys → Create API Key.", 13f, couleur = Couleurs.DOUX).apply {
            setOnClickListener { ouvrirLien("https://console.groq.com/keys") }
        })
        c.addView(k1)

        val k2 = carte()
        k2.addView(texte("Images", 16f, true))
        val pollinations = champ(if (reglages.pollinations.isBlank()) "Clé Pollinations (optionnelle)" else "Clé Pollinations enregistrée ✔", "", secret = true)
        val pexels = champ(if (reglages.pexels.isBlank()) "Clé Pexels (optionnelle)" else "Clé Pexels enregistrée ✔", "", secret = true)
        k2.addView(texte("Images 3D : marche sans clé (environ 45 s par image). Une clé gratuite sur enter.pollinations.ai enlève l'attente.", 13f, couleur = Couleurs.DOUX))
        k2.addView(pleineLargeur(pollinations))
        k2.addView(texte("Photos : sans clé, Wikimedia Commons. Avec une clé gratuite Pexels (pexels.com/api), bien plus de choix.", 13f, couleur = Couleurs.DOUX))
        k2.addView(pleineLargeur(pexels))
        c.addView(k2)

        val kv = carte()
        kv.addView(texte("🔊 Voix", 16f, true))
        val moteurs = listOf("gemini" to "Voix Google Gemini (naturelles, gratuites)", "android" to "Voix du téléphone")
        val moteur = liste(moteurs.map { it.second }, moteurs.indexOfFirst { it.first == reglages.moteurVoix }.coerceAtLeast(0))
        val gemini = champ(if (reglages.gemini.isBlank()) "Clé Gemini (AIza…)" else "Clé Gemini enregistrée ✔", "", secret = true)
        if (reglages.gemini.isBlank()) kv.addView(texte("⚠️ Sans clé Gemini, c'est la voix du téléphone (robotique) qui est utilisée.", 14f, true, Couleurs.ROUGE))
        kv.addView(pleineLargeur(moteur))
        kv.addView(pleineLargeur(gemini))
        kv.addView(texte("Gratuite sur aistudio.google.com → Get API key. Avec l'offre gratuite, Google peut utiliser les textes pour améliorer ses services.", 13f, couleur = Couleurs.DOUX).apply {
            setOnClickListener { ouvrirLien("https://aistudio.google.com/apikey") }
        })
        val nomsG = GeminiVoix.VOIX.keys.toList()
        val libG = nomsG.map { GeminiVoix.libelle(it) }
        val choixG = listOf("Narrateur" to reglages.geminiNarrateur, "Personnages hommes" to reglages.geminiHomme,
            "Personnages femmes" to reglages.geminiFemme).map { (titre, actuelle) ->
            val sp = liste(libG, nomsG.indexOf(actuelle).coerceAtLeast(0))
            kv.addView(texte(titre, 13f, true, Couleurs.DOUX))
            kv.addView(rangee(sp, bouton("▶️") {
                val cle = gemini.text.toString().trim().ifEmpty { reglages.gemini }
                ecouterGemini(cle, nomsG[sp.selectedItemPosition])
            }))
            sp
        }
        val styleVoix = champ("Ton de la voix (ex. : énergique et chaleureux)", reglages.styleVoix)
        kv.addView(texte("Ton de la voix", 13f, true, Couleurs.DOUX))
        kv.addView(pleineLargeur(styleVoix))
        c.addView(kv)

        val ks = carte()
        ks.addView(texte("💬 Sous-titres", 16f, true))
        val modesST = listOf("phrase" to "Phrase entière, lisible (mot prononcé en jaune)", "mots" to "Gros mots, 3 par 3 (style TikTok)")
        val positionsST = listOf("bas" to "En bas", "milieu" to "Au milieu", "haut" to "En haut")
        val taillesST = listOf(0.044f to "Petits", 0.052f to "Moyens", 0.062f to "Grands")
        val modeST = liste(modesST.map { it.second }, modesST.indexOfFirst { it.first == reglages.sousTitres }.coerceAtLeast(0))
        val posST = liste(positionsST.map { it.second }, positionsST.indexOfFirst { it.first == reglages.positionST }.coerceAtLeast(0))
        val tailST = liste(taillesST.map { it.second }, taillesST.indexOfFirst { it.first == reglages.tailleST }.let { if (it < 0) 1 else it })
        ks.addView(pleineLargeur(modeST))
        ks.addView(rangee(texte("Position :"), posST))
        ks.addView(rangee(texte("Taille :"), tailST))
        ks.addView(texte("Sur YouTube Shorts, le titre et le nom de la chaîne s'affichent en bas de l'écran : si tes sous-titres sont cachés, choisis « Au milieu ».", 13f, couleur = Couleurs.DOUX))
        c.addView(ks)

        val k3 = carte()
        k3.addView(texte("Langue (et voix du téléphone)", 16f, true))
        val langue = liste(LANGUES.map { it.second }, LANGUES.indexOfFirst { it.first == reglages.langue }.coerceAtLeast(0))
        val pays = liste(PAYS.map { it.second }, PAYS.indexOfFirst { it.first == reglages.pays }.coerceAtLeast(0))
        val vitesses = listOf(0.9f, 1.0f, 1.05f, 1.15f, 1.25f)
        val vitesse = liste(vitesses.map { "× $it" }, vitesses.indexOf(reglages.vitesse).coerceAtLeast(2))
        k3.addView(rangee(texte("Langue :"), langue))
        k3.addView(rangee(texte("Pays des actus :"), pays))
        k3.addView(rangee(texte("Vitesse :"), vitesse))
        val chargement = texte("Chargement des voix du téléphone…", 13f, couleur = Couleurs.DOUX)
        k3.addView(chargement)
        val zoneVoix = colonne(0, 6)
        k3.addView(zoneVoix)
        k3.addView(texte("Plus de voix : Paramètres du téléphone → Synthèse vocale → Speech Services by Google → installer les données vocales.", 13f, couleur = Couleurs.DOUX))
        c.addView(k3)

        val choixVoix = arrayOfNulls<Spinner>(3)
        var nomsVoix: List<String> = emptyList()
        Thread {
            val trouvees = voix.voixDisponibles(reglages.langue).map { it.name }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                nomsVoix = listOf("") + trouvees
                chargement.text = if (trouvees.isEmpty()) "Aucune voix trouvée pour cette langue : la voix par défaut sera utilisée." else "${trouvees.size} voix disponibles."
                val libelles = listOf("Voix par défaut") + trouvees
                listOf("Narrateur" to reglages.voixNarrateur, "Personnages hommes" to reglages.voixHomme,
                    "Personnages femmes" to reglages.voixFemme).forEachIndexed { i, (nom, actuelle) ->
                    val sp = liste(libelles, nomsVoix.indexOf(actuelle).coerceAtLeast(0))
                    choixVoix[i] = sp
                    zoneVoix.addView(texte(nom, 13f, true, Couleurs.DOUX))
                    zoneVoix.addView(rangee(sp, bouton("🔊") {
                        val n = nomsVoix.getOrElse(sp.selectedItemPosition) { "" }
                        val h = when (i) { 1 -> if (n.isBlank()) 0.85f else 0.95f; 2 -> if (n.isBlank()) 1.25f else 1.1f; else -> 1f }
                        voix.direAVoixHaute("Bonjour, voici ma voix pour tes vidéos.", n, h, vitesses[vitesse.selectedItemPosition], reglages.langue)
                    }))
                }
            }
        }.start()

        c.addView(pleineLargeur(bouton("💾 Enregistrer les réglages", "principal") {
            groq.text.toString().trim().takeIf { it.isNotEmpty() }?.let { reglages.groq = it }
            gemini.text.toString().trim().takeIf { it.isNotEmpty() }?.let { reglages.gemini = if (it == "-") "" else it }
            reglages.moteurVoix = moteurs[moteur.selectedItemPosition].first
            reglages.geminiNarrateur = nomsG[choixG[0].selectedItemPosition]
            reglages.geminiHomme = nomsG[choixG[1].selectedItemPosition]
            reglages.geminiFemme = nomsG[choixG[2].selectedItemPosition]
            reglages.styleVoix = styleVoix.text.toString()
            reglages.sousTitres = modesST[modeST.selectedItemPosition].first
            reglages.positionST = positionsST[posST.selectedItemPosition].first
            reglages.tailleST = taillesST[tailST.selectedItemPosition].first
            pollinations.text.toString().trim().takeIf { it.isNotEmpty() }?.let { reglages.pollinations = if (it == "-") "" else it }
            pexels.text.toString().trim().takeIf { it.isNotEmpty() }?.let { reglages.pexels = if (it == "-") "" else it }
            val ancienneLangue = reglages.langue
            reglages.langue = LANGUES[langue.selectedItemPosition].first
            reglages.pays = PAYS[pays.selectedItemPosition].first
            reglages.vitesse = vitesses[vitesse.selectedItemPosition]
            if (ancienneLangue == reglages.langue && nomsVoix.isNotEmpty()) {
                choixVoix[0]?.let { reglages.voixNarrateur = nomsVoix.getOrElse(it.selectedItemPosition) { "" } }
                choixVoix[1]?.let { reglages.voixHomme = nomsVoix.getOrElse(it.selectedItemPosition) { "" } }
                choixVoix[2]?.let { reglages.voixFemme = nomsVoix.getOrElse(it.selectedItemPosition) { "" } }
            } else if (ancienneLangue != reglages.langue) {
                reglages.voixNarrateur = ""; reglages.voixHomme = ""; reglages.voixFemme = ""
            }
            info("Réglages enregistrés ✔")
            afficher("reglages")
        }))
        c.addView(texte("Pour effacer une clé optionnelle, écris « - » dans son champ puis enregistre.", 12f, couleur = Couleurs.DOUX).apply { gravity = Gravity.CENTER })
        return page(c)
    }
}
