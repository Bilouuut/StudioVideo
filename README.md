# Studio Vidéo (Android)

Une appli Android qui crée des **YouTube Shorts** (vidéo verticale 1080×1920) à partir d'un sujet, sans ordinateur :
actualités → script écrit par l'IA → images (dessin animé 3D ou photos réelles) → voix → sous-titres karaoké → MP4.

## Récupérer l'APK
GitHub compile l'appli automatiquement à chaque modification (onglet **Actions**).
L'APK se télécharge dans **Releases → Studio Vidéo (dernière version) → StudioVideo.apk**.
Sur le téléphone, ouvre le fichier et autorise « Installer des applis inconnues » pour ton navigateur.
Chaque nouvelle version s'installe par-dessus l'ancienne, sans perdre tes projets.

## Première utilisation
1. **Réglages** : colle ta clé **Groq** (gratuite sur console.groq.com → API Keys), puis choisis la langue et les voix.
2. **Actus** : cherche « Intelligence artificielle, Astuces IA… » → **🎬 Faire une vidéo**.
   Ou **Créer** → **✨ Nouvelle vidéo avec l'IA** pour un sujet libre.
3. Relis le script, puis **🖼️ Créer les images** et **🎬 Créer la vidéo**.
4. La vidéo est enregistrée dans la galerie (**Films/StudioVideo**).
   **Vidéos** → **📤 Partager** → YouTube ; le titre et la description (avec sources et crédits) sont copiés automatiquement.

## Les styles
- **Dessin animé (par défaut)** : les personnages sont dessinés et animés par l'appli sur un décor 3D créé par IA.
  Ils arrivent en sautant, clignent des yeux, regardent celui qui parle, et leur bouche suit la voix.
  Forme (rond, grand, chat) et couleur réglables pour chaque personnage.
- **Illustrations 3D (images fixes)** : chaque scène est une illustration 3D créée par IA (Pollinations, gratuit).
  Les personnages ont une description en anglais pour rester les mêmes d'une image à l'autre, et chacun a sa voix.
  Sans clé Pollinations : environ 45 s par image. Une clé gratuite (enter.pollinations.ai) enlève l'attente.
- **Photos réelles** : photos libres de Pexels (clé gratuite, recommandée) ou de Wikimedia Commons (sans clé).
  Jamais les photos des articles de presse : elles appartiennent aux journaux.

## Voix
- **Voix Google Gemini (recommandées, gratuites)** : une trentaine de voix naturelles (hommes et femmes), en français,
  arabe, anglais… Clé gratuite sur aistudio.google.com → Get API key, à coller dans Réglages.
  Chaque voix s'écoute avec ▶️ avant de la choisir. Le « ton » (ex. « énergique et chaleureux ») règle la diction.
  Avec l'offre gratuite, Google peut utiliser les textes pour améliorer ses services.
- **Voix du téléphone** : sans clé. Pour de meilleures voix : Paramètres → Synthèse vocale → Speech Services by Google.

## Bon à savoir
- La vidéo est dessinée en temps réel (une vidéo de 45 s prend environ 45 s) : c'est ce qui garde
  les sous-titres et les bouches parfaitement synchronisés avec le son.
- Garde l'appli ouverte pendant la création de la vidéo (l'écran reste allumé tout seul).
- Pour une actu, l'IA vérifie les faits sur le web et cite ses sources. Relis quand même avant de publier.
- Les clés sont enregistrées uniquement sur ton téléphone, jamais dans ce dépôt public.
