package com.nova.navigation

/** Help texts in English, Arabic and French. Steps are in words so they stay valid if a website changes its layout. */
object Guides {
    val langs = listOf("en" to "English", "ar" to "العربية", "fr" to "Français")

    class T(val en: String, val ar: String, val fr: String) {
        fun get(l: String) = when (l) { "ar" -> ar; "fr" -> fr; else -> en }
    }

    class Guide(
        val id: String,
        val title: T,
        val url: String,          // page to open for creating the account or key
        val urlLabel: T,
        val steps: List<T>,
        val note: T
    )

    const val LATER_NOTE_EN = "Available in stage 5 of Nova Navigation."

    val overview = Guide(
        "overview",
        T("How it all works", "كيف يعمل كل شيء", "Comment tout fonctionne"),
        "", T("", "", ""),
        listOf(
            T("Nova Navigation does not own maps. It borrows them from a map provider (Mapbox, TomTom, Google or OpenStreetMap).",
              "تطبيق Nova Navigation لا يملك الخرائط. إنه يستعيرها من مزوّد خرائط (Mapbox أو TomTom أو Google أو OpenStreetMap).",
              "Nova Navigation ne possède pas de cartes. Il les emprunte à un fournisseur (Mapbox, TomTom, Google ou OpenStreetMap)."),
            T("A key (also called a token) is a long password-like code that tells the provider the request comes from your account. Each person uses their own free account and key.",
              "المفتاح (ويسمى أيضاً token) هو رمز طويل يشبه كلمة المرور يخبر المزوّد أن الطلب من حسابك. كل شخص يستخدم حسابه ومفتاحه المجاني.",
              "Une clé (ou token) est un long code, comme un mot de passe, qui indique au fournisseur que la demande vient de votre compte. Chacun utilise son propre compte gratuit et sa propre clé."),
            T("Steps for every provider: 1) create a free account, 2) open the keys page, 3) copy the key, 4) paste it in Settings, 5) tap Test key. It saves by itself.",
              "الخطوات لكل مزوّد: 1) أنشئ حساباً مجانياً، 2) افتح صفحة المفاتيح، 3) انسخ المفتاح، 4) الصقه في الإعدادات، 5) اضغط اختبار المفتاح. يُحفظ تلقائياً.",
              "Étapes pour chaque fournisseur : 1) créer un compte gratuit, 2) ouvrir la page des clés, 3) copier la clé, 4) la coller dans Réglages, 5) appuyer sur Tester la clé. Il s'enregistre tout seul."),
            T("Your keys stay on your phone only. Nova Navigation never puts a key in its code or its public page.",
              "مفاتيحك تبقى على هاتفك فقط. التطبيق لا يضع أي مفتاح في الكود أو في صفحته العامة.",
              "Vos clés restent uniquement sur votre téléphone. Nova Navigation ne met jamais de clé dans son code ni sur sa page publique."),
            T("Free plans have monthly limits that providers can change. Check the provider's page for the current limits. Never share your keys with anyone.",
              "للخطط المجانية حدود شهرية قد يغيّرها المزوّدون. راجع صفحة المزوّد لمعرفة الحدود الحالية. لا تشارك مفاتيحك مع أحد.",
              "Les offres gratuites ont des limites mensuelles que les fournisseurs peuvent modifier. Consultez la page du fournisseur. Ne partagez jamais vos clés.")
        ),
        T("", "", "")
    )

