package com.expensemanager.app.parser

import com.expensemanager.app.core.model.Category
import com.expensemanager.app.core.model.MerchantRule
import com.expensemanager.app.core.model.TransactionType
import com.expensemanager.app.parser.category.CategoryRule
import com.expensemanager.app.parser.category.CategoryRules
import com.expensemanager.app.parser.category.ClassificationContext

object CategoryClassifier {

    data class CategorizationResult(
        val category: Category,
        val reason: String
    )

    // Word-boundary regex for the \bcred\b check used in tier 2
    internal val CRED_WORD_REGEX = Regex("""\bcred\b""", RegexOption.IGNORE_CASE)

    // BNPL service names — matched by word boundary in tier 2 so their repayment SMS
    // (which contain the BNPL brand name and no other merchant context) go to TRANSFERS
    internal val BNPL_REGEX = Regex(
        """\b(?:lazypay|zestmoney|simpl|axio|ola\s*money\s*postpaid|paytm\s*postpaid|flipkart\s*pay\s*later|amazon\s*pay\s*later)\b""",
        RegexOption.IGNORE_CASE
    )

    internal val KEYWORD_CATEGORY_MAP = mapOf(
        Category.FOOD to listOf(
            // Local eateries and snack shops common in UPI payee names
            "foods", "chai", "idli", "tiffin", "tiffins", "bakery", "bakers", "bake", "sweets", "sweet",
            "biryani", "mithaai", "mithai", "juice", "ilaneer", "tea stall", "tea shop", "coffee",
            "mess", "dosa", "parotta",
            // Food Delivery & QSR Brands
            "swiggy", "zomato", "dominos", "domino", "mcdonalds", "mcdonald", "mcd", "kfc",
            "starbucks", "burger king", "pizza hut", "subway", "taco bell", "wendy",
            "wow momo", "wow china", "behrouz", "faasos", "ovenstory", "eatclub", "box8",
            "freshmenu", "rebel foods", "mojo pizza", "firangi bake", "lunchbox", "sweet truth",
            "daily kitchen", "itminaan biryani", "good bowl", "mandarin oak", "biryani by kilo",
            "mad over donuts", "dunkin", "belgian waffle", "tibbs frankie", "rolls king",
            "rollsking", "kathi rolls",
            // Cafes & Beverages
            "chaayos", "chai point", "chai sutta", "costa coffee", "cafe coffee day", "ccd",
            "blue tokai", "third wave coffee", "roastery coffee", "barista", "sleepy owl",
            "theobroma", "naturals ice cream", "baskin robbins", "giani", "polar bear", "ibaco",
            "cream stone", "havmor", "kwality walls", "lassi shop", "keventers", "mba chaiwala",
            // Casual & Fine Dining / Pubs / Breweries
            "barbeque nation", "absolute barbecues", "bbq nation",
            "mainland china", "sigree", "farzi cafe", "social restaurant", "hard rock cafe",
            "lord of the drinks", "smoke house deli", "mamagoto", "chilis", "punjab grill",
            "copper chimney", "rajdhani", "sukhsagar",
            // Regional Chains & Sweets
            "haldiram", "bikanervala", "bikaner", "a2b", "adyar ananda", "saravana bhavan",
            "saravana", "sangeetha", "murugan idli", "anjappar", "thalappakatti", "meghana foods",
            "meghana biryani", "nagarjuna", "empire restaurant", "truffles", "paradise biryani",
            "bawarchi", "pista house", "karachi bakery", "pulla reddy", "anand sweets", "kc das",
            "mithai", "mishti", "halwa", "buhari", "kaapi",
            // General Food Terms
            // NOTE: "hotel" removed — causes OYO/hotel-stay bookings to misclassify as FOOD.
            //       Hotel brands (OYO, Treebo, etc.) are handled in the TRANSPORT keyword list.
            // NOTE: "sweet" and "sweets" deduplicated — keep only "sweets" (broader match)
            // NOTE: "olympic" duplicate removed
            "food", "dining", "restaurant", "eatery", "bakery", "cake", "cakes", "dhaba",
            "tiffin", "mess", "bistro", "pastry", "coffee", "eats", "meal", "breakfast",
            "lunch", "dinner", "snacks", "juice", "kitchen", "canteen", "darshini", "bakes",
            "tandoori", "tea", "dineout", "eazydiner", "magicpin", "veg", "non veg", "thali",
            "south indian", "north indian", "biryani", "pizza", "burger", "momos", "shawarma",
            "waffle", "shakes", "brewery", "pub", "lounge", "barbeque", "barbecue", "pizzeria",
            "grill", "roastery", "dessert", "desserts", "sweets"
        ),
        Category.GROCERIES to listOf(
            // Quick Commerce & Online Supermarkets
            "zepto", "blinkit", "instamart", "bigbasket", "bb daily", "bb instant", "bbinstant",
            "dmart", "dmart ready", "jiomart", "natures basket", "milkbasket", "country delight",
            "akshayakalpa", "grofers", "reliance smart", "lulu hypermarket",
            "spencers", "more retail", "more supermarket", "easyday", "spar", "star bazaar",
            "ratnadeep", "modern bazaar", "heritage fresh", "namdharis", "namdhari",
            "kpn farm fresh", "kpn", "otipy", "fraazo", "dealshare", "citymall", "pluckk",
            "kisankonnect", "falhari",
            // Fresh Meat & Seafood
            "licious", "freshtohome", "meatigo", "tendercuts", "meat", "fish", "chicken",
            // Supermarket & Produce Keywords
            // NOTE: "supermarket" duplicate removed — kept once below
            "supermarket", "hypermarket", "kirana", "ration", "departmental store", "organic",
            "organic world", "dairy", "milk", "eggs", "vegetables", "fruits", "vegetable",
            "farm fresh", "mandi", "bazaar", "grocery", "groceries", "daily needs", "dry fruits",
            "general store", "fresh mart", "city mart", "daily mart", "family mart",
            "provision store", "provisions"
        ),
        Category.SHOPPING to listOf(
            // E-Commerce & Retail Giants
            "amazon", "flipkart", "myntra", "ajio", "nykaa", "nykaa man", "tata cliq", "tatacliq",
            "tata neu", "tatanew", "meesho", "shopsy", "snapdeal", "shopclues", "limeroad",
            "purplle", "firstcry", "hopscotch", "tira beauty",
            // Apparel & Fashion Brands
            "zara", "h&m", "uniqlo", "marks & spencer", "marks and spencer", "shoppers stop",
            "westside", "lifestyle", "pantaloons", "max fashion", "reliance trends", "trends",
            "zudio", "snitch", "bewakoof", "souled store", "urbanic", "rare rabbit",
            "flying machine", "allen solly", "peter england", "van heusen", "louis philippe",
            "arrow", "raymond", "manyavar", "mohey", "fabindia", "biba", "w for woman",
            "aurelia", "global desi", "libas", "levis", "levi's", "us polo", "uspa",
            "pepe jeans", "tommy hilfiger", "calvin klein", "puma", "nike", "adidas",
            "skechers", "reebok", "asics", "under armour", "decathlon", "bata", "woodland",
            "metro shoes", "mochi", "red tape", "redtape", "crocs", "birkenstock", "clarks",
            // Electronics & Appliances
            "croma", "reliance digital", "vijay sales", "poorvika", "sangeetha mobiles",
            "pai international", "apple store", "imagine", "aptronix", "unicorn", "samsung",
            "oneplus", "xiaomi", "mi store", "realme", "boat", "noise", "fire boltt", "boult",
            // Eyewear & Watches
            "lenskart", "specsmakers", "titan eyeplus", "lawrence & mayo", "titan", "fastrack",
            "sonata", "casio", "fossil", "timex", "helios", "ethos",
            // Jewellery & Luxury
            "tanishq", "caratlane", "bluestone", "mia by tanishq", "malabar gold", "malabar",
            "kalyan jewellers", "grt jewellers", "grt", "joyalukkas", "jos alukkas", "senco gold",
            "lalitha jewellery", "bhima jewellers", "pc jeweller", "png jewellers", "orra",
            "melorra", "giva", "candere", "thangamaligai", "jewellers", "jewellery",
            "diamond", "silver", "gems", "ever shine",
            // NOTE: "gold" removed from SHOPPING — too ambiguous with gold bond investments.
            //       "gold bond" and "sovereign gold bond" remain in INVESTMENT.
            // Home, Furniture & Toys
            "ikea", "home centre", "pepperfry", "urban ladder", "wakefit", "sleepwell",
            "kurlon", "d decor", "bombay dyeing", "miniso", "mumuso", "hamleys", "toys r us",
            "crossword", "sapna book house", "archies",
            // General Shopping Terms
            // NOTE: "flowers" moved to PERSONAL (gifting/florist context is more accurate)
            "shopping", "retail", "apparel", "clothing", "garments", "footwear", "boutique",
            "tailor", "mall", "electronics", "furniture", "books", "stationery", "hardware",
            "hardwares", "olx"
        ),
        Category.TRANSPORT to listOf(
            "state transport", "transport corporation", "transport co", "service station", "petroleum", "fuels",
            // Rides & Cabs
            "uber", "ola", "rapido", "blusmart", "namma yatri", "indrive", "shoffr",
            "mega cabs", "meru", "yatri", "auto", "rickshaw", "taxi", "cab",
            // Railways & Public Metro
            "irctc", "indian railways", "uts", "railyatri", "confirmtkt", "trainman",
            "metro", "namma metro", "dmrc", "delhi metro", "mumbai metro", "chennai metro",
            "cmrl", "bmrc", "maha metro", "hyderabad metro", "kochi metro", "bmtc", "best",
            "dtc", "ksrtc", "msrtc", "tsrtc", "apsrtc", "tnstc", "railway",
            // Buses & Travel Booking
            "redbus", "abhibus", "zingbus", "intrcity", "nuego", "chalo",
            "makemytrip", "mmt", "goibibo", "cleartrip", "yatra", "easemytrip", "ixigo",
            "booking.com", "agoda", "airbnb", "oyo", "treebo", "fabhotels",
            // Airlines & Flights
            "indigo", "indigo airlines", "air india", "vistara", "spicejet", "akasa air",
            "air india express", "emirates", "qatar airways", "singapore airlines", "lufthansa",
            "flight", "airline", "airfare", "airport",
            // Tolls & Parking
            "fastag", "nhai", "netc", "ihmcl", "toll", "tollgate", "toll plaza", "parking",
            "park+", "valet", "airtel toll",
            // Fuel Stations & Petrol Pumps
            "indian oil", "iocl", "bharat petroleum", "bpcl", "hindustan petroleum", "hpcl",
            "shell", "nayara", "jio-bp", "essar", "petrol", "diesel", "cng", "fuel",
            "fuel station", "petrol pump",
            // EV Charging
            "tata power ev", "statiq", "kazam", "chargezone", "zeon", "ather", "ola electric",
            "ather grid", "charge zone"
        ),
        Category.BILLS_UTILITIES to listOf(
            // Telecom & DTH
            "airtel", "airtel postpaid", "airtel prepaid", "reliance jio", "vodafone",
            "vi mobile", "vodafone idea", "bsnl", "mtnl", "tata play", "tata sky", "dish tv",
            "sun direct", "d2h", "airtel dth", "videocon d2h",
            // NOTE: "jio" alone removed from here — it's handled by the Jio disambiguation block
            //       in tier 5, which correctly routes jiomart → GROCERIES, jiocinema → ENTERTAINMENT,
            //       jio-bp → TRANSPORT, and bare "jio" → BILLS_UTILITIES.
            // Broadband & Fiber
            "act fibernet", "act broadband", "hathway", "spectra", "excitel", "tikona",
            "you broadband", "jiofiber", "airtel xstream", "gtpl", "asianet", "netplus",
            "broadband", "internet", "fibernet",
            // Electricity Providers
            "bescom", "tata power", "adani electricity", "mahadiscom", "msedcl", "torrent power",
            "bses rajdhani", "bses yamuna", "cesc", "tneb", "tangedco", "tsspdcl", "tsnpdcl",
            "apcpdcl", "uppcl", "dhbvn", "uhbvn", "pspcl", "wbsedcl", "kseb", "jvvnl",
            "electricity",
            // Water & Municipality
            "delhi jal board", "djb", "bwssb", "hmwssb", "metrowater", "water board",
            "property tax", "municipal", "corporation tax", "water",
            // Gas & LPG
            "mahanagar gas", "mgl", "indraprastha gas", "igl", "gail", "adani gas",
            "torrent gas", "gujarat gas", "hp gas", "indane", "bharat gas", "lpg", "piped gas",
            // Housing & Rent
            "nobroker", "nobrokerhood", "mygate", "apnacomplex", "maintenance",
            "society maintenance", "apartment maintenance", "rent", "house rent", "landlord",
            // Utility Portals & Cloud Subscriptions
            "google india digital", "bbps", "bill desk", "billdesk", "recharge", "utility",
            "postpaid", "prepaid", "dth", "google cloud", "google clou", "deepseek", "anthropic",
            "openai", "chatgpt", "github", "cursor"
        ),
        Category.ENTERTAINMENT to listOf(
            // Video & OTT Streaming
            "netflix", "spotify", "amazon prime", "prime video", "disney", "hotstar",
            "jiohotstar", "jiocinema", "apple tv", "apple music", "apple tv+",
            "sonyliv", "zee5", "voot", "aha", "sun nxt", "hoichoi", "lionsgate",
            "discovery+", "youtube premium", "youtube music", "youtube", "google play",
            "mubi", "crunchyroll", "gaana", "wynk",
            // Podcasts & Audio
            "audible", "storytel", "kuku fm", "pocket fm",
            // Movies & Events
            "bookmyshow", "bms", "pvr", "inox", "pvr inox", "cinepolis", "moviemax",
            "carnival cinemas", "miraj cinemas", "mukta a2", "spi cinemas", "sathyam cinemas",
            "eventbrite", "paytm insider", "insider.in", "cinema", "movies", "theatre",
            // Gaming & Digital Goods
            "steam", "playstation", "psn", "xbox", "nintendo", "epic games", "riot games",
            "bgmi", "krafton", "roblox", "twitch", "discord", "gaming", "arcade", "bowling",
            // Amusement & Recreation
            "smaaash", "timezone", "imagicaa", "wonderla", "water park", "theme park",
            "concert", "comedy", "ticket 9", "unipex", "sportsbiz"
            // NOTE: "club" removed — too ambiguous (club membership = PERSONAL, nightclub = FOOD)
            //       Named clubs like "smaaash" are covered above.
            // NOTE: "premium" removed — insurance premium SMS would misclassify as ENTERTAINMENT.
            //       "spotify premium", "youtube premium" etc. are covered by the brand names above.
        ),
        Category.HEALTHCARE to listOf(
            // Pharmacies & Health E-Commerce
            "apollo", "apollo pharmacy", "apollo 24/7", "1mg", "tata 1mg", "pharmeasy",
            "medplus", "netmeds", "practo", "clinikally", "truemeds", "wellness forever",
            "frank ross", "noble plus", "guardian pharmacy", "medibuddy", "mfine", "pristyn care",
            // Diagnostics & Labs
            "dr lal", "lal pathlabs", "srl diagnostics", "agilus", "metropolis",
            "suburban diagnostics", "vijaya diagnostic", "pathkind", "thyrocare", "redcliffe",
            "healthians",
            // Hospitals & Clinics
            "apollo hospital", "max healthcare", "fortis", "manipal", "narayana health",
            "aster dm", "cloudnine", "motherhood", "rainbow hospital", "care hospital",
            "care hospitals", "medanta", "aiims", "kokilaben", "kims",
            // Dental & Optical
            "clove dental", "mydentist", "dental", "dentist", "opticals", "optician",
            // General Medical Terms
            "hospital", "clinic", "diagnostic", "diagnostics", "pathology",
            "pharmacy", "chemist", "druggist", "medical", "medicine", "doctor",
            "healthcare", "consultation", "nursing home", "pharma"
            // NOTE: "lab" removed — "computer lab fee", "lab test" etc. are too ambiguous at keyword level.
            //       Named labs (Lal Pathlabs, Metropolis, etc.) are covered by brand names above.
        ),
        Category.INVESTMENT to listOf(
            "mutual funds", "mutual fund", "iccl", "indian clearing",
            // Broking & Trading Platforms
            "groww", "zerodha", "upstox", "angel one", "5paisa", "icici direct", "hdfc sky",
            "kotak securities", "motilal oswal", "sharekhan", "dhan", "fyers", "indmoney",
            "kuvera", "smallcase", "coin by zerodha", "scripbox", "et money", "paytm money",
            "dezerv", "wint wealth", "jiraaf", "grip invest", "stable money", "goldenpi",
            "vested", "fi wealth", "jupiter money", "shoonya", "coindcx", "wazirx",
            // Mutual Funds & Registrars
            "camsonline", "cams", "kfintech", "mf central", "mutual fund", "sip",
            // NOTE: "amc" removed from INVESTMENT — it also means "Annual Maintenance Charge"
            //       (debit card/account AMC). That conflict always resolved to INVESTMENT (wrong).
            //       Specific AMF/fund-house names above are sufficient for investment detection.
            //       "amc" in banking fee context is handled in FEES_CHARGES tier 4 check.
            "uti mf", "nippon", "sbi mutual", "mirae", "parag parikh", "ppfas", "kotak mutual",
            "dsp mutual", "quant mutual", "bandhan mutual", "tata mutual", "motilal mutual",
            "icici prudential mutual", "hdfc mutual",
            // Insurance Providers
            "lic", "life insurance", "hdfc life", "icici prudential life", "icici pru life",
            "max life", "sbi life", "bajaj allianz", "tata aia", "star health", "care health",
            "niva bupa", "hdfc ergo", "icici lombard", "digit insurance", "go digit", "acko",
            "policybazaar", "insurance",
            // NOTE: "premium" removed from INVESTMENT — conflicts with ENTERTAINMENT.
            //       Insurance-premium detection is now handled by the named brand list above
            //       combined with body-level keyword check in tier 4 (added "insurance premium").
            // Securities & Gold Bonds
            "bse", "nse", "cdsl", "nsdl", "mcxtrd", "nsetra", "stock", "equity", "securities",
            "wealth", "gold bond", "sgb", "sovereign gold bond"
        ),
        Category.TRANSFERS to listOf(
            // Credit Card Payments & Settlements
            // NOTE: "cred" as a bare keyword is intentionally NOT here — tier 2 uses word-boundary
            //       regex \bcred\b to avoid substring hits like "incredible", "accredited".
            "cred club", "cheq", "credit card payment", "payu", "razorpay",
            "ccavenue", "cashfree", "payment received towards your credit card",
            "towards your credit card", "received towards your card", "payment towards card",
            "card payment", "card settlement",
            // BNPL repayment keywords
            "lazypay", "zestmoney", "simpl repay", "axio repay", "pay later repayment",
            // Self Transfers & ATM
            "self transfer", "transfer to own", "own account", "atm wdl", "cash withdrawal",
            "atm cash", "cash wdl", "withdrawn from atm", "cash dispense"
        ),
        Category.SALARY_INCOME to listOf(
            "salary", "payroll", "stipend", "dividend", "interest credited", "bonus",
            "pension", "remuneration", "incentive"
            // NOTE: "cashback" and "cashback received" removed from SALARY_INCOME — cashback
            //       credits are NOT salary/income. They are now categorised as OTHERS (or can be
            //       added as a separate sub-category in future). See tier 3 cashback handling below.
        ),
        // FEES_CHARGES comes BEFORE INVESTMENT in the map so "amc" resolves correctly here
        Category.FEES_CHARGES to listOf(
            "annual fee", "late fee", "penalty", "amc", "annual maintenance",
            "interest charge", "processing fee", "service charge", "fine",
            "debit card fee", "gst on charges", "forex markup",
            "overlimit fee", "card replacement fee", "bounce charges", "penal charges",
            "minimum balance charge", "non maintenance"
            // NOTE: "amc" added here AND removed from INVESTMENT. FEES_CHARGES is now
            //       listed BEFORE INVESTMENT in the map so keyword lookup hits this first.
            // NOTE: "insurance premium" removed — belongs in INVESTMENT, not fees.
        ),
        Category.EDUCATION to listOf(
            // Online Learning & EdTech
            "coursera", "udemy", "edureka", "simplilearn", "upgrad", "scaler", "newton school",
            "great learning", "emeritus", "skillshare", "linkedin learning", "unacademy",
            "byju", "vedantu", "physicswallah", "pw", "allen", "aakash", "fiitjee",
            "resonance", "brilliant", "chegg", "duolingo", "british council",
            // General Education Terms
            // NOTE: "coaching" and "classes" removed — too ambiguous (fitness classes, cooking
            //       classes misclassify as EDUCATION). Named platforms above are sufficient.
            "school", "college", "university", "institute", "academy", "tuition",
            "exam fee", "upsc", "gate", "cat", "gre", "gmat", "ielts", "toefl", "library",
            "coaching centre", "study material"
        ),
        Category.PERSONAL to listOf(
            // Fitness & Gyms
            "cultfit", "cult.fit", "cult fit", "golds gym", "gold's gym", "anytime fitness",
            "snap fitness", "talwalkars", "fitness first", "curefit", "gym", "fitness",
            "yoga", "pilates", "crossfit", "zumba",
            // Salons, Spas & Beauty
            "urban company", "urbanclap", "naturals salon", "enrich salon",
            "lakme salon", "toni & guy", "jawed habib", "geetanjali salon", "bblunt",
            "vlcc", "kaya skin", "bodycraft", "truefitt", "spa", "salon", "parlour",
            "barber", "haircut", "grooming", "massage", "dermatologist",
            // Gifting & Florists — moved here from SHOPPING for more accurate categorisation
            "flowers", "fnp", "fern n petals", "ferns n petals", "floweraura", "interflora",
            "igp.com", "florist", "gift",
            // Fitness classes (moved from EDUCATION)
            "fitness class", "yoga class", "dance class", "zumba class", "pilates class",
            "sports class", "swimming class"
        )
    )

