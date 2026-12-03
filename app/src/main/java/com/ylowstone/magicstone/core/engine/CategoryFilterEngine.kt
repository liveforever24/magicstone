package com.ylowstone.magicstone.core.engine

import com.ylowstone.magicstone.core.model.MediaKind
import com.ylowstone.magicstone.core.model.PlaylistEntry
import com.ylowstone.magicstone.core.model.isNoneOnly

enum class FilterBadge(val label: String) {
    ADULT("ADULT"),
    TARGET_REGION("UK/US/ID/MY"),
    LANG_EN_ID("EN/ID"),
    BROADCASTER_EN("BROADCASTER EN"),
    EN_CATALOG("KATALOG EN"),
    BLOCKED_FOREIGN("BLOKIR ASING"),
    UNMATCHED("NON-TARGET")
}

data class CategoryFilterDecision(
    val categoryName: String,
    val matched: Boolean,
    val isAdult: Boolean,
    val badge: FilterBadge,
    val reason: String
)

data class AdultAuditItem(
    val slotName: String,
    val mediaKind: MediaKind,
    val categoryName: String,
    val filteredForUserRole: Boolean
)

data class AdultAuditReport(
    val totalActiveCategories: Int,
    val adultCategoriesBlockedForUser: List<AdultAuditItem>,
    val safeCategoriesVisibleToUser: Int
)

/**
 * Mesin Pemecah 2 Filter Ketat Magicstone:
 * - Filter Live TV: UK/US/ID/MY + Broadcaster Populer Berbahasa Inggris + Semua Adult.
 *   Region asing seperti DE, GE, FR, ES, IT, IN, AR, TR, KR, JP diblokir total.
 * - Filter VOD & Seri: KETAT hanya UK/US/ID/MY & isian bahasa EN/US/ID.
 *   Semua negara lain diblokir total, KECUALI ADULT yang ditarik seluruhnya.
 */
object CategoryFilterEngine {

    val ALLOWED_REGIONS_DISPLAY = listOf(
        "UK / UNITED KINGDOM / BRITAIN / ENGLAND",
        "US / USA / UNITED STATES",
        "ID / INDONESIA / INDO",
        "MY / MALAYSIA / MALAY",
        "Bahasa: EN / ENGLISH / INDO SUB"
    )

    val ADULT_KEYWORDS: List<String> = listOf(
        "ADULT", "ADULTS", "XXX", "18+", "+18", "21+", "PORN", "PORNO", "PORNHUB",
        "EROTIC", "EROTICA", "NSFW", "DEWASA", "BOKEP", "PLAYBOY", "PENTHOUSE",
        "BRAZZERS", "HUSTLER", "DORCEL", "VIVID", "BANGBROS", "BANG BROS", "NAUGHTY",
        "BLACKED", "TUSHY", "VIXEN", "WICKED", "EVIL ANGEL", "REDLIGHT", "BLUE HUSTLER",
        "PINKO", "PASSIONXXX", "CENTOXCENTO", "SCT", "HENTAI", "JAV", "ONLYFANS",
        "CHATURBATE", "CAM4", "STRIP", "SEXY", "SEX", "FOR ADULTS", "ADULTS ONLY",
        "PRIVATE TV", "PRIVATE HD", "PRIVATE XXX", "X-RATED", "XRATED"
    )

    private val ADULT_TOKENS: Set<String> = setOf(
        "XXX", "18+", "+18", "21+", "ADULT", "ADULTS", "PORN", "PORNO",
        "NSFW", "EROTIC", "EROTICA", "DEWASA", "BOKEP", "JAV", "HENTAI", "SEX", "SEXY"
    )

    private val ALLOWED_REGION_TOKENS: Set<String> = setOf(
        "UK", "GB", "GBR", "ENG", "ENGLAND", "BRITAIN", "BRITISH", "SCOTLAND", "WALES",
        "US", "USA", "AMERICAN", "AMERICA",
        "ID", "IDN", "INDO", "INDONESIA", "INDONESIAN",
        "MY", "MYS", "MALAY", "MALAYSIA", "MALAYSIAN"
    )

    private val ALLOWED_REGION_PHRASES: List<String> = listOf(
        "UNITED KINGDOM", "GREAT BRITAIN", "U.K", "UNITED STATES", "U.S.A", "U.S"
    )