    val mapbox = Guide(
        "mapbox",
        T("Mapbox (default map)", "Mapbox (الخريطة الافتراضية)", "Mapbox (carte par défaut)"),
        "https://account.mapbox.com/auth/signup",
        T("Create a Mapbox account", "إنشاء حساب Mapbox", "Créer un compte Mapbox"),
        listOf(
            T("Tap Get key and create a free account (email and password).",
              "اضغط الحصول على مفتاح وأنشئ حساباً مجانياً (بريد وكلمة مرور).",
              "Appuyez sur Obtenir la clé et créez un compte gratuit (e-mail et mot de passe)."),
            T("Confirm your email if Mapbox asks.",
              "أكّد بريدك الإلكتروني إذا طلب Mapbox ذلك.",
              "Confirmez votre e-mail si Mapbox le demande."),
            T("Open the Access tokens page: https://account.mapbox.com/access-tokens",
              "افتح صفحة Access tokens: https://account.mapbox.com/access-tokens",
              "Ouvrez la page Access tokens : https://account.mapbox.com/access-tokens"),
            T("Copy the Default public token. It starts with pk.",
              "انسخ Default public token. يبدأ بـ pk.",
              "Copiez le Default public token. Il commence par pk."),
            T("Come back here, tap Paste, then tap Test key. It saves by itself.",
              "عد إلى هنا، اضغط لصق، ثم اختبار المفتاح. يُحفظ تلقائياً.",
              "Revenez ici, appuyez sur Coller, puis Tester la clé. Il s'enregistre tout seul.")
        ),
        T("Use only the PUBLIC token (pk.). A token starting with sk. is secret: never paste it in a phone app.",
          "استخدم الرمز العام فقط (pk.). الرمز الذي يبدأ بـ sk. سري: لا تلصقه في تطبيق هاتف.",
          "Utilisez uniquement le token PUBLIC (pk.). Un token commençant par sk. est secret : ne le collez jamais dans une appli.")
    )

    val github = Guide(
        "github",
        T("Claude connector token (GitHub)", "رمز موصّل Claude (GitHub)", "Token du connecteur Claude (GitHub)"),
        "https://github.com/settings/personal-access-tokens/new",
        T("Create a GitHub token", "إنشاء رمز GitHub", "Créer un token GitHub"),
        listOf(
            T("Sign in to GitHub in Chrome, then tap Get key.",
              "سجّل الدخول إلى GitHub في Chrome ثم اضغط الحصول على مفتاح.",
              "Connectez-vous à GitHub dans Chrome, puis appuyez sur Obtenir la clé."),
            T("Token name: Nova Navigation connector. Expiration: choose what you prefer.",
              "اسم الرمز: Nova Navigation connector. المدة: اختر ما تفضله.",
              "Nom : Nova Navigation connector. Expiration : à votre choix."),
            T("Repository access: choose Only select repositories, then select nova-test-relay.",
              "الوصول للمستودعات: اختر Only select repositories ثم nova-test-relay.",
              "Accès aux dépôts : choisissez Only select repositories, puis nova-test-relay."),
            T("Permissions: Repository permissions › Contents › Read and write. Nothing else.",
              "الأذونات: Repository permissions › Contents › Read and write. لا شيء آخر.",
              "Autorisations : Repository permissions › Contents › Read and write. Rien d'autre."),
            T("Tap Generate token, copy it (shown once), paste it here, then tap Test key. It saves by itself.",
              "اضغط Generate token وانسخه (يظهر مرة واحدة)، الصقه هنا، اختبر المفتاح. يُحفظ تلقائياً.",
              "Appuyez sur Generate token, copiez-le (affiché une seule fois), collez-le ici, Tester la clé. Il s'enregistre tout seul.")
        ),
        T("Optional. It only lets Claude read test reports you accept. Never paste this token in a chat.",
          "اختياري. يسمح لـ Claude فقط بقراءة تقارير الاختبار التي توافق عليها. لا تلصق هذا الرمز في أي محادثة.",
          "Facultatif. Il permet seulement à Claude de lire les rapports de test que vous acceptez. Ne collez jamais ce token dans un chat.")
    )

