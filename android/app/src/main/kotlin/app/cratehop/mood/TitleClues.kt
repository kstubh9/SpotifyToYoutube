package app.cratehop.mood

import app.cratehop.contract.Track

/** What the title and album say by themselves: language, energy, film song. */
internal class TitleClues(track: Track) {
    private val text = (track.title + " " + track.album.orEmpty()).lowercase()
    private val titleWords = words(track.title.lowercase().replace(credits, " "))
    private val allWords = words(text).toSet()

    val lang: Lang? = script(track.title) ?: script(track.album.orEmpty()) ?: spoken(titleWords)
    val film = fromFilm.containsMatchIn(text) || "soundtrack" in text
    /** Added to the energy the artist normally has. */
    val push = (if (allWords.any { it in loud }) .25 else .0) - (if (allWords.any { it in quiet } || "slowed" in text || "lo-fi" in text) .3 else if (titleWords.any { it in tender }) .15 else .0)
    val style: Style? = when {
        allWords.any { it in sacred } -> Style.DEVOTIONAL
        allWords.any { it in childish } || "nursery rhyme" in text -> Style.KIDS
        opus.containsMatchIn(text) -> Style.CLASSICAL
        "lofi" in allWords || "lo-fi" in text -> Style.CHILL
        else -> null
    }