    private val EN_ID_LANG_TOKENS: Set<String> = setOf(
        "EN", "ENG", "ENGLISH", "EN-US", "EN-UK", "EN-GB", "BAHASA", "INDO", "INDONESIA"
    )

    private val EN_ID_LANG_PHRASES: List<String> = listOf(
        "SUB INDO", "INDO SUB", "SUBTITLE INDONESIA", "ENGLISH DUB", "ENGLISH SUB",
        "BAHASA INDONESIA", "BAHASA MELAYU"
    )

    val FOREIGN_REGION_TOKENS: Set<String> = setOf(
        // Eropa non-UK
        "DE", "DEU", "GER", "GERMAN", "GERMANY", "DEUTSCH", "DEUTSCHLAND", "GE", "GEO", "GEORGIA",
        "AT", "AUT", "AUSTRIA", "CH", "CHE", "SWISS", "SWITZERLAND",
        "FR", "FRA", "FRE", "FRENCH", "FRANCE", "FRANCAIS", "FRANCAISE", "VOSTFR", "QUEBEC", "QC",
        "ES", "ESP", "SPA", "SPAIN", "SPANISH", "ESPANOL", "CASTELLANO", "CATALAN",
        "IT", "ITA", "ITALY", "ITALIAN", "ITALIANO",
        "NL", "NLD", "DUTCH", "NETHERLANDS", "HOLLAND", "BE", "BEL", "BELGIUM", "BELGIE", "FLEMISH", "VLAAMS",
        "PT", "POR", "PRT", "PORTUGAL", "PORTUGUESE", "PORTUGUES",
        "BR", "BRA", "BRAZIL", "BRASIL", "BRASILEIRO", "DUBLADO", "LEGENDADO",
        "RU", "RUS", "RUSSIA", "RUSSIAN", "UA", "UKR", "UKRAINE", "UKRAINIAN", "BY", "BELARUS",
        "PL", "POL", "POLAND", "POLISH", "POLSKA",
        "RO", "ROU", "ROM", "ROMANIA", "ROMANIAN",
        "GR", "GRC", "GRE", "GREECE", "GREEK", "CY", "CYPRUS",
        "TR", "TUR", "TURKEY", "TURKISH", "TURK", "TURKIYE",
        "SE", "SWE", "SWEDEN", "SWEDISH", "NO", "NOR", "NORWAY", "NORWEGIAN",
        "DK", "DNK", "DEN", "DENMARK", "DANISH", "FI", "FIN", "FINLAND", "FINNISH",
        "IS", "ICELAND", "NORDIC", "SCANDINAVIA", "SCANDINAVIAN",
        "CZ", "CZE", "CZECH", "SK", "SVK", "SLOVAK", "SLOVAKIA",
        "HU", "HUN", "HUNGARY", "HUNGARIAN", "BG", "BGR", "BULGARIA", "BULGARIAN",
        "AL", "ALB", "ALBANIA", "ALBANIAN", "XK", "KOSOVO",
        "EXYU", "EX-YU", "YU", "YUGOSLAVIA", "RS", "SRB", "SERBIA", "SERBIAN",
        "HR", "HRV", "CROATIA", "CROATIAN", "BA", "BIH", "BOSNIA", "BOSNIAN",
        "SI", "SVN", "SLOVENIA", "SLOVENIAN", "MK", "MKD", "MACEDONIA", "ME", "MONTENEGRO",
        "LT", "LITHUANIA", "LV", "LATVIA", "EE", "ESTONIA", "BALTIC", "MT", "MALTA", "IE", "IRL", "IRELAND", "IRISH",
        // Timur Tengah & Afrika Utara
        "AR", "ARA", "ARAB", "ARABIC", "MENA", "EG", "EGY", "EGYPT", "EGYPTIAN",
        "SA", "KSA", "SAUDI", "AE", "UAE", "DUBAI", "QA", "QATAR", "KW", "KUWAIT",
        "BH", "BAHRAIN", "OM", "OMAN", "JO", "JORDAN", "LB", "LEBANON", "SY", "SYRIA",
        "IQ", "IRAQ", "PS", "PALESTINE", "YE", "YEMEN", "MA", "MAR", "MOROCCO", "MAGHREB",
        "DZ", "ALGERIA", "TN", "TUNISIA", "LY", "LIBYA", "SD", "SUDAN",
        "IR", "IRN", "IRAN", "PERSIAN", "FARSI", "AFG", "AFGHAN", "AFGHANISTAN",
        "KURD", "KURDISH", "KURDISTAN", "IL", "ISR", "ISRAEL", "HEBREW",
        // Asia Selatan
        "IN", "IND", "INDIA", "INDIAN", "HINDI", "TAMIL", "TELUGU", "PUNJABI", "MALAYALAM",
        "KANNADA", "MARATHI", "BENGALI", "GUJARATI", "ORIYA", "ODIA", "BHOJPURI", "ASSAMESE",
        "BOLLYWOOD", "TOLLYWOOD", "KOLLYWOOD", "DESI", "URDU",
        "PK", "PAK", "PAKISTAN", "PAKISTANI", "BD", "BGD", "BANGLA", "BANGLADESH",
        "NP", "NPL", "NEPAL", "NEPALI", "LK", "LKA", "SRILANKA", "SINHALA",
        // Asia Timur & Tenggara non-ID/MY
        "CN", "CHN", "CHINA", "CHINESE", "MANDARIN", "CANTONESE", "TW", "TWN", "TAIWAN", "HK", "HKG", "HONGKONG",
        "JP", "JPN", "JAPAN", "JAPANESE", "ANIME", "ANIMES", "MANGA",
        "KR", "KOR", "KOREA", "KOREAN", "KDRAMA", "K-DRAMA", "DRAKOR", "CDRAMA", "C-DRAMA",
        "TH", "THA", "THAILAND", "THAI", "VN", "VNM", "VIET", "VIETNAM", "VIETNAMESE",
        "PH", "PHL", "PHI", "PHILIPPINES", "FILIPINO", "TAGALOG", "PINOY",
        "KH", "KHM", "CAMBODIA", "KHMER", "MM", "MMR", "MYANMAR", "BURMA", "LA", "LAOS", "SG", "SGP", "SINGAPORE",
        // Amerika non-US & Oseania
        "LATAM", "LATINO", "LATINA", "LATINOS", "MX", "MEX", "MEXICO", "MEXICAN",
        "CO", "COL", "COLOMBIA", "ARG", "ARGENTINA", "CL", "CHL", "CHILE",
        "PE", "PER", "PERU", "VE", "VEN", "VENEZUELA", "EC", "ECUADOR", "UY", "URUGUAY",
        "PY", "PARAGUAY", "BO", "BOLIVIA", "CR", "COSTARICA", "PA", "PANAMA", "GT", "GUATEMALA",
        "HN", "HONDURAS", "SV", "SALVADOR", "NI", "NICARAGUA", "CU", "CUBA", "DO", "DOMINICAN", "PR", "PUERTORICO",
        "CA", "CAN", "CANADA", "CANADIAN", "AU", "AUS", "AUSTRALIA", "AUSTRALIAN", "NZ", "NZL", "NEWZEALAND",
        // Afrika & Asia Tengah
        "AF", "AFR", "AFRICA", "AFRICAN", "ZA", "ZAF", "DSTV", "NG", "NIGERIA", "GH", "GHANA",
        "KE", "KENYA", "TZ", "TANZANIA", "UG", "UGANDA", "ET", "ETHIOPIA", "SO", "SOMALIA", "SN", "SENEGAL",
        "AM", "ARM", "ARMENIA", "AZ", "AZE", "AZERBAIJAN", "KZ", "KAZ", "KAZAKHSTAN", "UZ", "UZB", "UZBEK",
        // Kata media berbahasa asing
        "PELICULAS", "PELICULA", "FILMES", "FILME", "SERIEN", "SERIJA", "SERIJE", "DIZILER", "DIZI",
        "AFLAM", "MOSALSALAT", "TELENOVELA", "TELENOVELAS", "KINO", "FILMY", "DORAMA", "DORAMAS",
        "ESTRENOS", "INFANTIL", "DEPORTES", "NOTICIAS", "MUSICA", "CINE", "DOCUMENTALES", "DOCUMENTAIRES",
        "JEUNESSE", "SPECTACLES", "DESSINS", "SUBTITULADAS", "LATINAS"
    )