    val tomtom = Guide(
        "tomtom",
        T("TomTom", "TomTom", "TomTom"),
        "https://my.tomtom.com/keys",
        T("TomTom developer portal", "بوابة مطوري TomTom", "Portail développeur TomTom"),
        listOf(
            T("Tap Get key. It opens MyTomTom (my.tomtom.com/keys). Sign in, or register a free account first (no credit card).",
              "اضغط الحصول على مفتاح. يفتح MyTomTom (my.tomtom.com/keys). سجّل الدخول أو أنشئ حساباً مجانياً أولاً (بدون بطاقة).",
              "Appuyez sur Obtenir la clé. MyTomTom s'ouvre (my.tomtom.com/keys). Connectez-vous ou créez d'abord un compte gratuit (sans carte bancaire)."),
            T("If a window called Make your first API call opens, close it with the X. Then open the menu (three lines) and choose Keys, then API & SDK Keys.",
              "إذا ظهرت نافذة Make your first API call أغلقها بزر X. ثم افتح القائمة (ثلاثة خطوط) واختر Keys ثم API & SDK Keys.",
              "Si une fenêtre Make your first API call s'ouvre, fermez-la avec le X. Ouvrez ensuite le menu (trois traits) et choisissez Keys, puis API & SDK Keys."),
            T("Open My first API key (or tap Create Key), and tap the key to copy it. Do not share it in a chat.",
              "افتح My first API key (أو اضغط Create Key) واضغط المفتاح لنسخه. لا تشاركه في أي محادثة.",
              "Ouvrez My first API key (ou touchez Create Key) puis touchez la clé pour la copier. Ne la partagez pas dans un chat."),
            T("Come back to Nova, paste it here and tap Test key. A green tick means Search and Routing work.",
              "عد إلى Nova والصق المفتاح هنا واضغط اختبار المفتاح. العلامة الخضراء تعني أن البحث والمسارات تعمل.",
              "Revenez dans Nova, collez la clé ici et touchez Tester la clé. Une coche verte signifie que la recherche et les itinéraires fonctionnent.")
        ),
        T("TomTom gives live traffic for search and routes. Paste the key in Settings 17.3 and tap Test key.",
          "يوفر TomTom حركة المرور المباشرة للبحث والمسارات. الصق المفتاح في الإعدادات 17.3 واضغط اختبار المفتاح.",
          "TomTom fournit le trafic en direct pour la recherche et les itinéraires. Collez la clé dans Réglages 17.3 et touchez Tester la clé.")
    )

    val google = Guide(
        "google",
        T("Google Maps", "خرائط Google", "Google Maps"),
        "https://console.cloud.google.com/google/maps-apis",
        T("Google Maps Platform", "منصة خرائط Google", "Google Maps Platform"),
        listOf(
            T("Tap Get key and sign in with your Google account.",
              "اضغط الحصول على مفتاح وسجّل الدخول بحساب Google.",
              "Appuyez sur Obtenir la clé et connectez-vous avec votre compte Google."),
            T("Create a project and enable billing (Google asks for a card even for the free credit).",
              "أنشئ مشروعاً وفعّل الفوترة (تطلب Google بطاقة حتى للرصيد المجاني).",
              "Créez un projet et activez la facturation (Google demande une carte même pour le crédit gratuit)."),
            T("Enable the Routes API and Places API (New), then create an API key under Credentials.",
              "فعّل واجهات Maps وRoutes وPlaces ثم أنشئ مفتاح API من Credentials.",
              "Activez les API Maps, Routes et Places, puis créez une clé API dans Credentials."),
            T("Restrict the key to this app and set a spending limit.",
              "قيّد المفتاح بهذا التطبيق وحدّد سقفاً للإنفاق.",
              "Limitez la clé à cette appli et fixez un plafond de dépenses.")
        ),
        T("Paste the key in Settings 17.4. Google is the only provider that needs a payment card on file: set a budget alert. Enable Places API (New) and Routes API.",
          "الصق المفتاح في الإعدادات 17.4. Google هو المزوّد الوحيد الذي يتطلب بطاقة دفع: فعّل تنبيه الميزانية. فعّل Places API (New) وRoutes API.",
          "Collez la clé dans Réglages 17.4. Seul fournisseur qui demande une carte bancaire : activez une alerte de budget. Activez Places API (New) et Routes API.")
    )