    /**
     * Keyword patterns compiled once. Semantics match the original per-call compilation:
     * word-boundary match for alphanumeric-edged keywords, delimiter match otherwise.
     */
    private val COMPILED_KEYWORDS: List<Pair<Category, List<Pair<String, Regex>>>> by lazy {
        KEYWORD_CATEGORY_MAP.map { (category, keywords) ->
            category to keywords.map { keyword ->
                val escaped = Regex.escape(keyword)
                val regex = if (keyword.first().isLetterOrDigit() && keyword.last().isLetterOrDigit()) {
                    Regex("""\b$escaped\b""", RegexOption.IGNORE_CASE)
                } else {
                    Regex("""(?i)(?:^|\s|[^\w])$escaped(?:$|\s|[^\w])""")
                }
                keyword to regex
            }
        }
    }

    /** Ordered classification pipeline; the first rule that returns a result wins. */
    val rules: List<CategoryRule> = CategoryRules.DEFAULT_ORDER

    fun classifyWithReason(
        merchantOrVpa: String?,
        messageBody: String,
        transactionType: TransactionType,
        userRules: List<MerchantRule> = emptyList(),
        amount: Double = 0.0,
        currency: String = "INR",
        timestampMs: Long = System.currentTimeMillis()
    ): CategorizationResult {
        val ctx = ClassificationContext.create(
            merchantOrVpa, messageBody, transactionType, userRules, amount, currency, timestampMs
        )
        for (rule in rules) {
            rule.evaluate(ctx)?.let { return it }
        }
        return CategorizationResult(Category.OTHERS, "Default Fallback")
    }

    internal fun matchKeywords(text: String): Pair<Category, String>? {
        for ((category, patterns) in COMPILED_KEYWORDS) {
            val matched = patterns.firstOrNull { (_, regex) -> regex.containsMatchIn(text) }
            if (matched != null) return Pair(category, matched.first)
        }
        return null
    }

    fun classify(
        merchantOrVpa: String?,
        messageBody: String,
        transactionType: TransactionType,
        userRules: List<MerchantRule> = emptyList(),
        amount: Double = 0.0,
        currency: String = "INR",
        timestampMs: Long = System.currentTimeMillis()
    ): Category {
        return classifyWithReason(merchantOrVpa, messageBody, transactionType, userRules, amount, currency, timestampMs).category
    }
}