    val FOREIGN_REGION_PHRASES: List<String> = listOf(
        "SOUTH AFRICA", "NEW ZEALAND", "HONG KONG", "SRI LANKA", "SAUDI ARABIA",
        "COSTA RICA", "PUERTO RICO", "DOMINICAN REPUBLIC", "EL SALVADOR", "LATIN AMERICA",
        "MIDDLE EAST", "EAST AFRICA", "WEST AFRICA", "NORTH AFRICA", "CZECH REPUBLIC",
        "BOSNIA HERZEGOVINA", "NORTH MACEDONIA", "SUB ESPANOL", "AUDIO LATINO", "MULTI SUB",
        "FRENCH DUB", "GERMAN DUB", "SPANISH DUB", "HINDI DUBBED", "TAMIL DUBBED"
    )

    val LIVE_EN_BROADCASTERS: List<String> = listOf(
        // News & General EN
        "BBC", "CNN", "FOX", "FOX NEWS", "FOX SPORTS", "NBC", "CNBC", "MSNBC", "CBS", "ABC",
        "PBS", "BLOOMBERG", "SKY NEWS", "SKY ONE", "SKY MAX", "SKY ATLANTIC", "SKY SHOWCASE",
        "SKY WITNESS", "SKY COMEDY", "SKY CRIME", "SKY DOCUMENTARIES", "SKY NATURE", "SKY ARTS",
        "ITV", "CHANNEL 4", "CHANNEL 5", "E4", "MORE4", "FILM4", "DAVE", "ALIBI", "UKTV",
        // Entertainment & Movies EN
        "HBO", "CINEMAX", "SHOWTIME", "STARZ", "AMC", "TNT", "TBS", "SYFY", "USA NETWORK",
        "FX", "FXX", "BRAVO", "PARAMOUNT", "COMEDY CENTRAL", "MTV", "VH1", "LIFETIME",
        "HALLMARK", "AXN", "WARNER TV", "UNIVERSAL", "SKY CINEMA", "HITS MOVIES",
        "ROCK ENTERTAINMENT", "ROCK ACTION", "SONY CHANNEL", "CRIME+INVESTIGATION",
        // Documentary & Lifestyle EN
        "DISCOVERY", "NATIONAL GEOGRAPHIC", "NAT GEO", "HISTORY", "ANIMAL PLANET", "TLC",
        "HGTV", "FOOD NETWORK", "TRAVEL CHANNEL", "SCIENCE CHANNEL", "SMITHSONIAN",
        "BBC EARTH", "LOVE NATURE", "INVESTIGATION DISCOVERY", "CURIOSITY",
        // Kids EN
        "DISNEY", "NICKELODEON", "NICK JR", "CARTOON NETWORK", "BOOMERANG", "CBEEBIES",
        "CBBC", "BABY TV", "DREAMWORKS", "CARTOONITO", "MOONBUG",
        // Sports EN
        "ESPN", "SKY SPORTS", "TNT SPORTS", "BT SPORT", "PREMIER SPORTS", "DAZN", "BEIN SPORTS",
        "SPOTV", "EUROSPORT", "NFL", "NBA", "MLB", "NHL", "UFC", "WWE", "PPV", "FORMULA 1", "F1",
        "MOTOGP", "MOTO GP", "PREMIER LEAGUE", "EPL", "CHAMPIONS LEAGUE", "MLS", "PEACOCK",
        "TENNIS CHANNEL", "GOLF CHANNEL", "CBS SPORTS", "NBC SPORTS", "FS1", "FS2", "SEC NETWORK",
        "BIG TEN", "WWE NETWORK", "NFL NETWORK", "NBA TV", "MLB NETWORK",
        // Local ID & MY Broadcasters
        "ASTRO", "SUPERSPORT", "VIDIO", "VISION+", "MOLA", "CHAMPIONS TV", "MOJI", "SCTV",
        "RCTI", "MNCTV", "GTV", "INEWS", "INDOSIAR", "TRANS TV", "TRANS7", "TRANS 7", "ANTV",
        "TVONE", "METRO TV", "KOMPAS TV", "NET TV", "TVRI", "RTM", "TV3", "UNIFI", "HYPPTV"
    )