    val osm = Guide(
        "osm",
        T("OpenStreetMap", "OpenStreetMap", "OpenStreetMap"),
        "https://www.openstreetmap.org",
        T("OpenStreetMap", "OpenStreetMap", "OpenStreetMap"),
        listOf(
            T("No account and no key are needed in Nova Navigation.",
              "لا حاجة لحساب ولا مفتاح في Nova Navigation.",
              "Aucun compte ni clé n'est nécessaire dans Nova Navigation."),
            T("It is free but needs internet, and has no live traffic or speed limits. The free servers are for light use.",
              "مجاني لكنه يحتاج إلى الإنترنت، وبلا حركة مرور مباشرة أو حدود سرعة. الخوادم المجانية للاستخدام الخفيف.",
              "Gratuit mais nécessite internet, sans trafic en direct ni limites de vitesse. Les serveurs gratuits sont pour un usage léger.")
        ),
        T("Choose it in Settings 17.1. It is also the last fallback if the others fail.", "اختره من الإعدادات 17.1. وهو أيضاً الخيار الأخير إذا فشلت البقية.", "Choisissez-le dans Réglages 17.1. C'est aussi le dernier recours si les autres échouent.")
    )

    val gemini = Guide(
        "gemini",
        T("Gemini (Ask AI, free)", "Gemini (اسأل الذكاء الاصطناعي، مجاني)", "Gemini (Demander à l'IA, gratuit)"),
        "https://aistudio.google.com/apikey",
        T("Open the Gemini key page", "فتح صفحة مفتاح Gemini", "Ouvrir la page de clé Gemini"),
        listOf(
            T("Tap Get key (it opens in Chrome) and sign in with a Google account.",
              "اضغط الحصول على مفتاح (يُفتح في Chrome) وسجّل الدخول بحساب Google.",
              "Appuyez sur Obtenir la clé (elle s'ouvre dans Chrome) et connectez-vous avec un compte Google."),
            T("Press Create API key. Choose a project, or let Google create one.",
              "اضغط إنشاء مفتاح API. اختر مشروعاً أو دع Google ينشئ واحداً.",
              "Appuyez sur Créer une clé API. Choisissez un projet ou laissez Google en créer un."),
            T("Copy the key (it starts with AIza).",
              "انسخ المفتاح (يبدأ بـ AIza).",
              "Copiez la clé (elle commence par AIza)."),
            T("Back in Nova tap Paste, then Test and add. Nova checks the key and reads the list of models by itself.",
              "عد إلى التطبيق واضغط لصق ثم اختبار وإضافة. يتحقق التطبيق من المفتاح ويقرأ قائمة النماذج تلقائياً.",
              "De retour dans Nova, appuyez sur Coller puis Tester et ajouter. Nova vérifie la clé et lit seul la liste des modèles."),
            T("For a backup key, create a second key in a different Google project and add it as key 2. Keys from the same project share one limit.",
              "لمفتاح احتياطي، أنشئ مفتاحاً ثانياً في مشروع Google مختلف وأضفه كمفتاح 2. المفاتيح من المشروع نفسه تشترك في حد واحد.",
              "Pour une clé de secours, créez une seconde clé dans un autre projet Google et ajoutez-la comme clé 2. Les clés d'un même projet partagent une seule limite.")
        ),
        T("The free plan has limits per project that reset every day, and Google may use free-plan prompts to improve its products. Check Google's page for the current terms. Never share your key.",
          "للخطة المجانية حدود لكل مشروع تتجدد كل يوم، وقد تستخدم Google طلبات الخطة المجانية لتحسين منتجاتها. راجع صفحة Google للشروط الحالية. لا تشارك مفتاحك.",
          "L'offre gratuite a des limites par projet qui se renouvellent chaque jour, et Google peut utiliser les requêtes de l'offre gratuite pour améliorer ses produits. Consultez la page de Google pour les conditions actuelles. Ne partagez jamais votre clé.")
    )

