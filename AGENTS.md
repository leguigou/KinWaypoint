# AGENTS.md — consignes pour les assistants de code

Ce fichier guide tout agent (Claude Code, Codex, Copilot…) qui travaille sur
KinWaypoint. Présentation du projet pour les humains : [README.md](README.md).

## Règle de maintenance : README.md et AGENTS.md à jour

**À chaque modification qui change le comportement, l'installation, la
configuration ou l'organisation du projet, mettre à jour dans le même commit :**

- `README.md` : fonctionnalités, installation, variables, feuille de route
  (cocher ce qui est fait, ajouter ce qui est prévu) ;
- `AGENTS.md` (ce fichier) : structure, commandes, conventions, pièges ;
- et, si concerné : `android/README.md`, `docs/*.md`.

Une modification purement interne (refactorisation sans effet visible) ne
demande pas de mise à jour. En cas de doute, mettre à jour.

## Langue et ton

- Tout en **français** : réponses à l'utilisateur, messages de commit, textes de
  l'application, commentaires, documentation.
- Utilisateurs non informaticiens : expliquer simplement, sans jargon non expliqué.
- Signaler les risques (sécurité, vie privée, juridique) plutôt que valider pour
  faire plaisir. Ne jamais présenter comme testé ce qui ne l'a pas été sur un
  vrai téléphone.

## Structure du dépôt

| Chemin | Contenu |
|---|---|
| `android/app/src/main/java/fr/kinwaypoint/app/` | Application Kotlin / Compose (un seul APK, modes Parent et Enfant) |
| `…/service/` | Suivi (`TrackingService`), écoute en direct, sonnerie, redémarrage |
| `…/net/` | API Traccar, envoi OsmAnd, relais audio, configuration à distance |
| `…/ui/` | Écrans Compose (carte `MapBase.kt`/`MapScreen.kt`, historique, lieux, réglages…) |
| `…/motion/` | Vitesse, activité, podomètre, heure d'arrivée |
| `android/app/src/test/` | Tests unitaires JVM (lancés par la CI) |
| `docker-compose.yml` | Traccar 6.17 + TimescaleDB + relais audio (déployé par Dokploy) |
| `server/traccar/templates/fr/` | Textes des notifications (Velocity), montés dans Traccar |
| `server/config-api/` | Dépôt d'APK, `server.json`, codes de configuration et d'invitation (Python, sans dépendance) |
| `server/audio-relay/` | Relais WebSocket de l'écoute en direct (Python, `websockets`) |
| `.github/workflows/android.yml` | Tests, compilation, signature, publication |
| `docs/` | Documentation détaillée |

## Compiler, tester, livrer