    val VOD_SERIES_EN_CATALOG_KEYWORDS: List<String> = listOf(
        "NETFLIX", "AMAZON", "PRIME VIDEO", "APPLE TV", "DISNEY+", "DISNEY PLUS", "HBO", "MAX",
        "HULU", "PARAMOUNT+", "PEACOCK", "SHOWTIME", "STARZ", "MARVEL", "PIXAR", "HOLLYWOOD",
        "BOX OFFICE", "TOP MOVIES", "NEW RELEASES", "LATEST MOVIES", "RECENTLY ADDED",
        "4K MOVIES", "UHD MOVIES", "4K UHD", "4K SERIES", "UHD SERIES",
        "ACTION", "ADVENTURE", "ANIMATION", "BIOGRAPHY", "COMEDY", "CRIME", "DOCUMENTARY",
        "DRAMA", "FAMILY", "FANTASY", "HISTORY", "HORROR", "KIDS", "MUSIC", "MUSICAL",
        "MYSTERY", "ROMANCE", "SCI-FI", "SCIFI", "THRILLER", "WAR", "WESTERN", "STAND UP",
        "STAND-UP", "CONCERT", "REALITY", "TRUE CRIME", "BIOSKOP", "SINETRON", "FTV", "VIDIO", "ASTRO"
    )