    val groq = Guide(
        "groq",
        T("Groq (Ask AI, free)", "Groq (اسأل الذكاء الاصطناعي، مجاني)", "Groq (Demander à l'IA, gratuit)"),
        "https://console.groq.com/keys",
        T("Open the Groq key page", "فتح صفحة مفتاح Groq", "Ouvrir la page de clé Groq"),
        listOf(
            T("Tap Get key (it opens in Chrome) and create a free account.",
              "اضغط الحصول على مفتاح (يُفتح في Chrome) وأنشئ حساباً مجانياً.",
              "Appuyez sur Obtenir la clé (elle s'ouvre dans Chrome) et créez un compte gratuit."),
            T("Press Create API Key and give it a name.",
              "اضغط إنشاء مفتاح API وأعطه اسماً.",
              "Appuyez sur Create API Key et donnez-lui un nom."),
            T("Copy the key at once: it is shown only one time (it starts with gsk_).",
              "انسخ المفتاح فوراً: يظهر مرة واحدة فقط (يبدأ بـ gsk_).",
              "Copiez la clé tout de suite : elle ne s'affiche qu'une fois (elle commence par gsk_)."),
            T("Back in Nova tap Paste, then Test and add.",
              "عد إلى التطبيق واضغط لصق ثم اختبار وإضافة.",
              "De retour dans Nova, appuyez sur Coller puis Tester et ajouter.")
        ),
        T("The free plan has limits per account, so more keys from the same account share them. Check Groq's page for the current limits. Never share your key.",
          "للخطة المجانية حدود لكل حساب، لذلك تشترك المفاتيح الإضافية من الحساب نفسه فيها. راجع صفحة Groq للحدود الحالية. لا تشارك مفتاحك.",
          "L'offre gratuite a des limites par compte : d'autres clés du même compte les partagent. Consultez la page de Groq pour les limites actuelles. Ne partagez jamais votre clé.")
    )

    val mistral = Guide(
        "mistral",
        T("Mistral (Ask AI, free)", "Mistral (اسأل الذكاء الاصطناعي، مجاني)", "Mistral (Demander à l'IA, gratuit)"),
        "https://console.mistral.ai/api-keys",
        T("Open the Mistral key page", "فتح صفحة مفتاح Mistral", "Ouvrir la page de clé Mistral"),
        listOf(
            T("Tap Get key (it opens in Chrome) and create a free account. Mistral may ask you to confirm a phone number.",
              "اضغط الحصول على مفتاح (يُفتح في Chrome) وأنشئ حساباً مجانياً. قد يطلب Mistral تأكيد رقم هاتف.",
              "Appuyez sur Obtenir la clé (elle s'ouvre dans Chrome) et créez un compte gratuit. Mistral peut demander de confirmer un numéro de téléphone."),
            T("Choose the free plan if it asks, then open API keys.",
              "اختر الخطة المجانية إذا طُلب منك، ثم افتح مفاتيح API.",
              "Choisissez l'offre gratuite si on vous le demande, puis ouvrez les clés API."),
            T("Press Create new key, then copy it.",
              "اضغط إنشاء مفتاح جديد ثم انسخه.",
              "Appuyez sur Créer une nouvelle clé, puis copiez-la."),
            T("Back in Nova tap Paste, then Test and add.",
              "عد إلى التطبيق واضغط لصق ثم اختبار وإضافة.",
              "De retour dans Nova, appuyez sur Coller puis Tester et ajouter.")
        ),
        T("The free plan has limits that Mistral can change, and free-plan prompts may be used to improve its products. Check Mistral's page for the current terms. Never share your key.",
          "للخطة المجانية حدود قد يغيّرها Mistral، وقد تُستخدم طلبات الخطة المجانية لتحسين منتجاته. راجع صفحة Mistral للشروط الحالية. لا تشارك مفتاحك.",
          "L'offre gratuite a des limites que Mistral peut modifier, et les requêtes de l'offre gratuite peuvent servir à améliorer ses produits. Consultez la page de Mistral pour les conditions actuelles. Ne partagez jamais votre clé.")
    )

    val all = listOf(overview, mapbox, github, tomtom, google, osm, gemini, groq, mistral)
    fun byId(id: String) = all.firstOrNull { it.id == id } ?: overview
}