- **La compilation Android se fait sur GitHub Actions** (le SDK ne fournit
  `aapt2` qu'en x86-64). Pousser sur la branche de travail lance tests + APK.
  Vérifier le résultat du build (et lire le journal en cas d'échec) avant
  d'annoncer qu'une version est prête.
- En local, depuis `android/` : `./gradlew testReleaseUnitTest assembleRelease`,
  avec `KW_FAMILY_HUB` défini (variable d'environnement ou `kwFamilyHub` dans
  `~/.gradle/gradle.properties`).
- **Chaque livraison incrémente `versionCode` et `versionName`** dans
  `android/app/build.gradle.kts` : le dépôt d'APK et les téléphones ne proposent
  que le plus grand `versionCode`.
- Python serveur : vérifier au minimum la syntaxe (`python3 -c "import ast; …"`)
  et, quand c'est possible, lancer le service localement et l'interroger.
- Modèles Traccar (Velocity) et calendriers (iCalendar) : les valider avec les
  mêmes bibliothèques que Traccar 6.17 (Velocity 2.4.1, ical4j 4.4.0), comme
  pour `PlaceScheduleTest`.

## Secrets et données personnelles

- **Jamais dans le dépôt** : mots de passe, jetons, clé de signature, adresse
  réelle du serveur familial, noms réels. Utiliser `<domaine>`, `exemple.fr`,
  des prénoms d'exemple.
- L'adresse du serveur familial arrive à la compilation : `BuildConfig.FAMILY_HUB`
  (secret GitHub `KW_FAMILY_HUB`). Le serveur `config-api` déduit ses adresses
  des requêtes ou de `KW_APK_BASE_URL` / `KW_BASE_URL`.
- Secrets GitHub : `KW_KEYSTORE_BASE64`, `KW_KEYSTORE_PASSWORD`, `KW_KEY_ALIAS`,
  `KW_KEY_PASSWORD`, `KW_FAMILY_HUB`, `KW_HUB_TOKEN`. Ne jamais afficher leur
  valeur dans un journal de CI.
- L'identifiant d'appareil Traccar est le secret d'envoi des positions : ne
  jamais l'écrire dans un journal ni une capture.
- Écoute en direct : toujours visible côté enfant, jamais d'enregistrement.
  Ne pas proposer d'écoute ou de suivi cachés. La constante
  `ListenService.ALERT_CHILD_ON_START` règle seulement l'alerte PROACTIVE
  (écran plein qui s'ouvre) ; la notification permanente, le point vert et le
  bandeau dans l'appli restent affichés quelle que soit sa valeur. Ne jamais
  ajouter de réglage qui masquerait TOUT indicateur.

## Conventions de code

- Kotlin + Jetpack Compose, Material 3. Textes d'interface en français, écriture
  neutre quand c'est possible (« vient d'arriver » plutôt que « est arrivée »).
- Commentaires en français, qui expliquent le *pourquoi*.
- Carte MapLibre : toute opération sur le `Style` passe par `Style.safely { }` ;
  ne cadrer qu'avec `frameAll` (gère un seul point et la carte pas encore mesurée).
- Opérations réseau hors du thread principal (`Dispatchers.IO`), erreurs
  rattrapées (`runCatching`) : une erreur réseau ne doit jamais fermer l'appli.
- Les traces GPS affichées ou mesurées passent par `cleanTrace` (bruit GPS à
  l'arrêt) ; distances par mode via `travelSplit` (à pied / en voiture).
- Ordre des membres : attribut `kwOrder` des appareils, appliqué une seule fois
  dans `TraccarApi.members()` (puis ordre alphabétique) ; les écrans ne retrient
  pas la liste.
- Écrans défilants : marge basse d'au moins 40 dp (`contentPadding` ou
  `padding(bottom = …)`) ; un écran hors `Scaffold` ajoute
  `navigationBarsPadding()` (appli en plein écran, `targetSdk` 35), sinon les
  derniers boutons passent sous la barre de navigation.
- Lieu affiché d'une personne : toujours via `placeFor` (Wi-Fi du lieu d'abord,
  puis position).
- Couleurs porteuses de sens (cartes membres, pastilles) : vert = normal, orange
  = approximatif / batterie faible, rouge = ancien / SOS / batterie critique,
  gris = hors ligne ou neutre ; la couleur du membre est réservée à l'avatar, à
  l'objectif de pas et à l'action principale. « Ajouter un enfant » n'existe que
  dans Paramètres → Famille.
- Téléphone enfant : jamais de champ technique (adresse, identifiant, jeton)
  à l'écran. La liaison passe par `ChildLinkScreen` (QR ou code, via
  `resolveConfigCode`), qui active le suivi puis enchaîne les autorisations.
  Le QR affiché côté parent ne montre ni serveur ni identifiant en clair.
- Fiches de la carte (`EntryCard`) : structure fixe, une information absente
  s'affiche « — » au lieu de faire disparaître sa ligne ; pas de pastilles ni de
  date complète, pas de podomètre. Un seul tracé dessiné : celui de la fiche
  affichée.
- Check-up (`Checkup.kt`) : `CheckItem` (bon / à corriger / facultatif, bouton
  « Corriger »), affiché par `CheckupRow` + `CheckupDialog` en tête des
  réglages enfant et parent. Toute nouvelle autorisation ou condition de bon
  fonctionnement s'y ajoute (et dans `permissionSteps` pour la liaison).
  Ne pas confondre l'autorisation de localisation (`fineLocation`) et
  l'interrupteur général du téléphone (`locationEnabled`,
  `LocationManagerCompat.isLocationEnabled`, suivi en direct par
  `PROVIDERS_CHANGED_ACTION`) : les deux sont vérifiés.
- QR code : `QrScanActivity` (portrait, cadre central = seule zone lue,
  `framingRectSize`), appelée par `PlatformActions.scanQr`. Ne pas revenir à
  l'écran zxing par défaut (paysage).
- Accueil parent : décor dans `HomeDecor.kt` (`HomeBackdrop`, `RoundIconButton`,
  `TitleUnderline`, `MapHeroCard`, `WeeklyCard`, `MembersHeader`) ; couleurs
  tirées du thème pour rester lisible en mode sombre.