    private val NON_ALNUM_REGEX = Regex("[^A-Z0-9+]+")
    private val NON_LATIN_SCRIPT_REGEX = Regex("[\u0600-\u06FF\u0400-\u04FF\u0900-\u0D7F\u0E00-\u0E7F\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF]")

    private fun tokenize(text: String): List<String> =
        text.uppercase().split(NON_ALNUM_REGEX).filter { it.isNotBlank() }

    private fun findPhrase(upper: String, phrases: List<String>): String? {
        for (phrase in phrases) {
            val pattern = Regex("(?<![A-Z0-9])${Regex.escape(phrase)}(?![A-Z0-9])")
            if (pattern.containsMatchIn(upper)) return phrase
        }
        return null
    }

    fun isAdultText(name: String): Boolean {
        val upper = name.uppercase()
        if (findPhrase(upper, ADULT_KEYWORDS) != null) return true
        val tokens = tokenize(name)
        return tokens.any { it in ADULT_TOKENS }
    }

    fun findForeignRegion(name: String): String? {
        if (NON_LATIN_SCRIPT_REGEX.containsMatchIn(name)) return "NON-LATIN"
        val upper = name.uppercase()
        val phrase = findPhrase(upper, FOREIGN_REGION_PHRASES)
        if (phrase != null) return phrase
        val tokens = tokenize(name)
        return tokens.firstOrNull { it in FOREIGN_REGION_TOKENS }
    }

    fun findAllowedRegion(name: String): String? {
        val upper = name.uppercase()
        val phrase = findPhrase(upper, ALLOWED_REGION_PHRASES)
        if (phrase != null) return phrase
        val tokens = tokenize(name)
        return tokens.firstOrNull { it in ALLOWED_REGION_TOKENS }
    }

    fun findEnOrIdLang(name: String): String? {
        val upper = name.uppercase()
        val phrase = findPhrase(upper, EN_ID_LANG_PHRASES)
        if (phrase != null) return phrase
        val tokens = tokenize(name)
        return tokens.firstOrNull { it in EN_ID_LANG_TOKENS }
    }