    private companion object {
        val credits = Regex("\\b(feat|ft|prod)\\b.*|[(\\[]\\s*(with|from)\\b.*|\\b(remix|remaster(ed)?|version|edit|live|mix|acoustic|official|video|audio|original|radio|deluxe|bonus|track|unplugged|lyrical?|instrumental|slowed|reverb|lofi)\\b")
        val fromFilm = Regex("[(\\[]\\s*from\\s+[\"“”'‘]|[-–]\\s*from\\s+[\"“”'‘]|original motion picture")
        val opus = Regex("\\b(op\\. ?\\d+|bwv ?\\d+|k\\. ?\\d{2,}|(sonata|concerto|symphony|nocturne|étude|prelude|prélude|suite|quartet)\\b.*\\b(in [a-g]\\b|no\\. ?\\d+))")
        val split = Regex("[^\\p{L}\\p{M}\\p{Nd}']+")
        fun words(s: String) = s.split(split).filter { it.isNotEmpty() }
        fun set(s: String) = s.split(' ').toSet()
        val loud = set("remix party dance club dj bass banger rave festival disco nachle nachdi nachde naach daaru daru fiesta baile perreo twerk jump turnt workout extended edm bhangra")
        val quiet = set("acoustic unplugged lofi lullaby piano stripped slowed sad ballad sleep calm reprise tears lonely alvida judaai judai heartbreak goodbye instrumental meditation bina channa acústico acústica ballade")
        /** Weaker hints, looked for in the title alone. */
        val tender = set("lonely alone cry crying broken hurt miss missing without forever memories rain angel remember someone sorry lullabye farewell yaad yaadein dard aansoo tanha tanhai khamoshi khamoshiyan intezaar bewafa judaiyaan mohabbat humsafar aankhon dil " +
            "triste llorar adiós adios olvidar olvidarte soledad lágrimas perdón extraño saudade chorar solidão adeus pleurer larmes seul adieu lacrime piangere addio allein tränen vermissen sola solo")
        val sacred = set("bhajan aarti chalisa mantra kirtan stotram shabad gurbani hallelujahs hymn psalm worship naat nasheed durood qasida waheguru suprabhatam ashtakam gayatri stuti")
        val childish = set("nursery rhymes abc abcs peekaboo potty toddler")

        /** Common words in titles, in the letters most people type them in. Words shared by several languages are left out or count less. */
        val vocabulary: Map<String, List<Pair<Lang, Double>>> = HashMap<String, MutableList<Pair<Lang, Double>>>().also { map ->
            fun add(lang: Lang, strong: String, weak: String = "") { for (w in set(strong)) map.getOrPut(w) { mutableListOf() } += lang to 1.0; if (weak != "") for (w in set(weak)) map.getOrPut(w) { mutableListOf() } += lang to .5 }
            add(Lang.HI, "tum tera tere teri tujhe tujhko mujhe mujhko mera mere meri hai hain hoon hun dil ishq pyaar pyar nahi nahin nahi aaja jaana jaane zindagi kabhi koi yeh woh aur hum humko kaise baat raat raatan saath khuda sajna saiyaan saiyyan piya duniya mohabbat aashiqui jeene chaand chand naina nain sanam tumhari tumhare tumse kyun kyon kahan yaara dilbar deewana deewani bekhayali phir pehla pehli lag gaya gayi chal mann main kaun kya apna apni sapna judaai judai bewafa khwab zara hona rang barsaat saawan ankhon aankhen aankhon husn ghar tujh lamhe safar kuch kuchh laga jab bheegi intezaar humsafar dekha tumhe agar raha rahe rahi wala wale waley wali",
                "tu na se ke ki ka jaan yaar desi o")
            add(Lang.PA, "jatt jatti jattan munde munda mundeya mundian kudi kudiyan kudiye tenu tainu mainu meinu vich gabru gabhru sohneya sohniye sohna sohni vekh ohda ohdi kithe pind nakhra akhiyan akh laare kangna sardar jhanjar chitta kinna ikk takhre asla veham punjab punjabi yaariyan yaarian oye saadi sadi nachdi lagdi lagda hundi hunda kardi karda billo chunni mitran mitra goriye",
                "tu da di de nu ni ve ton naal jaan yaar desi")
            add(Lang.TA, "naan enna unnai unna kadhal kaadhal kannu kanne vaa neeye enakku unakku ennai nenjame nenjukkul uyire thalli pogathey anbe malare kannamma poda paattu oru thalaivaa vaathi", "un en nee")
            add(Lang.TE, "nuvvu nuvve ninnu prema premalo cheliya naalo neeve neetho undiporaadhey pilla manasu inkem kaavaale andam samajavaragamana raa ninne", "nee naa oka")
            add(Lang.ML, "ente ninte njan pranayam mazha poomuthole malayalam", "oru nee")
            add(Lang.BN, "ami tumi tomar tomake amar amaro bhalobashi ekta keno jodi", "mon")
            add(Lang.UR, "mein tujhay mujhay aadat woh lamhay dooriyan")
            add(Lang.ES, "el los las amor corazón corazon noche vida quiero para una eres yo contigo bailar bailando mujer nada tengo cómo gusta mí tú está estoy soy ella beso besos loco loca cielo hasta siempre perdón mañana olvidar cuando donde nunca más hoy fuego calle dinero gata vuelve llorar puta diablo feliz navidad canción volver esta ese",
                "la mi te por con que como sin tu un de y en no me se solo todo del")
            add(Lang.PT, "você voce não nao meu minha uma saudade coração coracao eu ela ele tudo sou estou nosso vem vai cadê gosta beijo mulher noite ainda pra agora sem ninguém", "que por com de o e a amor te me se vida do da")
            add(Lang.FR, "je les des du mon toi moi amour pas dans est c'est et pour sans où vie rose belle nuit dernière coeur cœur j'ai t'aime jamais elle ne n'est tout sous qui aux ciel l'amour danse d'amour d'un", "le ma la une on tu un en me te se la de")
            add(Lang.DE, "ich du und der das nicht mein dein dich mich liebe ist ein eine wir nacht auf mit für durch wenn leben zeit herz alles immer kein keine sind nur bist", "die in so am")
            add(Lang.IT, "il che sei per amore io non mio mia sono della nel alla quando cuore notte senza anche più perché così vita sempre bella ciao questa cosa niente", "di la una con un tu ti mi si se e o lo le")
            add(Lang.TR, "bir ben sen aşk aşkım seni beni gibi yok var değil bana sana benim senin olmaz gel gitme kalp gece yalan sevda hayat dünya", "ne ve o bu")
            add(Lang.ID, "aku kamu cinta yang kau tak hati untuk dan bukan rindu selamat tentang ini itu dengan ku kasih sayang jangan pergi", "di mu")
            add(Lang.TL, "ako ikaw ang mahal ng ko mo hindi pag-ibig tayo kita puso sana kung kahit pangarap akin iyo", "sa na ka")
            add(Lang.AR, "habibi habibti albi alby ya enta enti ana leila layali hawa ahwak bahebak baheb wala mafi ghali tamally hayati omri 3omri inta", "el al")
            add(Lang.FA, "eshgh eshghe delam asheghetam khoda baroon gole behet yare khoobe divooneh", "del to")
            add(Lang.SV, "jag och inte dig är för mitt kärlek när alla att", "du det en")
            add(Lang.PL, "jest się nie miłość kocham gdy jak moja mój tylko nocy", "w z to")
            add(Lang.EN, "the you of and my your i i'm it is we night don't what all when this are be are with her his she he they for from love like can't it's one never time home world baby girl let get got good heart out up down eyes life back know want just away feel over tonight big little girls boys summer black blue run", "a in on no to me so do go man")
        }

        fun spoken(words: List<String>): Lang? {
            val score = HashMap<Lang, Double>()
            for (w in words.distinct()) vocabulary[w]?.forEach { (lang, points) -> score.merge(lang, points, Double::plus) }
            val best = score.entries.sortedWith(compareByDescending<Map.Entry<Lang, Double>> { it.value }.thenBy { it.key }).take(2)
            // Two sister languages with the same evidence still tell more than nothing.
            return best.firstOrNull()?.takeIf { top -> top.value >= 1 && (best.size < 2 || top.value > best[1].value || top.key.region == best[1].key.region) }?.key
        }

        fun script(s: String): Lang? {
            var han = false
            for (c in s) when (Character.UnicodeScript.of(c.code)) {
                Character.UnicodeScript.HANGUL -> return Lang.KO
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> return Lang.JA
                Character.UnicodeScript.HAN -> han = true
                Character.UnicodeScript.DEVANAGARI -> return Lang.HI
                Character.UnicodeScript.GURMUKHI -> return Lang.PA
                Character.UnicodeScript.BENGALI -> return Lang.BN
                Character.UnicodeScript.GUJARATI -> return Lang.GU
                Character.UnicodeScript.TAMIL -> return Lang.TA
                Character.UnicodeScript.TELUGU -> return Lang.TE
                Character.UnicodeScript.MALAYALAM -> return Lang.ML
                Character.UnicodeScript.KANNADA -> return Lang.KN
                Character.UnicodeScript.SINHALA -> return Lang.SI
                Character.UnicodeScript.THAI -> return Lang.TH
                Character.UnicodeScript.HEBREW -> return Lang.HE
                Character.UnicodeScript.GREEK -> return Lang.EL
                Character.UnicodeScript.GEORGIAN, Character.UnicodeScript.ARMENIAN -> return Lang.KA
                Character.UnicodeScript.ARABIC -> return if (s.any { it in "پچژگ" }) Lang.FA else if (s.any { it in "ٹڈڑے" }) Lang.UR else Lang.AR
                Character.UnicodeScript.CYRILLIC -> return if (s.any { it in "іїєґІЇЄ" }) Lang.UK else Lang.RU
                else -> if (c in "ơưăạảấầẩẫậắằẳẵặẹẻẽếềểễệỉịọỏốồổỗộớờởỡợụủứừửữựỳỵỷỹ") return Lang.VI else if (c in "ğışİ") return Lang.TR
            }
            return if (han) Lang.ZH else null
        }
    }
}
