// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/**
 * Prepares a radio host's script or track announcement for speech synthesis so stylized artist
 * names ("SZA", "XXXTentacion", "6LACK", "deadmau5", "A$AP Rocky", "Chappell Roan", "Laufey"),
 * leetspeak song titles ("Wi$h Li$t", "FE!N", "P!nk"), Roman numerals ("Pt. II"), and catalogue
 * clutter ("(Official Video)", "feat.") are pronounced the way a real human radio DJ says them.
 */
object RadioPronunciation {

  /**
   * Returns [text] rewritten for natural text-to-speech pronunciation while preserving sentence
   * structure and prosody.
   */
  fun spoken(text: String): String {
    if (text.isBlank()) return text
    var s = text.trim()

    // 1. Strip video/catalogue clutter tags in parentheses or brackets that a radio host never says.
    s = CLUTTER_TAGS.replace(s, "")

    // 2. Smooth parenthetical credits like "(feat. SZA)" or "(with Kendrick Lamar)" into natural clauses.
    s = PAREN_FEAT.replace(s) { m -> ", featuring ${m.groupValues[1].trim()}," }
    s = PAREN_WITH.replace(s) { m -> ", with ${m.groupValues[1].trim()}," }

    // 3. Apply exact phrase & artist/title lexicon before general symbol rules.
    for ((pattern, spoken) in LEXICON) {
      s = pattern.replace(s, spoken)
    }

    // 4. General leetspeak & stylized symbol rules inside or adjacent to words:
    // "$ign" -> "Sign"
    s = DOLLAR_SIGN_WORD.replace(s) { m ->
      val first = m.value.first()
      if (first.isUpperCase()) "Sign" else "sign"
    }
    // Trailing "$$" after letters ("Bada$$" -> "Badass")
    s = DOUBLE_DOLLAR_SUFFIX.replace(s) { m ->
      if (m.groupValues[1].first().isUpperCase()) "${m.groupValues[1]}SS" else "${m.groupValues[1]}ss"
    }
    // "$" between letters ("Wi$h" -> "Wish", "Li$t" -> "List", "Ke$ha" -> "Kesha", "CA$H" -> "CASH")
    s = DOLLAR_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      val ch = if (prev.first().isUpperCase() && next.first().isUpperCase()) "S" else "s"
      "$prev$ch$next"
    }
    // "$" at the end of a word after letters ("Boy$" -> "Boys", "Dolla$" -> "Dollas")
    s = DOLLAR_SUFFIX.replace(s) { m ->
      val prev = m.groupValues[1]
      val ch = if (prev.first().isUpperCase()) "S" else "s"
      "$prev$ch"
    }
    // "$" at the start of a word before 2+ letters ("$uicide" -> "Suicide", "$not" -> "Snot", "$hort" -> "Short")
    // Leaves currency like "$5" or "$100" untouched because those are followed by digits.
    s = DOLLAR_PREFIX.replace(s) { m -> "${m.groupValues[1]}S" }