    fun evaluateLiveCategory(
        name: String,
        includeAdult: Boolean = true
    ): CategoryFilterDecision {
        if (isAdultText(name)) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = includeAdult,
                isAdult = true,
                badge = FilterBadge.ADULT,
                reason = if (includeAdult) "Adult otomatis ditarik" else "Adult disembunyikan"
            )
        }

        val foreign = findForeignRegion(name)
        if (foreign != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = false,
                isAdult = false,
                badge = FilterBadge.BLOCKED_FOREIGN,
                reason = "Diblokir region asing: $foreign"
            )
        }

        val region = findAllowedRegion(name)
        if (region != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.TARGET_REGION,
                reason = "Region target: $region"
            )
        }

        val lang = findEnOrIdLang(name)
        if (lang != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.LANG_EN_ID,
                reason = "Bahasa target: $lang"
            )
        }

        val upper = name.uppercase()
        val broadcaster = findPhrase(upper, LIVE_EN_BROADCASTERS)
        if (broadcaster != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.BROADCASTER_EN,
                reason = "Broadcaster EN: $broadcaster"
            )
        }

        if (upper.contains("24/7")) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.BROADCASTER_EN,
                reason = "Channel 24/7 EN"
            )
        }

        return CategoryFilterDecision(
            categoryName = name,
            matched = false,
            isAdult = false,
            badge = FilterBadge.UNMATCHED,
            reason = "Di luar 4 negara & daftar broadcaster EN"
        )
    }

    fun evaluateVodOrSeriesCategory(
        name: String,
        includeAdult: Boolean = true,
        strictTagOnly: Boolean = false
    ): CategoryFilterDecision {
        if (isAdultText(name)) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = includeAdult,
                isAdult = true,
                badge = FilterBadge.ADULT,
                reason = if (includeAdult) "Adult ditarik tanpa batas negara" else "Adult disembunyikan"
            )
        }

        val foreign = findForeignRegion(name)
        if (foreign != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = false,
                isAdult = false,
                badge = FilterBadge.BLOCKED_FOREIGN,
                reason = "Diblokir region/bahasa asing: $foreign"
            )
        }

        val region = findAllowedRegion(name)
        if (region != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.TARGET_REGION,
                reason = "Region target: $region"
            )
        }

        val lang = findEnOrIdLang(name)
        if (lang != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.LANG_EN_ID,
                reason = "Bahasa EN/ID: $lang"
            )
        }

        if (strictTagOnly) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = false,
                isAdult = false,
                badge = FilterBadge.UNMATCHED,
                reason = "Mode Super Ketat: tanpa tag UK/US/ID/MY/EN"
            )
        }

        val upper = name.uppercase()
        val catalogHit = findPhrase(upper, VOD_SERIES_EN_CATALOG_KEYWORDS)
        if (catalogHit != null) {
            return CategoryFilterDecision(
                categoryName = name,
                matched = true,
                isAdult = false,
                badge = FilterBadge.EN_CATALOG,
                reason = "Katalog EN/ID: $catalogHit"
            )
        }

        return CategoryFilterDecision(
            categoryName = name,
            matched = false,
            isAdult = false,
            badge = FilterBadge.UNMATCHED,
            reason = "Tidak cocok UK/US/ID/MY atau katalog EN/ID"
        )
    }

    fun evaluate(
        kind: MediaKind,
        name: String,
        includeAdult: Boolean = true,
        strictVodTagOnly: Boolean = false
    ): CategoryFilterDecision = when (kind) {
        MediaKind.LIVE -> evaluateLiveCategory(name, includeAdult)
        MediaKind.VOD, MediaKind.SERIES -> evaluateVodOrSeriesCategory(name, includeAdult, strictVodTagOnly)
    }

    fun isAllowedVodOrSeriesTitle(title: String, categoryIsAdult: Boolean): Boolean {
        if (categoryIsAdult || isAdultText(title)) return true
        return findForeignRegion(title) == null
    }

    fun auditAdultCategories(entries: List<PlaylistEntry>): AdultAuditReport {
        var total = 0
        var safeCount = 0
        val adultItems = mutableListOf<AdultAuditItem>()

        for (entry in entries) {
            for (kind in MediaKind.entries) {
                val cats = entry.categoriesFor(kind)
                if (cats.isNoneOnly()) continue
                for (cat in cats) {
                    if (cat == PlaylistEntry.NONE_MARKER || cat.isBlank()) continue
                    total++
                    if (isAdultText(cat)) {
                        adultItems.add(
                            AdultAuditItem(
                                slotName = entry.name,
                                mediaKind = kind,
                                categoryName = cat,
                                filteredForUserRole = true
                            )
                        )
                    } else {
                        safeCount++
                    }
                }
            }
        }

        return AdultAuditReport(
            totalActiveCategories = total,
            adultCategoriesBlockedForUser = adultItems,
            safeCategoriesVisibleToUser = safeCount
        )
    }
}