- Tracés sur la carte : bouton bascule `Timeline` (`RoundIconButton(active = …)`,
  rempli quand actif), préférence `traces` du fichier `map` ; coupé = aucun tracé.
- Historique : une personne à la fois (plus de « Tout le monde »), ouverte sur
  la fiche affichée de la carte (`onOpenHistory(id)`, « Moi » → `ownDeviceId`) ;
  arrivées / départs (`HistoryRow.Zone`, événements geofenceEnter/Exit) mêlés
  aux arrêts et trajets.
- Sens des tracés : calque `traces-arrows` (chevrons blancs `traceArrow()`
  posés le long de la ligne, `SYMBOL_PLACEMENT_LINE`) ; les points d'un tracé
  restent dans l'ordre chronologique, sinon les flèches s'inversent.
- Vue satellite : calque raster `SATELLITE_LAYER` (orthophotos IGN,
  Géoplateforme WMTS, sans clé) ajouté par `prepareLayers` sous le premier
  calque de texte du fond, masqué par défaut ; `KinMapState.satellite` /
  `toggleSatellite` (choix mémorisé). Hors de France, pas de photo.
- Courbe de batterie (`BatteryCurve`) : vert = charge, décharge en dégradé
  calé sur le niveau (`dischargeStops`, mêmes teintes que `batteryColor`) ;
  jamais la couleur du membre (un membre vert se confondait avec la charge).
- Erreurs à l'écran : toujours `friendlyError(throwable, "repli")` (Common.kt),
  jamais `it.message` brut (anglais, adresse du serveur). Détail technique dans
  `Log` seulement. `TrackingStatus.lastError` est déjà traduit.
- Couleurs : jetons d'`AppColors` (Theme.kt), déclinés clair / sombre :
  `warningStrong` (bouton plein orange à texte blanc), `warningGradient`,
  `okGradient`, `listen` (violet écoute / famille), `weeklySoft` /
  `weeklyIcon`. Pas de `Color(0xFF…)` en dur dans un écran (hors dessins).
  Texte orange sur fond clair : `0xFFE67700`, jamais l'ambre `F59F00`.
- Paramètres → Famille : une ligne par membre → fiche (`memberSheetFor`,
  `MemberSettingRow`) ; ne pas recréer une carte par réglage qui répète la
  liste des membres. Titres de section : `IconBadge` (pas d'emoji).
- Cibles tactiles ≥ 48 dp (ou 44 dp pour une croix dans un bandeau) ;
  éléments sans texte (pastilles de couleur, jours, chiffres de la carte) :
  `semantics { contentDescription … }` pour le lecteur d'écran.
- Boucles d'actualisation (tracés, carte des parents) : attendre
  `lifecycle.currentStateFlow` ≥ STARTED à chaque tour (rien en arrière-plan).
- Curseurs : toujours `KwSlider` (poignée ronde contourée, piste fine), jamais
  le `Slider` Material brut. Rangées de gélules (`FilterChip`) dans un
  `FlowRow` pour qu'elles passent à la ligne au lieu d'être écrasées.

## Pièges connus

1. **Traccar refuse les PUT partiels** : relire l'objet complet (appareil,
   utilisateur, lieu, calendrier), le modifier, le renvoyer.
