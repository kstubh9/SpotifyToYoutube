package app.cratehop.mood

/**
 * Families of music, placed so that styles which sit well in one playlist are close together.
 * guitar, beat, urban, groove, roots, formal, calm, special (sacred, children's, spoken: nobody wants these mixed in).
 */
enum class Style(val label: String, vararg val place: Double) {
    POP("Pop", .2, .5, .2, .3, .0, .0, .0, .0),
    DANCE("Dance", .0, 1.2, .1, .1, .0, .0, .0, .0),
    DISCO("Funk & disco", .1, .8, .1, .8, .0, .0, .0, .0),
    HIPHOP("Rap", .0, .4, 1.3, .1, .0, .0, .0, .0),
    RNB("R&B & soul", .0, .2, .5, 1.0, .0, .0, .1, .0),
    ROCK("Rock", 1.1, .1, .0, .0, .0, .0, .0, .0),
    PUNK("Punk", 1.3, .2, .1, .0, .0, .0, .0, .0),
    METAL("Metal", 1.8, .1, .0, .0, .0, .0, .0, .0),
    INDIE("Indie", .8, .2, .0, .0, .1, .0, .3, .0),
    FOLK("Folk & acoustic", .4, .0, .0, .0, .7, .0, .6, .0),
    COUNTRY("Country", .4, .1, .0, .0, 1.3, .0, .1, .0),
    JAZZ("Jazz & blues", .1, .0, .0, .6, .2, .9, .4, .0),
    CLASSICAL("Classical", .0, .0, .0, .0, .0, 1.6, .6, .0),
    CHILL("Ambient & chill", .0, .2, .0, .0, .0, .7, 1.3, .0),
    LATIN("Latin", .0, .9, .5, .4, .2, .0, .0, .0),
    MEXICAN("Mexican", .2, .1, .0, .1, .9, .0, .0, .0),
    AFRO("Afrobeats", .0, .7, .3, .7, .2, .0, .0, .0),
    REGGAE("Reggae & dancehall", .1, .4, .3, .9, .5, .0, .0, .0),
    SCORE("Soundtracks", .0, .0, .0, .0, .0, 1.2, .4, .3),
    DEVOTIONAL("Devotional", .0, .0, .0, .1, .2, .1, .2, 1.4),
    KIDS("Kids' songs", .0, .3, .0, .0, .0, .0, .0, 2.4),
    FILM("Film songs", .1, .4, .1, .3, .1, .0, .1, .0),
    GHAZAL("Ghazals & qawwali", .0, .0, .0, .2, .7, .2, .5, .2),
    TRAD("Folk & traditional", .1, .0, .0, .0, 1.1, .2, .2, .0),
    SPOKEN("Comedy & spoken", .0, .0, .3, .0, .0, .0, .0, 1.7);
    /** The language matters less when there are few or no words. */
    val wordless get() = this == CLASSICAL || this == CHILL || this == SCORE
}

/** region: languages that sit well together. adjective: used in playlist names. */
enum class Lang(val code: String, val region: Region, val adjective: String) {
    EN("en", Region.ENGLISH, "English"),
    HI("hi", Region.NORTH_INDIA, "Hindi"), UR("ur", Region.NORTH_INDIA, "Urdu"), PA("pa", Region.NORTH_INDIA, "Punjabi"), BN("bn", Region.NORTH_INDIA, "Bengali"),
    MR("mr", Region.NORTH_INDIA, "Marathi"), GU("gu", Region.NORTH_INDIA, "Gujarati"), BHO("bho", Region.NORTH_INDIA, "Bhojpuri"), NE("ne", Region.NORTH_INDIA, "Nepali"), SI("si", Region.SOUTH_INDIA, "Sinhala"),
    TA("ta", Region.SOUTH_INDIA, "Tamil"), TE("te", Region.SOUTH_INDIA, "Telugu"), ML("ml", Region.SOUTH_INDIA, "Malayalam"), KN("kn", Region.SOUTH_INDIA, "Kannada"),
    KO("ko", Region.EAST_ASIA, "Korean"), JA("ja", Region.EAST_ASIA, "Japanese"), ZH("zh", Region.EAST_ASIA, "Chinese"),
    ID("id", Region.SOUTHEAST_ASIA, "Indonesian & Malay"), TL("tl", Region.SOUTHEAST_ASIA, "Filipino"), VI("vi", Region.SOUTHEAST_ASIA, "Vietnamese"), TH("th", Region.SOUTHEAST_ASIA, "Thai"),
    ES("es", Region.LATIN, "Spanish"), PT("pt", Region.LATIN, "Portuguese"),
    FR("fr", Region.EUROPE, "French"), IT("it", Region.EUROPE, "Italian"), DE("de", Region.EUROPE, "German"), NL("nl", Region.EUROPE, "Dutch"),
    SV("sv", Region.EUROPE, "Swedish"), NO("no", Region.EUROPE, "Norwegian"), DA("da", Region.EUROPE, "Danish"), FI("fi", Region.EUROPE, "Finnish"), IS("is", Region.EUROPE, "Icelandic"),
    RU("ru", Region.EASTERN_EUROPE, "Russian"), UK("uk", Region.EASTERN_EUROPE, "Ukrainian"), PL("pl", Region.EASTERN_EUROPE, "Polish"), CS("cs", Region.EASTERN_EUROPE, "Czech & Slovak"),
    HU("hu", Region.EASTERN_EUROPE, "Hungarian"), RO("ro", Region.EASTERN_EUROPE, "Romanian"), YU("yu", Region.EASTERN_EUROPE, "Balkan"), BG("bg", Region.EASTERN_EUROPE, "Bulgarian"),
    EL("el", Region.EASTERN_EUROPE, "Greek"), BALTIC("blt", Region.EASTERN_EUROPE, "Baltic"),
    AR("ar", Region.MIDDLE_EAST, "Arabic"), TR("tr", Region.MIDDLE_EAST, "Turkish"), FA("fa", Region.MIDDLE_EAST, "Persian"), HE("he", Region.MIDDLE_EAST, "Hebrew"), KU("ku", Region.MIDDLE_EAST, "Kurdish"),
    KA("ka", Region.MIDDLE_EAST, "Caucasus"), AF("af", Region.AFRICA, "African");
    companion object { private val byCode = entries.associateBy { it.code }; fun of(code: String?) = byCode[code] }
}
enum class Region(val label: String) {
    ENGLISH("English"), NORTH_INDIA("Desi"), SOUTH_INDIA("South Indian"), EAST_ASIA("East Asian"), SOUTHEAST_ASIA("Southeast Asian"), LATIN("Latin"),
    EUROPE("European"), EASTERN_EUROPE("East European"), MIDDLE_EAST("Middle Eastern"), AFRICA("African")
}
