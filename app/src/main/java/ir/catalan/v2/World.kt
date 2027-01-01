package ir.catalan.v2

class Country(val code: String, val fa: String, val en: String, val lat: Float, val lon: Float) {
    val flag = code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
    val codeRegex = Regex("(^|[^A-Za-z])$code([^A-Za-z]|$)")
}
val countries = listOf("US,آمریکا,united states,39,-98", "DE,آلمان,germany,51,10", "CA,کانادا,canada,56,-106",
    "GB,انگلستان,united kingdom,54,-2", "SG,سنگاپور,singapore,1,104", "NL,هلند,netherlands,52,5", "FR,فرانسه,france,46,2",
    "TR,ترکیه,turkey,39,35", "AE,امارات,emirates,24,54", "FI,فنلاند,finland,62,26", "SE,سوئد,sweden,62,15",
    "CH,سوئیس,switzerland,47,8", "AT,اتریش,austria,47,14", "PL,لهستان,poland,52,19", "IT,ایتالیا,italy,42,12",
    "ES,اسپانیا,spain,40,-4", "RU,روسیه,russia,56,38", "JP,ژاپن,japan,36,138", "IN,هند,india,21,79",
    "HK,هنگ‌کنگ,hong kong,22,114", "AM,ارمنستان,armenia,40,45", "AU,استرالیا,australia,-25,134")
    .map { it.split(",").let { p -> Country(p[0], p[1], p[2], p[3].toFloat(), p[4].toFloat()) } }

// نتیجهٔ هر نام یک بار حساب می‌شود، چون لیست مرتب دوباره ساخته می‌شود
private val found = HashMap<String, Country?>()
fun countryOf(name: String): Country? = if (name in found) found[name] else countries.firstOrNull {
    it.flag in name || it.fa in name || name.contains(it.en, true) || it.codeRegex.containsMatchIn(name)
}.also { found[name] = it }