2. **Paramètres réservés du protocole OsmAnd** (`id`, `lat`, `lon`, `wifi`,
   `cell`, `speed`, `batt`…) : ne pas les réutiliser pour des attributs maison
   (le nom du Wi-Fi s'envoie en `ssid`). Vitesse en **nœuds** côté Traccar.
3. **Langue et heure des notifications** : attributs `language=fr` et
   `timezone` du compte parent (posés par l'appli) ; sinon textes anglais et
   heure UTC.
4. **Proximité parent / enfant** : calculée par Traccar (appareils liés,
   attribut `proximityEnterDistance` sur l'enfant, règle `proximityEnter`).
5. **Horaires d'un lieu** : calendrier Traccar (`calendarId`), iCalendar avec
   `TZID` ; format couvert par `PlaceScheduleTest`.
6. **Android coupe le suivi**, pas le serveur : service au premier plan,
   localisation « toujours », exemption batterie, tests sur vrais téléphones.
   `TrackingWatchdog` (WorkManager) relance le service s'il est activé mais
   arrêté ; il ne relance jamais un suivi désactivé volontairement
   (`config.enabled`). Toujours passer `enabled = false` AVANT d'arrêter le
   service pour un arrêt voulu. « Forcer l'arrêt » annule tout jusqu'à la
   réouverture de l'appli : rien à faire côté code.
7. **Docker / Dokploy** : volumes avec `name:` fixe ; service base nommé
   `tracker-db` (l'alias `db` est déjà pris) ; heap Traccar réglé par
   `entrypoint` + `command`, pas `JAVA_OPTS`.
8. **`tc_positions.attributes` est un `varchar`** : `attributes::jsonb->>'…'`.
9. **Mode fantôme d'un parent** : retrait du compte lecteur des enfants
   (`setVisibleToChildren`) + `setGhost` (attribut `kwGhost` filtré par les
   applis des autres parents, accès retiré aux comptes parents non
   administrateurs, appareil détaché des lieux). Un administrateur Traccar voit
   tout côté serveur : on ne peut que le masquer dans l'appli. Toute nouvelle
   vue des membres doit partir de la liste déjà filtrée de l'accueil parent.
10. **Podomètre** : `TYPE_STEP_COUNTER` ne donne rien tant qu'on ne marche
    pas. La valeur du jour est relue dans les préférences (`stepsToday`) pour
    que chaque position parte avec ses pas ; côté parent, une position sans pas
    garde ceux de la précédente du même jour (`keepSteps`). À l'affichage,
    toujours `MemberPosition.stepsToday()` : une position d'hier compte 0 pas
    après minuit (téléphone resté muet depuis la veille).
11. **Autres parents** : comptes créés par l'appli d'un administrateur
    (`createParentAccount`), jamais administrateurs. Le partage de la famille
    (`shareFamilyWithParents` : appareils hors mode fantôme et lieux) tourne
    dans la synchro de l'accueil ; il ne fait rien depuis un compte non
    administrateur (liste des comptes refusée).
12. **Codes d'invitation** : même format que les codes de configuration
    (`RemoteConfig`), déposés par `POST /apk/invite` (jeton Traccar vérifié par
    le serveur) et rendus une fois par `POST /apk/invite/redeem`. Une invitation
    parent contient la clé de connexion (`parent.token`) du compte créé, jamais
    de mot de passe. Toute modification de ces routes se teste en local avec un
    faux Traccar (essais limités, usage unique, administrateur pour un parent).
13. **Commandes Traccar et Firebase** : dès qu'un appareil a un jeton
    `notificationTokens` et que `COMMAND_CLIENT_SERVICE_ACCOUNT` est défini,
    Traccar envoie TOUTES les commandes par Firebase avec leur seul type (sans
    `data`) et ne les met jamais en file. Les demandes avec contenu (sonner,
    écoute en direct, arrêt de la sonnerie) passent donc par des attributs de
    l'appareil (`kwRing`, `kwRingStop`, `kwListen`) que le téléphone lit au réveil Firebase et après chaque envoi
    (`RemoteActions`) ; la commande `custom` ne sert que de secours sans Firebase.
14. **Fréquence de suivi à distance** : attributs `kwIntNormal`, `kwIntMoving`,
    `kwIntStill` (secondes) de l'appareil, lus par `RemoteActions` et appliqués
    par `TrackingService.reload()`. Il faut un accès famille configuré sur le
    téléphone (jeton parent ou lecteur), sinon rien n'est lu.
15. **Wi-Fi** : `wifiOn` (activé ou non) et `ssid` (nom, seulement si la
    localisation est accordée et activée). `FixQueue` en version 5 (colonnes
    `wifi_on`, `eco`) : toute nouvelle colonne passe par une montée de version.
16. **Sonnerie** (`RingAlarm`) : forcer le son en « Ne pas déranger » exige
    l'autorisation `ACCESS_NOTIFICATION_POLICY` accordée à la main par
    l'utilisateur ; le mode sonnerie et le filtre sont rétablis à l'arrêt. Les
    touches de volume sont détectées par la diffusion
    `android.media.VOLUME_CHANGED_ACTION` (toute variation de volume après la
    première seconde arrête la sonnerie) et, en plus, par une `MediaSession`
    (qui ne reçoit pas les touches sur tous les téléphones). Pendant la
    sonnerie, le téléphone relit `kwRingStop` toutes les 3 s : l'arrêt à
    distance ne dépend pas du réveil Firebase, parfois retardé. Une demande
    `kwRing` antérieure au dernier arrêt n'est jamais rejouée.
17. **Membre désactivé** : attribut `kwHidden` de l'appareil (`setHidden`),
    filtré seulement à l'affichage, pour TOUT le monde : accueil parent
    (`shownMembers`, y compris le compteur « N sur N en ligne » de
    `MapHeroCard`), carte (`FamilyMapScreen` filtre `hidden`, y compris la
    carte des enfants et son message « personne d'autre »). Tout compteur de
    membres affiché part de la liste filtrée. Bilan, historique, lieux,
    bandeaux de proximité, notifications de la cloche (et sa pastille) et
    réglages par membre (fréquence, pas, couleurs, ordre) le masquent aussi.
    Exception voulue : « Moi » reste TOUJOURS affiché sur
    son propre téléphone (désactivé ou fantôme), pour se situer.
    Gardent la liste complète : le suivi, les réglages d'ensemble (économie,
    vitesse, SMS, partage), les lieux enregistrés (`savePlace`) et la carte
    « Membres affichés » (pour le réactiver). Un SOS (en cours ou dans la
    liste des notifications) n'est jamais masqué.
    **Sommeil** (`service/Sleep.kt`) : `RemoteActions` lit `kwHidden` de son
    propre appareil, passe en sommeil (`Sleep.set`) et arrête le service ;
    `TrackingService.start/ping/reload` ne font rien en sommeil, sauf `sos()`
    (`Sleep.wakeForSos` : éveillé 2 h). En sommeil, seul `TrackingWatchdog`
    relit l'état (`RemoteActions.check(force)`), plus le réveil Firebase envoyé
    par l'interrupteur (`locateNow`). Côté serveur, `syncAlertDevices` passe
    les règles `kwRule` (sauf SOS) en `always = false` + liens vers les seuls
    appareils affichés tant qu'un membre est désactivé (sinon « pas de
    nouvelles » partirait) ; depuis un administrateur, pour les règles de TOUS
    les parents (`?all=true`), liens vérifiés avant de passer `always` à faux,
    et relancé après chaque activation d'alerte. Check-up : en sommeil =
    normal, pas « à corriger ». En sommeil, pas de bouton « bien là » ni
    « Démarrer ». Nouvelle liaison ou changement de mode : `resetRemoteState()`
    (plus de sommeil ni d'accès expiré hérités).
    **Accès famille (jeton lecteur, 1 an)** : renouvelé 60 jours avant la fin
    par l'appli d'un parent administrateur et posé dans l'attribut `kwViewer`
    de chaque téléphone d'enfant (`shareViewerToken`), adopté par
    `RemoteActions`. Un refus 401 marque l'accès expiré (check-up enfant).
    `RemoteActions.check` est protégé par un `Mutex` ; `ownDevice` filtre par
    `uniqueId` côté serveur.
18. **SOS** : envoyé en `alarm=sos` (minuscules, comme `Position.ALARM_SOS`
    de Traccar et le modèle `alarm.vm`) ; en interne la file garde « SOS ».
    La règle de notification `AlertRule.SOS` est créée d'office par chaque
    appli parent à l'ouverture de l'accueil (les règles Traccar sont propres à
    chaque compte) ; elle n'a pas d'interrupteur.
19. **Appli ouverte** : la connexion en direct (`/api/socket`) ne transmet les
    événements que des règles qui ont le notificateur `web` (toujours le
    mettre). En plus, chaque notification Firebase reçue émet
    `PushService.alerts`, que l'accueil parent écoute pour s'actualiser aussitôt ;
    contrôle de secours chaque minute même connecté en direct.

20. **Fausses sorties de zone** : `TrackingService.guardCoarse` remplace une
    position grossière (précision > 100 m) par la dernière position précise
    (< 6 h) tant que la distance entre les deux reste dans la somme de leurs
    marges d'erreur ; la précision envoyée reste la vraie. Ne pas envoyer de
    position grossière brute aux règles de lieux (arrivée / départ).

21. **Cadence** : `TrackingService.currentIntervalMs` décide selon arrêt /
    voiture (`inVehicle`, vitesse > `VEHICLE_KMH`, 3 min de tolérance) /
    mesure après départ (`probeUntilElapsed`, 2 min) / marche (`boosting`) /
    branché (`pluggedIn`, `ACTION_POWER_CONNECTED`). Toute bascule appelle
    `registerLocation()` pour réappliquer l'intervalle. La cadence « en
    déplacement » des parents s'applique à la voiture.
    **Économie** (`eco`, jamais branché) : Wi-Fi d'une box (`onBoxWifi`,
    réseau Wi-Fi non facturé au volume, suivi par `networkCallback`) hors
    voiture, ou batterie ≤ `saverBelow` (attribut `kwSaverBelow` posé sur tous
    les appareils par `setSaverBelow`, lu par `RemoteActions`). Réseau seul
    (pas de GPS), intervalles ≥ 15 min, accéléromètre coupé, pas ignorés sur le
    Wi-Fi. L'état part avec chaque position (`eco`, colonne `eco` de la
    `FixQueue` v5) et s'affiche par une feuille verte. Couleurs de batterie :
    toujours `batteryColor()`. Le mode voiture n'est déclenché que par une
    mesure précise (≤ 50 m) : les positions réseau à l'arrêt « sautent » et
    donnaient une fausse voiture à la maison, qui coupait l'économie. Le Wi-Fi
    de box est aussi relu à la demande (`boxWifiNow`), et le niveau de batterie
    est mis à jour AVANT de décider de l'économie d'une position. Raison
    affichée côté téléphone (`TrackingStatus.ecoReason`) et état + règle dans
    la fenêtre batterie côté parent.

22. **SMS de secours** : chaque appli parent écrit son numéro (attribut
    `kwPhone` de son compte, `setOwnPhone`) dans l'attribut `kwSosPhones`
    (JSON `{"idCompte": "numéro"}`) de chaque appareil d'enfant
    (`shareSosPhone`, à chaque synchro de l'accueil). Le téléphone de l'enfant
    le lit via `RemoteActions` et le garde (`SosSms.remember`) pour envoyer le
    SMS sans Internet au moment du SOS (`SosSms.send`, autorisation
    `SEND_SMS`). Seulement pour le SOS, jamais pour « bien arrivé ».

23. **Dernier déverrouillage** : `ACTION_USER_PRESENT` (récepteur déclaré
    dans `TrackingService`, pas dans le manifeste), heure gardée dans les
    préférences `unlock`, envoyée au moment de l'envoi (paramètre `unlock`,
    secondes) — pas de colonne dans la `FixQueue`. Affiché côté parent
    (`MemberPosition.unlockAt`) ; l'accueil de l'enfant dit ce qui est
    partagé (transparence, jamais de suivi caché).

25. **Serveur config-api** : pas de code par défaut pour le dépôt d'APK
    (`KW_APK_CODE` vide = page fermée, 503 ; `latest.json` / APK restent
    publics), verrou `LOGIN_TRIES` de 10 essais par IP / 15 min (IP réelle =
    dernière entrée de `X-Forwarded-For`, `Handler.client_ip`), état des
    variables au démarrage (`preflight`, jamais leur valeur), cookie signé
    avec `KW_ADMIN_TOKEN` ou une clé aléatoire (jamais vide), `Content-Length`
    borné, purge horaire (`janitor`) : le contenu des codes de configuration
    (dont l'identifiant d'appareil) est effacé après usage ou expiration.
26. **Relais audio** : deux secrets (auditeur gardé par le parent, `pub` seul
    dans `kwListen`), `MAX_SUBS = 1`, 3 salles par IP, `kwListen` effacé en
    fin d'écoute (`clearListen`). Tester en local avec `websockets` comme dans
    la session de durcissement (espion refusé 4403, 2e auditeur 4429).

24. **File d'envoi** : une position n'est écartée qu'après 10 refus 4xx du
    serveur (`RejectedException`, hors 408/429) ; une panne (5xx, proxy,
    coupure) n'écarte jamais rien, et une ligne avec `alarm` (SOS, bien
    arrivé) n'est JAMAIS supprimée.

27. **Synchro de l'accueil parent** (liens comptes / appareils / lieux) :
    relancée seulement si sa signature change (membres, mode fantôme, lieux,
    proximité, compte) ou après 6 h (préférences `home_sync`). Toujours
    « lire puis n'envoyer que ce qui manque » : `linkedIds` (GET
    `api/devices|geofences|notifications?userId=|deviceId=`), `permission`,
    `devicesById` (un seul GET d'appareils, objets modifiés EN PLACE avant
    chaque PUT complet pour ne pas s'écraser entre réglages), `syncPlaceLinks`.
    Si une lecture échoue (compte non administrateur…), on envoie tout comme
    avant : un lien déjà présent est sans effet. Ne jamais remettre un envoi
    systématique par appareil × lieu × parent à chaque ouverture. La
    signature commence par un numéro de version (`"synchro-2"`) : l'augmenter
    quand la synchro fait une chose nouvelle, pour qu'elle reparte aussitôt.
    **Ses propres arrivées / départs** : `excludeSelfFromPlaceAlerts` passe les
    règles `geofenceEnter` / `geofenceExit` DE CE COMPTE (même créées à la main
    sur le serveur) en `always = false`, liées à tous les autres membres sauf
    son propre téléphone ; les autres parents gardent les leurs. La cloche
    masque aussi ses propres arrivées / départs (`isOwnPlaceEvent`).

28. **Notifications sur le téléphone d'un enfant : le strict minimum.**
    Autorisées : la notification permanente du suivi (obligatoire, canal
    `tracking_quiet` en IMPORTANCE_MIN — l'importance d'un canal existant ne
    change plus, d'où un nouvel identifiant —, texte stable, redessinée
    seulement si le texte change ; balayée, elle ne revient pas : drapeau
    `dismissed`, réveils PING/RELOAD/CHECKIN sans `startForeground`, sauf SOS),
    la mise à jour disponible, la sonnerie à distance (le temps de l'arrêter)
    et l'écoute en direct (transparence, jamais masquée). Les alertes de la
    famille (SOS, lieux, batterie…) sont réservées au mode parent : le jeton
    Firebase n'est déclaré qu'en mode parent (`MainActivity`) et `PushService`
    n'affiche rien hors mode parent. Ne pas ajouter d'autre notification côté
    enfant (rappel, conseil, statut…) : l'afficher dans l'appli à la place.

29. **Plages horaires de suivi** (`net/TrackingSchedule.kt`, testées par
    `TrackingScheduleTest`) : attribut `kwSchedule` de l'appareil (JSON
    `[{mode: pause|eco, days: [1..7], from, to}]`, minutes, fin ≤ début = passe
    minuit), posé par `setSchedule` depuis la fiche du membre (`ScheduleSheet`,
    suggestions Nuit / École, « appliquer aux autres enfants »), lu par
    `RemoteActions` (`TrackingConfig.schedule`). Dans `TrackingService` :
    PAUSE = aucune demande de position, capteur de mouvement coupé, positions
    et mouvements ignorés, un signe de vie toutes les 45 min avec la DERNIÈRE
    position connue (aucune mesure) pour éviter « pas de nouvelles » ; ECO =
    économie forcée (`ecoSchedule`, raison « schedule »). ACTIVE « Vigilance »
    (ex. midi 12 h - 14 h) = pas de veille dans un lieu (`maybePark` refuse,
    `unpark` au début), cadence plafonnée à 1 min à pied / 5 min à l'arrêt
    (`currentIntervalMs` autour de `baseIntervalMs`). Priorité : pause >
    vigilance > économie.
    Dérogations : actualisation / « bien là » 2 min, SOS 2 h
    (`overridePause`). Vérification chaque minute (`startScheduleWatch`) et
    alarme « même en veille » à la borne suivante (`scheduleBoundaryAlarm`,
    ACTION_RELOAD). Côté parent : « En pause · reprise à 07:00 » au lieu de
    « Hors ligne » (`Member.pausedUntil`) ; côté enfant : bandeau « Pause
    programmée » (transparence).

30. **État du téléphone remonté aux parents** : chaque envoi porte `appv`
    (versionName), `appc` (versionCode) et `health` (« ok » ou codes joints par
    « + » : `bg` position pas en « Toujours », `bat` optimisation batterie,
    `notif` notifications coupées, `loc` localisation éteinte), calculés AU
    MOMENT DE L'ENVOI (`phoneHealth()`, pas de colonne `FixQueue`). Côté
    parent : `MemberPosition.health` / `appCode`, bandeau `PhoneHealthRow` sur
    la carte du membre (détail + marche à suivre). Tout nouveau réglage
    indispensable côté enfant s'ajoute aussi ici.
    **Localisation éteinte** (interrupteur Android : plus AUCUNE position, Google
    compris) : `locationOffBeat` (boucle de `startScheduleWatch`, hors pause)
    envoie toutes les 15 min la dernière position connue (mémoire, Android, ou
    préférences `last_fix`) horodatée maintenant avec son âge réel (`fixAge`),
    pour que batterie, pas et `health` « loc » arrivent. Côté parent, l'âge
    affiché d'une position passe TOUJOURS par `MemberPosition.measuredAt`
    (heure de la mesure), jamais `fixTime` (heure d'envoi : sert aux pas).
31. **Ouverture instantanée** : `HomeCache` (fichiers privés `home_cache/<compte>`)
    garde les réponses brutes `membersRaw` / `placesRaw` ; l'accueil les
    affiche avant la réponse du serveur, avec leur heure (« Actualisé à »).
32. **Envois groupés** (`flushSoon`) : hors alerte ou position demandée, au plus
    un envoi par minute (`BATCH_MS`) ; un SOS, « bien là », la batterie faible et
    une actualisation demandée partent tout de suite.

33. **Localisation de Google** (`service/PlayLocation.kt`, dépendance
    `play-services-location`) — toujours avec repli si Play Services manque :
    - **Position fusionnée** (`registerFused`) : précise à la cadence du moment
      en déplacement (+ légère chaque minute pour repérer la voiture), légère
      (`BALANCED`) à l'arrêt et en économie. Échec → `useFused = false` et
      retour définitif au GPS + réseau (`LocationManager`).
    - **Veille dans un lieu connu** (`maybePark` à l'entrée en mode arrêt) :
      Wi-Fi du lieu ou position bien dedans → géorepérage de SORTIE (rayon
      max(rayon, 100 m) + 50 m, `PlaceExitReceiver` → `leftPlace`) et plus
      aucune mesure ; pas, capteur de mouvement et marche ignorés. Contrôle
      léger toutes les 30 min (`checkParked`, position réseau : hors du lieu →
      réveil, sinon signe de vie avec la position d'arrêt). Réveil aussi par :
      voiture reconnue, Wi-Fi du lieu perdu, actualisation demandée, « bien
      là », SOS. Lieux gardés sur le téléphone par `RemoteActions` (6 h,
      `PlayLocation.savePlaces`). Exige la position « Toujours ».
    - **Activité** (`ActivityReceiver` → `onActivity`, autorisation « Activité
      physique ») : voiture → `vehicleActivity` ; marche / course / vélo →
      départ ; immobile → mode arrêt. Active, elle remplace l'accéléromètre
      (`watchPhoneMotion` ne l'allume plus).
    PendingIntent MUTABLES (Android 12+), récepteurs non exportés. À valider
    sur de vrais téléphones (délais de sortie de zone variables : souvent
    1 à 3 min, parfois plus).

34. **Journal du téléphone** (`service/DiagLog.kt`, `ui/JournalScreen.kt`) :
    300 derniers événements du suivi, fichier privé, JAMAIS envoyé, lisible
    derrière le PIN (réglages enfant et parent). `TrackingService.note()` et
    `RemoteActions.note()` écrivent à la fois dans le journal Android et ici.
    Jamais de coordonnées, d'identifiant ni de jeton dans une note.
35. **SOS vu / relance** (`service/SosAck.kt`) : « Voir » ou « J'ai vu » sur un
    SOS côté parent → `ackSos` pose `kwSosAck` ({at, by}) sur l'appareil de
    l'enfant + réveil ; l'enfant l'affiche (« Papa a vu ton alerte »). Sans
    accusé 5 puis 10 min après le SOS (`startSosEscalation`) : SMS « RAPPEL »
    et nouvelle alerte SOS au serveur. Seul un SOS met à jour
    `sosDeliveredAt` (pas « bien là » ni la batterie faible).
36. **« Bien là » en attente** : `checkInPending` / `checkInDeliveredAt`
    (TrackingStatus), sans position connue il part avec la première mesure
    (`checkInWaitingForFix`) ; affiché sous le bouton côté enfant.
37. **Cartes hors ligne** (`ui/OfflineMaps.kt`) : région MapLibre par lieu
    (~3 km, zooms 12 à 16, style OpenFreeMap `STYLE_URL`), métadonnées
    `{"kw":1,"key":"id:lat:lon"}`, supprimée si le lieu disparaît ou bouge.
    Appel sur le fil principal (accueil parent quand les lieux changent ;
    accueil enfant avec les lieux gardés par `PlayLocation`). Pas d'IGN hors
    ligne. Ne jamais télécharger en masse depuis tile.openstreetmap.org
    (interdit par sa politique d'usage).
    Le bandeau « téléphone mal réglé » signale aussi `act` (« Activité
    physique » refusée).

## Git

- Travailler sur la branche indiquée par la session ; ne jamais réécrire
  l'historique partagé ni forcer un push.
- Messages de commit en français : un titre court (avec la version si
  l'APK change), puis le pourquoi.
- Avant de résoudre un conflit, lire ce qui a été modifié sur `main` et le
  conserver ; vérifier qu'aucun marqueur `<<<<<<<` ne reste avant de valider.