    // "!" inside a word between letters ("P!nk" -> "Pink", "Sh!t" -> "Shit")
    s = EXCLAIM_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      val ch = if (prev.first().isUpperCase() && next.first().isUpperCase()) "I" else "i"
      "$prev$ch$next"
    }
    // "@" inside a word between letters ("Br@nd" -> "Brand")
    s = AT_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      val ch = if (prev.first().isUpperCase() && next.first().isUpperCase()) "A" else "a"
      "$prev$ch$next"
    }

    // Digits used as letters inside words ("B0RNS" -> "BORNS", "FR33" -> "FREE", "F4KE" -> "FAKE")
    s = ZERO_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      "$prev${if (prev.first().isUpperCase() && next.first().isUpperCase()) "O" else "o"}$next"
    }
    s = THREE_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      "$prev${if (prev.first().isUpperCase() && next.first().isUpperCase()) "E" else "e"}$next"
    }
    s = FOUR_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      "$prev${if (prev.first().isUpperCase() && next.first().isUpperCase()) "A" else "a"}$next"
    }
    s = ONE_IN_WORD.replace(s) { m ->
      val prev = m.groupValues[1]
      val next = m.groupValues[2]
      "$prev${if (prev.first().isUpperCase() && next.first().isUpperCase()) "I" else "i"}$next"
    }

    // 5. Music abbreviations, Roman numerals, and connectors.
    s = FEAT_ABBR.replace(s, "featuring ")
    s = WITH_SLASH.replace(s, "with ")
    s = VS_ABBR.replace(s, "versus ")
    s = PART_ROMAN.replace(s) { m -> "Part ${romanToArabic(m.groupValues[1])}" }
    s = VOL_ROMAN.replace(s) { m -> "Volume ${romanToArabic(m.groupValues[1])}" }
    s = PART_NUM.replace(s) { m -> "Part ${m.groupValues[1]}" }
    s = VOL_NUM.replace(s) { m -> "Volume ${m.groupValues[1]}" }
    s = NO_NUM.replace(s) { m -> "Number ${m.groupValues[1]}" }
    s = SAINT_ABBR.replace(s, "Saint ")
    s = MOUNT_ABBR.replace(s, "Mount ")
    s = MR_ABBR.replace(s, "Mister ")
    s = MRS_ABBR.replace(s, "Missus ")
    s = MS_ABBR.replace(s, "Miz ")
    s = DR_ABBR.replace(s, "Doctor ")
    s = JR_ABBR.replace(s, "Junior")
    s = SR_ABBR.replace(s, "Senior")
    s = R_AND_B.replace(s, "R and B")
    s = D_AND_B.replace(s, "Drum and Bass")
    s = TWENTY_FOUR_SEVEN.replace(s, "twenty-four seven")
    s = DEGREES_SYMBOL.replace(s) { m -> "${m.groupValues[1]} degrees" }
    s = PLUS_THE.replace(s) { m -> "${m.groupValues[1]} and ${m.groupValues[2]}" }
    s = SPACED_AMPERSAND.replace(s, " and ")

    // 6. Convert all-caps words of 4+ letters that contain a vowel into Title Case ("WISH LIST" -> "Wish List",
    // "SICKO MODE" -> "Sicko Mode") so TTS engines never spell them out as acronyms.
    s = ALL_CAPS_WORD.replace(s) { m ->
      val word = m.value
      if (word in KEEP_ALL_CAPS || !HAS_VOWEL.containsMatchIn(word)) word
      else word.lowercase().replaceFirstChar(Char::uppercaseChar)
    }

    // 7. Tidy quotation marks and double spaces/commas left by tag removal.
    s = s.replace("“", "").replace("”", "").replace("\"", "")
    s = MULTI_COMMA.replace(s, ",")
    s = SPACE_BEFORE_PUNCT.replace(s, "$1")
    s = MULTI_SPACE.replace(s, " ").trim()
    return s
  }

  private fun romanToArabic(roman: String): String =
    when (roman.uppercase()) {
      "I" -> "1"
      "II" -> "2"
      "III" -> "3"
      "IV" -> "4"
      "V" -> "5"
      "VI" -> "6"
      "VII" -> "7"
      "VIII" -> "8"
      "IX" -> "9"
      "X" -> "10"
      else -> roman
    }

  private val CLUTTER_TAGS =
    Regex(
      """\s*[\(\[]\s*(?:official\s+(?:music\s+)?video|official\s+audio|official\s+lyric\s+video|lyric\s+video|lyrics|official\s+visualizer|visualizer|audio|performance\s+video|live\s+performance|explicit|clean|hd|4k|hq)\s*[\)\]]""",
      RegexOption.IGNORE_CASE,
    )

  private val PAREN_FEAT =
    Regex("""\(\s*(?:feat\.?|ft\.?|featuring)\s+([^\)]+)\)""", RegexOption.IGNORE_CASE)

  private val PAREN_WITH =
    Regex("""\(\s*with\s+([^\)]+)\)""", RegexOption.IGNORE_CASE)

  private val DOLLAR_SIGN_WORD = Regex("""(?<=^|\s)[💲$]ign(?=\b|['’]s\b)""", RegexOption.IGNORE_CASE)
  private val DOUBLE_DOLLAR_SUFFIX = Regex("""(\p{L})[$][$](?=\b|['’]s\b)""")
  private val DOLLAR_IN_WORD = Regex("""(\p{L})[$](?=\p{L})(\p{L})""")
  private val DOLLAR_SUFFIX = Regex("""(\p{L})[$](?=\b|['’]s\b)""")
  private val DOLLAR_PREFIX = Regex("""(^|[\s\(\["“])[$](?=\p{L}{2,})""")

  private val EXCLAIM_IN_WORD = Regex("""(\p{L})!(\p{L})""")
  private val AT_IN_WORD = Regex("""(\p{L})@(\p{L})""")
  private val ZERO_IN_WORD = Regex("""(\p{L})0(\p{L})""")
  private val THREE_IN_WORD = Regex("""(\p{L})3(\p{L})""")
  private val FOUR_IN_WORD = Regex("""(\p{L})4(\p{L})""")
  private val ONE_IN_WORD = Regex("""(\p{L})1(\p{L})""")

  private val FEAT_ABBR = Regex("""\b(?:feat|ft)\.?\s+""", RegexOption.IGNORE_CASE)
  private val WITH_SLASH = Regex("""\bw/\s*""", RegexOption.IGNORE_CASE)
  private val VS_ABBR = Regex("""\bvs\.?\s+""", RegexOption.IGNORE_CASE)
  private val PART_ROMAN = Regex("""\b(?:Pt|Part)\.?\s+(I|II|III|IV|V|VI|VII|VIII|IX|X)\b""", RegexOption.IGNORE_CASE)
  private val VOL_ROMAN = Regex("""\b(?:Vol|Volume)\.?\s+(I|II|III|IV|V|VI|VII|VIII|IX|X)\b""", RegexOption.IGNORE_CASE)
  private val PART_NUM = Regex("""\bPt\.?\s*(\d+)\b""", RegexOption.IGNORE_CASE)
  private val VOL_NUM = Regex("""\bVol\.?\s*(\d+)\b""", RegexOption.IGNORE_CASE)
  private val NO_NUM = Regex("""\bNo\.\s*(\d+)\b""", RegexOption.IGNORE_CASE)
  private val SAINT_ABBR = Regex("""\bSt\.\s+(?=[A-Z])""")
  private val MOUNT_ABBR = Regex("""\bMt\.\s+(?=[A-Z])""")
  private val MR_ABBR = Regex("""\bMr\.\s+""")
  private val MRS_ABBR = Regex("""\bMrs\.\s+""")
  private val MS_ABBR = Regex("""\bMs\.\s+""")
  private val DR_ABBR = Regex("""\bDr\.\s+""")
  private val JR_ABBR = Regex("""\bJr\.?(?=\s|$|,)""")
  private val SR_ABBR = Regex("""\bSr\.?(?=\s|$|,)""")
  private val R_AND_B = Regex("""\bR&B\b""", RegexOption.IGNORE_CASE)
  private val D_AND_B = Regex("""\b(?:D&B|DnB)\b""", RegexOption.IGNORE_CASE)
  private val TWENTY_FOUR_SEVEN = Regex("""\b24/7\b""")
  private val DEGREES_SYMBOL = Regex("""(\d+)\s*°""")
  private val PLUS_THE = Regex("""\b(Florence|Dan|Mike)\s*\+\s*(The\s+Machine|Shay|The\s+Mechanics)\b""", RegexOption.IGNORE_CASE)
  private val SPACED_AMPERSAND = Regex("""\s+&\s+""")

  private val ALL_CAPS_WORD = Regex("""\b[A-Z]{3,}\b""")
  private val HAS_VOWEL = Regex("""[AEIOUY]""")
  private val KEEP_ALL_CAPS = setOf("NASA", "NATO", "YMCA", "LMFAO", "ACDC", "INXS", "MGMT", "MNEK", "NOFX", "NWA", "NERD", "AFI", "ELO", "OMD", "SOS", "USA", "VIP", "DNA", "GTA", "NBA")

  private val MULTI_COMMA = Regex(""",\s*,+""")
  private val SPACE_BEFORE_PUNCT = Regex("""\s+([,.;?!])""")
  private val MULTI_SPACE = Regex("""\s{2,}""")

  private fun wordRule(pattern: String, replacement: String, ignoreCase: Boolean = true): Pair<Regex, String> =
    Regex(pattern, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()) to replacement

  /**
   * Artist, stage-name, and song-title pronunciations where standard English grapheme-to-phoneme
   * rules fail or spell out letters.
   */
  private val LEXICON: List<Pair<Regex, String>> =
    listOf(
      // Daylight brand & radio initialisms
      wordRule("""\bdaylight\.fm\b""", "daylight FM"),
      wordRule("""\bdaylight\s+fm\b""", "daylight FM"),
      wordRule("""\bEDM\b""", "E D M"),
      wordRule("""\bDJ\b""", "D J"),

      // Stylized $-names and symbols
      wordRule("""\bWi[$]h\s+Li[$]t\b""", "Wish List"),
      wordRule("""\bWi[$]hli[$]t\b""", "Wishlist"),
      wordRule("""\bTy\s+Dolla\s+[$]ign\b""", "Ty Dolla Sign"),
      wordRule("""\bA[$]AP\b""", "A-Sap"),
      wordRule("""\bASAP\s+(Rocky|Ferg|Mob|Nast|Twelvyy|Ant)\b""", "A-Sap $1"),
      wordRule("""\bKe[$]ha\b""", "Kesha"),
      wordRule("""[$]uicideboy[$]""", "Suicideboys"),
      wordRule("""[$]NOT\b""", "Snot"),
      wordRule("""\bJoey\s+Bada[$][$]""", "Joey Badass"),
      wordRule("""\bCurren[$]y\b""", "Currency"),
      wordRule("""\bTravi[$]\s+Scott\b""", "Travis Scott"),
      wordRule("""\bToo\s+[$]hort\b""", "Too Short"),
      wordRule("""\bMa[$]e\b""", "Mase"),
      wordRule("""\bbbno[$]""", "Baby No Money"),
      wordRule("""\bP!nk\b""", "Pink"),
      wordRule("""\bPanic!\s+at\s+the\s+Disco\b""", "Panic at the Disco"),
      wordRule("""\bFE!N\b""", "Feen"),
      wordRule("""\b3OH!3\b""", "Three Oh Three"),

      // Hip-Hop / R&B stage names & initialisms
      wordRule("""\bXXXTentacion\b""", "Ex Ex Ex Tentah-see-ohn"),
      wordRule("""\bSZA\b""", "Sizza"),
      wordRule("""\bRZA\b""", "Rizza"),
      wordRule("""\bGZA\b""", "Jizza"),
      wordRule("""\b6LACK\b""", "Black"),
      wordRule("""\b2Pac\b""", "Tupac"),
      wordRule("""\b2\s+Chainz\b""", "Two Chainz"),
      wordRule("""\b50\s+Cent\b""", "Fifty Cent"),
      wordRule("""\bE-40\b""", "E Forty"),
      wordRule("""\bTech\s+N9ne\b""", "Tech Nine"),
      wordRule("""\bAndr[ée]\s+3000\b""", "Andre Three Thousand"),
      wordRule("""\bPARTYNEXTDOOR\b""", "Party Next Door"),
      wordRule("""\bJPEGMAFIA\b""", "J-Peg-Mafia"),
      wordRule("""\bMF\s+DOOM\b""", "M F Doom"),
      wordRule("""\bRun-D\.?M\.?C\.?\b""", "Run D M C"),
      wordRule("""\bN\.W\.A\.?\b""", "N W A"),
      wordRule("""\bN\.E\.R\.D\.?\b""", "N E R D"),
      wordRule("""\bUGK\b""", "U G K"),
      wordRule("""\bDMX\b""", "D M X"),
      wordRule("""\bJID\b""", "J I D"),
      wordRule("""\bYNW\s+Melly\b""", "Y N W Melly"),
      wordRule("""\bNBA\s+YoungBoy\b""", "N B A YoungBoy"),
      wordRule("""\bPNB\s+Rock\b""", "P N B Rock"),
      wordRule("""\bTLC\b""", "T L C"),
      wordRule("""\bSWV\b""", "S W V"),
      wordRule("""\bd4vd\b""", "David"),

      // Electronic / Indie / Rock / Pop stylized names
      wordRule("""\bdeadmau5\b""", "deadmouse"),
      wordRule("""\bCHVRCHES\b""", "Churches"),
      wordRule("""\bPVRIS\b""", "Paris"),
      wordRule("""\bALVVAYS\b""", "Always"),
      wordRule("""\bdvsn\b""", "Division"),
      wordRule("""\bMSTRKRFT\b""", "Masterkraft"),
      wordRule("""\bSBTRKT\b""", "Subtract"),
      wordRule("""\bSTRFKR\b""", "Starfucker"),
      wordRule("""\bSVDDEN\s+DEATH\b""", "Sudden Death"),
      wordRule("""\bBLK\s+ODYSSY\b""", "Black Odyssey"),
      wordRule("""\bMNEK\b""", "M N E K"),
      wordRule("""\bMGMT\b""", "M G M T"),
      wordRule("""\bAC/DC\b""", "A C D C"),
      wordRule("""\bINXS\b""", "In Excess"),
      wordRule("""\bR\.E\.M\.?\b""", "R E M"),
      wordRule("""\bLMFAO\b""", "L M F A O"),
      wordRule("""\bY\.?M\.?C\.?A\.?\b""", "Y M C A"),
      wordRule("""\bNOFX\b""", "No F X"),
      wordRule("""\bAFI\b""", "A F I"),
      wordRule("""\bM83\b""", "M Eighty-Three"),
      wordRule("""\bUB40\b""", "U B Forty"),
      wordRule("""\bU2\b""", "U Two"),
      wordRule("""\bblink-182\b""", "Blink One Eighty-Two"),
      wordRule("""\bSum\s+41\b""", "Sum Forty-One"),
      wordRule("""\b100\s+gecs\b""", "One Hundred Geks"),
      wordRule("""\bCharli\s+xcx\b""", "Charlie X C X"),

      // Global / Indie / Hard-to-pronounce artist names
      wordRule("""\bLaufey\b""", "Lay-vay"),
      wordRule("""\bSade\b""", "Shah-day"),
      wordRule("""\bBon\s+Iver\b""", "Bohn Ee-vair"),
      wordRule("""\bChappell\s+Roan\b""", "Chapel Roan"),
      wordRule("""\bbeabadoobee\b""", "Bee-buh-doo-bee"),
      wordRule("""\bKhruangbin\b""", "Krung-bin"),
      wordRule("""\bStromae\b""", "Stro-my"),
      wordRule("""\bRosal[íi]a\b""", "Roh-sah-lee-ah"),
      wordRule("""\bM[åa]neskin\b""", "Mah-neh-skin"),
      wordRule("""\bBj[öo]rk\b""", "Byork"),
      wordRule("""\bSigur\s+R[óo]s\b""", "See-gur Rohs"),
      wordRule("""\bR[öo]yksopp\b""", "Royk-sop"),
      wordRule("""\bTove\s+Lo\b""", "Too-veh Loo"),
      wordRule("""\bSufjan\s+Stevens\b""", "Soof-yahn Stevens"),
      wordRule("""\bLynyrd\s+Skynyrd\b""", "Leonard Skinnerd"),
      wordRule("""\bHAIM\b""", "Hyme"),
      wordRule("""\byeule\b""", "Yool"),
      wordRule("""\baespa\b""", "Espa"),
      wordRule("""\bLE\s+SSERAFIM\b""", "Le Serafim"),
      wordRule("""\(G\)I-DLE""", "G-Idle"),
      wordRule("""\bBTS\b""", "B T S"),
    )
}
