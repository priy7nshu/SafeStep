package com.safestep.app

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.util.Locale

/**
 * Three languages, one app.
 *
 * English, Hindi and Bangla are the three languages the people who use
 * SafeStep actually speak, so the whole app answers in the one that was
 * chosen: the screen's words, the spoken sentences, and the words the ears
 * listen for.
 *
 * Nothing here is a translation service. The app says a small, fixed set of
 * sentences, so each one has its own line in the tables below. Anything that
 * is not in a table stays in English rather than becoming nonsense, and a
 * phone with no Hindi or Bangla voice keeps speaking English out loud even
 * while the screen is in Hindi or Bangla.
 */
object I18n {

    const val EN = "en"
    const val HI = "hi"
    const val BN = "bn"

    /** The language chosen on this phone. */
    @Volatile
    var lang: String = EN
        private set

    /**
     * False when the phone has no voice for the chosen language. The screen
     * still shows Hindi or Bangla, but the app speaks English instead of
     * reading Devanagari or Bengali letters to an English voice.
     */
    @Volatile
    var speechOk: Boolean = true

    fun load(prefs: Prefs) {
        lang = clean(prefs.getString(Prefs.LANGUAGE, EN))
    }

    /** Returns true when the language really changed. */
    fun choice(prefs: Prefs, code: String): Boolean {
        val next = clean(code)
        prefs.setString(Prefs.LANGUAGE, next)
        return use(next)
    }

    /** Switches the language without saving it. Returns true when it changed. */
    fun use(code: String): Boolean {
        val next = clean(code)
        if (next == lang) return false
        lang = next
        return true
    }

    private fun clean(code: String): String = when {
        code.startsWith(HI, true) -> HI
        code.startsWith(BN, true) -> BN
        else -> EN
    }

    /** What the microphone and the voice are asked for. */
    fun speechTag(): String = when (lang) {
        HI -> "hi-IN"
        BN -> "bn-IN"
        else -> "en-IN"
    }

    /** What OpenStreetMap is asked for, so place names come back in the same words. */
    fun apiCode(): String = lang

    /** The spoken name of the language, for the language buttons. */
    fun name(code: String): String = when (clean(code)) {
        HI -> "हिन्दी"
        BN -> "বাংলা"
        else -> "English"
    }

    // ---------------------------------------------------------
    //  Words on the screen and words out loud
    // ---------------------------------------------------------
    fun t(en: String): String = translate(en, lang)

    /** For speech: English when the phone has no voice for the chosen language. */
    fun speak(en: String): String = if (speechOk) translate(en, lang) else en

    private fun translate(en: String, forLang: String): String {
        if (forLang == EN || en.isBlank()) return en
        P[en]?.let { return if (forLang == HI) it.first else it.second }
        for (rule in R) {
            val m = rule.first.matchEntire(en) ?: continue
            return fill(if (forLang == HI) rule.second else rule.third, m)
        }
        return en
    }

    private fun fill(template: String, m: MatchResult): String {
        var out = template
        for (i in 1 until m.groupValues.size) {
            out = out.replace("{$i}", m.groupValues[i])
        }
        return out
    }

    // ---------------------------------------------------------
    //  The words in the ear: Hindi and Bangla commands
    // ---------------------------------------------------------
    /**
     * Turns a Hindi or Bangla sentence into the English words the command
     * matcher already understands, and leaves every other word (a place name,
     * a shop, a street) exactly as it was said.
     */
    fun toEnglish(raw: String): String {
        var text = raw.lowercase(Locale.ROOT)
        // Whole words only: "নাম" (a name) must not lose its letters to the
        // Bangla word for "no". Longest phrases are tried first.
        for ((from, to) in WORDS) {
            if (text.contains(from)) text = replaceWord(text, from, to)
        }
        return text
    }

    private fun replaceWord(text: String, from: String, to: String): String = try {
        text.replace(
            Regex("(?<![\\p{L}\\p{M}])" + Regex.escape(from) + "(?![\\p{L}\\p{M}])"),
            to
        )
    } catch (e: Exception) {
        text
    }

    // ---------------------------------------------------------
    //  The screen: every fixed sentence, translated once
    // ---------------------------------------------------------
    /**
     * Walks a page and swaps each fixed English sentence for the chosen
     * language. The English original is kept on the view, so switching back
     * to English (or between Hindi and Bangla) always works, even after the
     * app has changed some of those words by itself.
     */
    /**
     * The English behind a sentence that is already translated.
     *
     * A page can be seen for the first time when the app is in Hindi: the
     * camera card, for one, is filled in before the first translation pass,
     * so there is no English stored on it yet. Looking the sentence up in
     * this table is what still lets it come back to English when the
     * language is changed back.
     */
    private val reverse: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for ((en, pair) in P) {
            map[pair.first] = en
            map[pair.second] = en
        }
        map
    }

    fun applyTo(root: View, forLang: String = lang) {
        if (root is EditText) {
            val hint = root.hint?.toString().orEmpty()
            val stored = root.tag as? String
            val original = when {
                stored == null -> reverse[hint] ?: hint
                hint == translate(stored, forLang) -> stored
                else -> hint
            }
            root.tag = original
            val shown = translate(original, forLang)
            if (hint != shown) root.hint = shown
            return
        }
        if (root is TextView) {
            val current = root.text?.toString().orEmpty()
            val stored = root.tag as? String
            val original = when {
                stored == null -> reverse[current] ?: current
                current == translate(stored, forLang) -> stored
                // Something the app said itself since the last pass. If it is
                // already in Hindi or Bangla it came through this table, so
                // the English it came from is still the one to keep.
                hasIndicScript(current) -> stored
                else -> current
            }
            root.tag = original
            val shown = translate(original, forLang)
            if (current != shown) root.text = shown
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) applyTo(root.getChildAt(i), forLang)
        }
    }

    // ---------------------------------------------------------
    //  Fixed sentences
    // ---------------------------------------------------------
    private fun p(hi: String, bn: String) = hi to bn

    private val P: Map<String, Pair<String, String>> = mapOf(

        // ---- buttons and headings ----
        "CONNECT GLASSES" to p("चश्मा जोड़ें", "চশমা যুক্ত করুন"),
        "DISCONNECT GLASSES" to p("चश्मा हटाएँ", "চশমা খুলুন"),
        "🎤  TAP, THEN SPEAK" to p("🎤  दबाएँ, फिर बोलें", "🎤  চাপুন, তারপর বলুন"),
        "Tap, then speak your command" to p("दबाएँ, फिर अपना आदेश बोलें", "চাপুন, তারপর কমান্ড বলুন"),
        "⏸  STOP LISTENING" to p("⏸  सुनना बंद करें", "⏸  শোনা বন্ধ করুন"),
        "🎤  START LISTENING" to p("🎤  सुनना शुरू करें", "🎤  শোনা শুরু করুন"),
        "▶  START LISTENING" to p("▶  सुनना शुरू करें", "▶  শোনা শুরু করুন"),
        "SAY A COMMAND" to p("आदेश कहें", "কমান্ড বলুন"),
        "YOUR GLASSES" to p("आपका चश्मा", "আপনার চশমা"),
        "SAFESTEP" to p("SafeStep", "SafeStep"),
        "SafeStep" to p("SafeStep", "SafeStep"),
        "FootPilot" to p("FootPilot", "FootPilot"),
        "FootPilot inside" to p("अंदर FootPilot", "ভিতরে FootPilot"),
        "Home" to p("घर", "হোম"),
        "OPEN WITHOUT LOOKING" to p("बिना देखे खोलें", "না দেখে খুলুন"),
        "WHAT SHOULD SPEAK" to p("क्या बोले", "কী বলবে"),
        "WHERE TO?" to p("कहाँ जाना है?", "কোথায় যাবেন?"),
        "Welcome to SafeStep" to p("SafeStep में आपका स्वागत है", "SafeStep-এ আপনাকে স্বাগত"),
        "Look around first" to p("पहले आसपास देखें", "আগে চারপাশ দেখুন"),

        // ---- the always-there dock ----
        "🎤\nStart" to p("🎤\nशुरू", "🎤\nশুরু"),
        "🎤\nStop" to p("🎤\nरोकें", "🎤\nথামুন"),
        "📷\nCamera on" to p("📷\nकैमरा चालू", "📷\nক্যামেরা চালু"),
        "📷\nCamera off" to p("📷\nकैमरा बंद", "📷\nক্যামেরা বন্ধ"),
        "🤫\nQuiet" to p("🤫\nचुप", "🤫\nচুপ"),
        "🔊\nAhead" to p("🔊\nसामने", "🔊\nসামনে"),
        "📍\nWhere am I" to p("📍\nमैं कहाँ हूँ", "📍\nআমি কোথায়"),
        "🗺️\nGo to" to p("🗺️\nकहाँ जाना", "🗺️\nকোথায় যাব"),
        "Camera view" to p("कैमरा", "ক্যামেরা"),
        "Walk somewhere" to p("कहीं चलें", "কোথাও হাঁটুন"),

        // ---- camera ----
        "📷  Camera is on" to p("📷  कैमरा चालू है", "📷  ক্যামেরা চালু আছে"),
        "📷  Camera is off" to p("📷  कैमरा बंद है", "📷  ক্যামেরা বন্ধ আছে"),
        "📷  Camera is waiting for permission" to
            p("📷  कैमरा अनुमति का इंतज़ार कर रहा है", "📷  ক্যামেরা অনুমতির অপেক্ষায়"),
        "Camera is off." to p("कैमरा बंद है।", "ক্যামেরা বন্ধ আছে।"),
        "📷\n\nCamera is paused.\nTurn it on below." to
            p("📷\n\nकैमरा रुका है।\nनीचे से चालू करें।", "📷\n\nক্যামেরা থেমে আছে।\nনিচ থেকে চালু করুন।"),
        "📷\n\nCamera is off.\nTurn on Watch the road." to
            p("📷\n\nकैमरा बंद है।\nरास्ता देखो चालू करें।", "📷\n\nক্যামেরা বন্ধ।\nরাস্তা দেখো চালু করুন।"),
        "📷\n\nTap here to allow the camera." to
            p("📷\n\nकैमरा चालू करने के लिए यहाँ दबाएँ।", "📷\n\nক্যামেরা চালু করতে এখানে চাপুন।"),
        "📷\n\nStarting the camera…" to p("📷\n\nकैमरा शुरू हो रहा है…", "📷\n\nক্যামেরা চালু হচ্ছে…"),
        "📷\n\nCamera is warming up…" to p("📷\n\nकैमरा तैयार हो रहा है…", "📷\n\nক্যামেরা তৈরি হচ্ছে…"),
        "⏸\n\nSafeStep is off.\nSlide it back on to watch the road." to
            p("⏸\n\nSafeStep बंद है।\nरास्ता देखने के लिए इसे फिर चालू करें।",
              "⏸\n\nSafeStep বন্ধ।\nরাস্তা দেখতে আবার চালু করুন।"),
        "👁 Nothing in the way" to p("👁 रास्ते में कुछ नहीं", "👁 পথে কিছু নেই"),
        "Nothing in the way" to p("रास्ते में कुछ नहीं", "পথে কিছু নেই"),
        "LIVE" to p("लाइव", "লাইভ"),
        "On — watching and buzzing" to p("चालू — देख रहा है", "চালু — দেখছে"),
        "Off — nothing will buzz" to p("बंद — कुछ नहीं कंपेगा", "বন্ধ — কিছু কাঁপবে না"),
        "Slide off for silence, anywhere, at once." to
            p("बंद करें तो हर जगह, एक साथ चुप।", "বন্ধ করলে সব জায়গায় একসঙ্গে চুপ।"),
        "SafeStep on or off" to p("SafeStep चालू या बंद", "SafeStep চালু বা বন্ধ"),

        // ---- the glasses card ----
        "Not connected yet" to p("अभी जुड़ा नहीं है", "এখনও যুক্ত নয়"),
        "Connected — you are protected" to p("जुड़ गया — आप सुरक्षित हैं", "যুক্ত হয়েছে — আপনি সুরক্ষিত"),
        "Glasses are off right now" to p("चश्मा अभी बंद है", "চশমা এখন বন্ধ"),
        "Glasses connected." to p("चश्मा जुड़ गया।", "চশমা যুক্ত হয়েছে।"),
        "Switch the glasses on. Both motors buzz once." to
            p("चश्मा चालू करें। दोनों मोटर एक बार कंपेंगे।", "চশমা চালু করুন। দুটি মোটর একবার কাঁপবে।"),
        "Put the glasses on, then tap the button. It stays quiet until they are connected." to
            p("चश्मा पहनें, फिर बटन दबाएँ। जुड़ने तक यह चुप रहता है।",
              "চশমা পরুন, তারপর বোতামে চাপুন। যুক্ত না হলে এটি চুপ থাকে।"),

        // ---- the switches ----
        "Talk to me (voice)" to p("मुझसे बात करो (आवाज़)", "আমার সঙ্গে কথা বলো (কণ্ঠ)"),
        "Buzz my glasses" to p("मेरा चश्मा कंपाएँ", "আমার চশমা কাঁপাও"),
        "Voice warnings for danger" to p("खतरे की आवाज़ चेतावनी", "বিপদের কণ্ঠ সতর্কতা"),
        "Phone battery warning" to p("फ़ोन बैटरी की चेतावनी", "ফোন ব্যাটারির সতর্কতা"),
        "Volume Up + Volume Down" to p("वॉल्यूम अप + वॉल्यूम डाउन", "ভলিউম আপ + ভলিউম ডাউন"),
        "Shake the phone four times" to p("फ़ोन को चार बार हिलाएँ", "ফোনটি চারবার ঝাঁকান"),
        "Listen for my commands" to p("मेरी आवाज़ सुनो", "আমার কথা শোনো"),
        "Watch the road" to p("रास्ता देखो", "রাস্তা দেখো"),
        "Say what the camera sees (with direction)" to
            p("कैमरा जो देखे वह बोलो (दिशा के साथ)", "ক্যামেরা যা দেখে বলো (দিক সহ)"),
        "Traffic lights and walls (uses internet)" to
            p("ट्रैफ़िक लाइट और दीवार (इंटरनेट चाहिए)", "ট্রাফিক লাইট ও দেয়াল (ইন্টারনেট লাগে)"),
        "Flashlight (for dark streets)" to p("टॉर्च (अंधेरी गली के लिए)", "টর্চ (অন্ধকার গলির জন্য)"),
        "Flashlight by itself in the dark" to
            p("अंधेरे में टॉर्च अपने आप", "অন্ধকারে টর্চ নিজে থেকে"),
        "Learn as I walk (sharper every day)" to
            p("चलते-चलते सीखता है (रोज़ बेहतर)", "চলতে চলতে শেখে (প্রতিদিন আরও ভালো)"),
        "Vehicles" to p("गाड़ियाँ", "যানবাহন"),
        "People" to p("लोग", "মানুষ"),
        "Animals" to p("जानवर", "পশু"),
        "Walls, steps and potholes" to p("दीवार, सीढ़ी और गड्ढे", "দেয়াল, সিঁড়ি আর গর্ত"),
        "Traffic lights" to p("ट्रैफ़िक लाइट", "ট্রাফিক লাইট"),
        "Say the directions" to p("दिशाएँ बोलो", "দিকনির্দেশ বলো"),
        "Buzz my glasses at turns" to p("मोड़ पर चश्मा कंपाएँ", "মোড়ে চশমা কাঁপাও"),
        "Tell me the distance left" to p("बची दूरी बताओ", "বাকি দূরত্ব বলো"),
        "SafeStep spectacles logo" to p("SafeStep चश्मे का चिह्न", "SafeStep চশমার চিহ্ন"),
        "Start or stop the microphone" to p("माइक चालू या बंद करें", "মাইক চালু বা বন্ধ করুন"),
        "Camera on or off" to p("कैमरा चालू या बंद", "ক্যামেরা চালু বা বন্ধ"),
        "Silence the app at once" to p("ऐप को तुरंत चुप करें", "অ্যাপকে এখনই চুপ করান"),
        "Say what is in front of me" to p("सामने क्या है बताओ", "সামনে কী আছে বলো"),
        "Say where I am" to p("मैं कहाँ हूँ बताओ", "আমি কোথায় বলো"),
        "Choose where to go" to p("जाने की जगह चुनें", "কোথায় যাবেন বেছে নিন"),

        // ---- long lines and helper cards ----
        "What the camera sees right now. It keeps watching when the screen is off." to
            p("कैमरा अभी क्या देख रहा है। स्क्रीन बंद होने पर भी यह देखता रहता है।",
              "ক্যামেরা এখন কী দেখছে। স্ক্রিন বন্ধ থাকলেও এটি দেখে।"),
        "Each box shows what it is and about how far away. Green = far · amber = getting close, a quiet double tap · red = very close, the full pattern. Tap “What is in front of me?” to hear the same thing." to
            p("हर बक्सा बताता है कि क्या है और कितना दूर। हरा = दूर · पीला = पास, दो हल्की कंपन · लाल = बहुत पास। यही सुनने के लिए “सामने क्या है?” दबाएँ।",
              "প্রতিটি বাক্স বলে কী এবং কত দূরে। সবুজ = দূরে · হলুদ = কাছে, দুটি হালকা কম্পন · লাল = খুব কাছে। একই কথা শুনতে “সামনে কী আছে?” চাপুন।"),
        "Traffic lights (helper setup)" to p("ट्रैफ़िक लाइट (सहायक सेटअप)", "ট্রাফিক লাইট (সহায়ক সেটআপ)"),
        "🔊  What is in front of me?" to p("🔊  सामने क्या है?", "🔊  সামনে কী আছে?"),
        "Advanced setup (for a helper)" to p("उन्नत सेटअप (सहायक के लिए)", "উন্নত সেটআপ (সহায়কের জন্য)"),
        "For a helper, not the wearer" to
            p("सहायक के लिए, पहनने वाले के लिए नहीं", "সহায়কের জন্য, ব্যবহারকারীর জন্য নয়"),
        "How do I get the free key?" to p("मुफ़्त कुंजी कैसे लें?", "বিনামূল্যের কী কীভাবে পাব?"),
        "Paste your key here (optional)" to p("अपनी कुंजी यहाँ चिपकाएँ (ज़रूरी नहीं)", "আপনার কী এখানে পেস্ট করুন (ঐচ্ছিক)"),
        "Paste key from clipboard" to p("क्लिपबोर्ड से कुंजी चिपकाएँ", "ক্লিপবোর্ড থেকে কী পেস্ট করুন"),
        "Save key" to p("कुंजी सहेजें", "কী সংরক্ষণ করুন"),
        "Open Accessibility settings" to p("एक्सेसिबिलिटी सेटिंग खोलें", "অ্যাক্সেসিবিলিটি সেটিংস খুলুন"),
        "Not active yet. Tap the button below, then turn SafeStep on in the list." to
            p("अभी चालू नहीं। नीचे बटन दबाएँ, फिर सूची में SafeStep चालू करें।",
              "এখনও চালু নয়। নিচের বোতামে চাপুন, তারপর তালিকায় SafeStep চালু করুন।"),
        "Ready: press Volume Up and Volume Down together." to
            p("तैयार: वॉल्यूम अप और वॉल्यूम डाउन एक साथ दबाएँ।",
              "প্রস্তুত: ভলিউম আপ ও ভলিউম ডাউন একসঙ্গে চাপুন।"),

        // ---- map page ----
        "Tap the map, then walk. Turns buzz on your glasses. No key, no account." to
            p("नक्शे पर दबाएँ, फिर चलें। मोड़ पर चश्मा कंपेगा। कोई कुंजी नहीं, कोई खाता नहीं।",
              "ম্যাপে চাপুন, তারপর হাঁটুন। মোড়ে চশমা কাঁপবে। কোনো কী নেই, কোনো অ্যাকাউন্ট নেই।"),
        "Tap anywhere on the map to drop your pin." to
            p("अपनी जगह चुनने के लिए नक्शे पर कहीं भी दबाएँ।", "আপনার জায়গা বাছতে ম্যাপে যেকোনো জায়গায় চাপুন।"),
        "Nothing chosen yet" to p("अभी कुछ चुना नहीं", "এখনও কিছু বাছা হয়নি"),
        "🎤  Say it instead" to p("🎤  बोलकर बताएँ", "🎤  মুখে বলুন"),
        "Say your destination" to p("अपनी मंज़िल बोलिए", "আপনার গন্তব্য বলুন"),
        "LANGUAGE" to p("भाषा", "ভাষা"),
        "English" to p("English", "English"),
        "हिन्दी" to p("हिन्दी", "হিন্দি"),
        "বাংলা" to p("বাংলা", "বাংলা"),
        "Hindi" to p("हिन्दी", "হিন্দি"),
        "Bangla" to p("বাংলা", "বাংলা"),
        "⛶  FULL SCREEN MAP" to p("⛶  पूरा नक्शा", "⛶  পুরো ম্যাপ"),
        "✕  EXIT FULL SCREEN" to p("✕  बाहर निकलें", "✕  বেরিয়ে আসুন"),
        "Open the map full screen" to p("नक्शा पूरी स्क्रीन पर खोलें", "ম্যাপ পুরো স্ক্রিনে খুলুন"),
        "Map full screen. Tap exit, or press back, to come out." to
            p("नक्शा पूरी स्क्रीन पर है। बाहर आने के लिए बाहर निकलें दबाएँ, या बैक दबाएँ।",
              "ম্যাপ পুরো স্ক্রিনে। বেরোতে বেরিয়ে আসুন চাপুন, বা ব্যাক চাপুন।"),
        "Close the full screen map" to p("पूरा नक्शा बंद करें", "পুরো ম্যাপ বন্ধ করুন"),
        "START WALKING" to p("चलना शुरू करें", "হাঁটা শুরু করুন"),
        "Stop" to p("रोकें", "থামুন"),
        "Where am I?" to p("मैं कहाँ हूँ?", "আমি কোথায়?"),
        "🎤\nWhere am I" to p("🎤\nमैं कहाँ हूँ", "🎤\nআমি কোথায়"),

        // ---- spoken answers ----
        "SafeStep is on." to p("SafeStep चालू है।", "SafeStep চালু আছে।"),
        "SafeStep is off. Nothing will buzz." to
            p("SafeStep बंद है। अब कुछ नहीं कंपेगा।", "SafeStep বন্ধ। এখন কিছু কাঁপবে না।"),
        "SafeStep is already off." to p("SafeStep पहले से बंद है।", "SafeStep আগেই বন্ধ আছে।"),
        "Should I turn SafeStep on?" to p("SafeStep चालू करूँ?", "SafeStep চালু করব?"),
        "Should I turn SafeStep off? Nothing will buzz." to
            p("SafeStep बंद करूँ? फिर कुछ नहीं कंपेगा।", "SafeStep বন্ধ করব? তারপর কিছু কাঁপবে না।"),
        "SafeStep stays off." to p("SafeStep बंद ही रहेगा।", "SafeStep বন্ধই থাকবে।"),
        "SafeStep stays on." to p("SafeStep चालू ही रहेगा।", "SafeStep চালুই থাকবে।"),
        "Should I turn the camera on?" to p("कैमरा चालू करूँ?", "ক্যামেরা চালু করব?"),
        "Should I turn the camera off?" to p("कैमरा बंद करूँ?", "ক্যামেরা বন্ধ করব?"),
        "Camera on." to p("कैमरा चालू।", "ক্যামেরা চালু।"),
        "Camera off." to p("कैमरा बंद।", "ক্যামেরা বন্ধ।"),
        "The camera stays off." to p("कैमरा बंद ही रहेगा।", "ক্যামেরা বন্ধই থাকবে।"),
        "The camera stays on." to p("कैमरा चालू ही रहेगा।", "ক্যামেরা চালুই থাকবে।"),
        "The camera is on." to p("कैमरा चालू है।", "ক্যামেরা চালু আছে।"),
        "The camera is off." to p("कैमरा बंद है।", "ক্যামেরা বন্ধ আছে।"),
        "Should I turn the flashlight on?" to p("टॉर्च चालू करूँ?", "টর্চ চালু করব?"),
        "Should I turn the flashlight off?" to p("टॉर्च बंद करूँ?", "টর্চ বন্ধ করব?"),
        "Flashlight on." to p("टॉर्च चालू।", "টর্চ চালু।"),
        "Flashlight off." to p("टॉर्च बंद।", "টর্চ বন্ধ।"),
        "The flashlight stays off." to p("टॉर्च बंद ही रहेगी।", "টর্চ বন্ধই থাকবে।"),
        "The flashlight stays on." to p("टॉर्च चालू ही रहेगी।", "টর্চ চালুই থাকবে।"),
        "The flashlight is not ready yet." to p("टॉर्च अभी तैयार नहीं है।", "টর্চ এখনও তৈরি নয়।"),
        "Should I turn the flashlight on by itself in the dark?" to
            p("अंधेरे में टॉर्च अपने आप चालू करूँ?", "অন্ধকারে টর্চ নিজে থেকে চালু করব?"),
        "Should I stop turning the flashlight on by itself?" to
            p("टॉर्च को अपने आप चालू करना बंद करूँ?", "টর্চ নিজে থেকে চালু করা বন্ধ করব?"),
        "Auto flashlight on. It will light up in the dark." to
            p("टॉर्च अपने आप चालू। अंधेरे में जल जाएगी।", "টর্চ নিজে থেকে চালু। অন্ধকারে জ্বলে উঠবে।"),
        "Auto flashlight off." to p("टॉर्च अपने आप बंद।", "টর্চ নিজে থেকে বন্ধ।"),
        "The flashlight stays manual." to p("टॉर्च हाथ से ही चलेगी।", "টর্চ হাতে চালুই থাকবে।"),
        "The flashlight still comes on in the dark." to
            p("टॉर्च अंधेरे में फिर भी चालू होगी।", "টর্চ অন্ধকারে তবু চালু হবে।"),
        "Say yes to confirm, or no to cancel." to
            p("हाँ कहें तो हो जाएगा, नहीं कहें तो नहीं।", "হ্যাঁ বললে হবে, না বললে হবে না।"),
        "Say yes or no, or tap a button." to
            p("हाँ या नहीं कहें, या नीचे दबाएँ।", "হ্যাঁ বা না বলুন, বা নিচে চাপুন।"),
        "YES" to p("हाँ", "হ্যাঁ"),
        "NO" to p("नहीं", "না"),

        // ---- Bluetooth, on the way to the glasses ----
        "Bluetooth is off. Turn it on to connect." to
            p("ब्लूटूथ बंद है। जोड़ने के लिए चालू करें।", "ব্লুটুথ বন্ধ। যুক্ত করতে চালু করুন।"),
        "This phone does not have Bluetooth." to
            p("इस फ़ोन में ब्लूटूथ नहीं है।", "এই ফোনে ব্লুটুথ নেই।"),
        "Allow nearby devices so I can turn Bluetooth on." to
            p("ब्लूटूथ चालू करने के लिए पास के डिवाइस की अनुमति दें।",
              "ব্লুটুথ চালু করতে কাছের ডিভাইসের অনুমতি দিন।"),
        "Bluetooth is off. Turn it on to connect your glasses." to
            p("ब्लूटूथ बंद है। चश्मा जोड़ने के लिए इसे चालू करें।",
              "ব্লুটুথ বন্ধ। চশমা যুক্ত করতে এটি চালু করুন।"),
        "Bluetooth could not be turned on. Turn it on in Settings." to
            p("ब्लूटूथ चालू नहीं हो सका। इसे सेटिंग्स में चालू करें।",
              "ব্লুটুথ চালু করা যায়নি। সেটিংসে চালু করুন।"),
        "Bluetooth is on. Looking for the glasses." to
            p("ब्लूटूथ चालू है। चश्मा ढूँढ रहा हूँ।", "ব্লুটুথ চালু। চশমা খুঁজছি।"),
        "Bluetooth stays off. I cannot find the glasses without it." to
            p("ब्लूटूथ बंद ही रहेगा। इसके बिना चश्मा नहीं मिलेगा।",
              "ব্লুটুথ বন্ধই থাকবে। এটি ছাড়া চশমা পাওয়া যাবে না।"),
        "Bluetooth permission is needed to find the glasses." to
            p("चश्मा ढूँढने के लिए ब्लूटूथ की अनुमति चाहिए।",
              "চশমা খুঁজতে ব্লুটুথের অনুমতি দরকার।"),
        "Bluetooth is off" to p("ब्लूटूथ बंद है", "ব্লুটুথ বন্ধ আছে"),
        "Turn Bluetooth on so SafeStep can look for your glasses." to
            p("चश्मा ढूँढने के लिए ब्लूटूथ चालू करें।", "চশমা খুঁজতে ব্লুটুথ চালু করুন।"),
        "OPEN BLUETOOTH SETTINGS" to
            p("ब्लूटूथ सेटिंग्स खोलें", "ব্লুটুথ সেটিংস খুলুন"),
        "Nearby devices is off" to p("पास के डिवाइस बंद हैं", "কাছের ডিভাইস বন্ধ আছে"),
        "SafeStep needs Nearby devices to find your glasses. Open Settings and allow it." to
            p("चश्मा ढूँढने के लिए पास के डिवाइस की अनुमति चाहिए। सेटिंग्स खोलकर अनुमति दें।",
              "চশমা খুঁজতে কাছের ডিভাইসের অনুমতি দরকার। সেটিংস খুলে অনুমতি দিন।"),
        "OPEN SETTINGS" to p("सेटिंग्स खोलें", "সেটিংস খুলুন"),
        "NOT NOW" to p("अभी नहीं", "এখন নয়"),

        // ---- The companion switch: no speech, no listening ----
        "VOICE OFF" to p("आवाज़ बंद", "কণ্ঠ বন্ধ"),
        "VOICE ON" to p("आवाज़ चालू", "কণ্ঠ চালু"),
        "Turn off all voice and reading aloud" to
            p("सारी आवाज़ और बोलकर पढ़ना बंद करें", "সব কণ্ঠ ও পড়ে শোনানো বন্ধ করুন"),
        "Turn voice and reading aloud back on" to
            p("आवाज़ और बोलकर पढ़ना फिर चालू करें", "কণ্ঠ ও পড়ে শোনানো আবার চালু করুন"),
        "Turn off all voice and reading aloud? SafeStep will stay silent until you turn it back on." to
            p("सारी आवाज़ और बोलकर पढ़ना बंद करें? चालू करने तक SafeStep चुप रहेगा।",
              "সব কণ্ঠ ও পড়ে শোনানো বন্ধ করব? চালু না করা পর্যন্ত SafeStep চুপ থাকবে।"),
        "Turn voice and reading aloud back on?" to
            p("आवाज़ और बोलकर पढ़ना फिर चालू करें?", "কণ্ঠ ও পড়ে শোনানো আবার চালু করব?"),
        "Voice and reading aloud are back on." to
            p("आवाज़ और बोलकर पढ़ना फिर चालू है।", "কণ্ঠ ও পড়ে শোনানো আবার চালু।"),
        "Voice is off." to p("आवाज़ बंद है।", "কণ্ঠ বন্ধ আছে।"),
        "Voice is off. Tap to turn it back on." to
            p("आवाज़ बंद है। चालू करने के लिए दबाएँ।", "কণ্ঠ বন্ধ। চালু করতে চাপুন।"),
        "🔇\nVoice off" to p("🔇\nआवाज़ बंद", "🔇\nকণ্ঠ বন্ধ"),
        "🔇  VOICE IS OFF" to p("🔇  आवाज़ बंद है", "🔇  কণ্ঠ বন্ধ আছে"),

        // ---- Gemini: the sentences the built-in list does not know ----
        "Let Gemini understand my commands" to
            p("Gemini मेरे कहे को समझे", "Gemini আমার কথা বুঝুক"),
        "Gemini control on. Say a command in your own words." to
            p("Gemini नियंत्रण चालू। अपने शब्दों में आदेश कहें।",
              "Gemini নিয়ন্ত্রণ চালু। নিজের ভাষায় কমান্ড বলুন।"),
        "Gemini control off. Only the built-in phrases work." to
            p("Gemini नियंत्रण बंद। अब केवल तय वाक्य चलेंगे।",
              "Gemini নিয়ন্ত্রণ বন্ধ। এখন শুধু নির্দিষ্ট বাক্য চলবে।"),
        "Gemini control is on, but there is no Google key yet. Ask a helper to add it in the camera page." to
            p("Gemini नियंत्रण चालू है, पर Google कुंजी अभी नहीं है। कैमरा पेज में सहायक से जोड़ने को कहें।",
              "Gemini নিয়ন্ত্রণ চালু, কিন্তু Google কী এখনও নেই। ক্যামেরা পাতায় সহায়ককে যোগ করতে বলুন।"),
        "One moment." to p("एक क्षण।", "এক মুহূর্ত।"),
        "In a call. Voice paused." to
            p("कॉल चल रही है। आवाज़ रुकी है।", "কল চলছে। কণ্ঠ থেমে আছে।"),
        "I did not understand that. Say, help, to hear the commands." to
            p("मैं समझा नहीं। आदेश सुनने के लिए, help, कहें।",
              "আমি বুঝিনি। কমান্ড শুনতে, help, বলুন।"),
        "The glasses are already connected." to
            p("चश्मा पहले से जुड़ा है।", "চশমা আগেই যুক্ত আছে।"),
        "Nothing changed." to p("कुछ नहीं बदला।", "কিছুই বদলায়নি।"),
        "Listening." to p("सुन रहा हूँ।", "শুনছি।"),
        "Listening. Say, where am I." to p("सुन रहा हूँ। कहें, मैं कहाँ हूँ।", "শুনছি। বলুন, আমি কোথায়।"),
        "Paused. Tap 🎤 Start to wake me." to p("रुका हुआ। जगाने के लिए 🎤 शुरू दबाएँ।", "থেমে আছে। জাগাতে 🎤 শুরু চাপুন।"),
        "Microphone is off. Tap 🎤 Start to talk." to
            p("माइक बंद है। बोलने के लिए 🎤 शुरू दबाएँ।", "মাইক বন্ধ। বলতে 🎤 শুরু চাপুন।"),
        "Say-commands are off. Turn them on below." to
            p("आवाज़ से आदेश बंद हैं। नीचे से चालू करें।", "কণ্ঠে কমান্ড বন্ধ। নিচে থেকে চালু করুন।"),
        "Quiet" to p("चुप", "চুপ"),
        "Glasses disconnected." to p("चश्मा हट गया।", "চশমা খুলে গেছে।"),
        "Looking for the glasses." to p("चश्मा ढूँढ रहा हूँ।", "চশমা খুঁজছি।"),
        "Glasses connected. SafeStep is ready." to
            p("चश्मा जुड़ गया। SafeStep तैयार है।", "চশমা যুক্ত হয়েছে। SafeStep তৈরি।"),
        "Glasses disconnected. Stop and reconnect." to
            p("चश्मा हट गया। रुकें और फिर जोड़ें।", "চশমা খুলে গেছে। থামুন ও আবার যুক্ত করুন।"),
        "Glasses are not connected." to p("चश्मा जुड़ा नहीं है।", "চশমা যুক্ত নেই।"),
        "Walking stopped." to p("चलना रुक गया।", "হাঁটা থেমে গেছে।"),
        "Say, camera on, or, camera off." to p("कहें, कैमरा चालू, या, कैमरा बंद।", "বলুন, ক্যামেরা চালু, বা, ক্যামেরা বন্ধ।"),
        "Say, flashlight on, or, flashlight off." to
            p("कहें, टॉर्च चालू, या, टॉर्च बंद।", "বলুন, টর্চ চালু, বা, টর্চ বন্ধ।"),
        "Say, navigate to, and then the name of the place." to
            p("कहें, कहाँ जाना है, और जगह का नाम।", "বলুন, কোথায় যাব, আর জায়গার নাম।"),
        "Map open. Tap the map, or say, navigate to, and the place." to
            p("नक्शा खुला है। नक्शे पर दबाएँ, या कहें, कहाँ जाना है और जगह।",
              "ম্যাপ খোলা। ম্যাপে চাপুন, বা বলুন, কোথায় যাব আর জায়গার নাম।"),
        "Map open. Say, navigate to, and the place. Or tap the map." to
            p("नक्शा खुला है। कहें, कहाँ जाना है और जगह। या नक्शे पर दबाएँ।",
              "ম্যাপ খোলা। বলুন, কোথায় যাব আর জায়গার নাম। বা ম্যাপে চাপুন।"),
        "SafeStep is still starting. Tap again in a moment." to
            p("SafeStep शुरू हो रहा है। थोड़ी देर बाद फिर दबाएँ।", "SafeStep চালু হচ্ছে। একটু পরে আবার চাপুন।"),
        "FootPilot is still starting. Ask again in a moment." to
            p("FootPilot शुरू हो रहा है। थोड़ी देर बाद फिर पूछें।", "FootPilot চালু হচ্ছে। একটু পরে আবার জিজ্ঞেস করুন।"),
        "Opening SafeStep. Allow the permissions, then ask again." to
            p("SafeStep खुल रहा है। अनुमति दें, फिर फिर पूछें।", "SafeStep খুলছে। অনুমতি দিন, তারপর আবার জিজ্ঞেস করুন।"),
        "The camera is not watching. Open the camera, then ask again." to
            p("कैमरा नहीं देख रहा। कैमरा चालू करें, फिर फिर पूछें।", "ক্যামেরা দেখছে না। ক্যামেরা চালু করুন, তারপর আবার জিজ্ঞেস করুন।"),
        "The camera is not ready yet." to p("कैमरा अभी तैयार नहीं है।", "ক্যামেরা এখনও তৈরি নয়।"),
        "The phone battery is still being read." to
            p("फ़ोन बैटरी पढ़ी जा रही है।", "ফোন ব্যাটারি পড়া হচ্ছে।"),
        "I cannot read the phone battery yet." to
            p("मैं अभी फ़ोन बैटरी नहीं पढ़ सकता।", "আমি এখনও ফোন ব্যাটারি পড়তে পারছি না।"),
        "Red light. Stop." to p("लाल बत्ती। रुकें।", "লাল আলো। থামুন।"),
        "Not sure. Slow down." to p("पक्का नहीं। धीरे चलें।", "নিশ্চিত নই। ধীরে চলুন।"),
        "Stop. Obstacle still there." to p("रुको। रास्ते में अड़चन है।", "থামুন। পথে বাধা আছে।"),
        "Google key not working. Lights are off." to
            p("गूगल कुंजी काम नहीं कर रही। बत्तियाँ बंद हैं।", "গুগল কী কাজ করছে না। বাতি বন্ধ আছে।"),
        "You are off the route. Finding a new way." to
            p("आप रास्ते से हट गए। नया रास्ता ढूँढ रहा हूँ।", "আপনি পথ থেকে সরে গেছেন। নতুন পথ খুঁজছি।"),
        "New route ready. Continue." to p("नया रास्ता तैयार। चलते रहें।", "নতুন পথ তৈরি। চালিয়ে যান।"),
        "Go left now." to p("अब बाईं ओर मुड़ें।", "এখন বাঁ দিকে যান।"),
        "Go right now." to p("अब दाईं ओर मुड़ें।", "এখন ডান দিকে যান।"),
        "Keep going straight." to p("सीधे चलते रहें।", "সোজা চলতে থাকুন।"),
        "Start walking" to p("चलना शुरू करें", "হাঁটা শুরু করুন"),
        "Turn left" to p("बाईं ओर मुड़ें", "বাঁ দিকে মোড় নিন"),
        "Turn right" to p("दाईं ओर मुड़ें", "ডান দিকে মোড় নিন"),
        "Continue straight" to p("सीधे चलते रहें", "সোজা চলতে থাকুন"),
        "Take the roundabout" to p("गोल चक्कर से जाएँ", "গোল চত্বর দিয়ে যান"),
        "You are here" to p("आप यहाँ हैं", "আপনি এখানে"),
        "Your destination" to p("आपकी मंज़िल", "আপনার গন্তব্য"),
        "Correct" to p("सही", "ঠিক"),

        // ---- the danger words ----
        "Car." to p("कार।", "গাড়ি।"),
        "Obstacle." to p("अड़चन।", "বাধা।"),
        "Stop. Car." to p("रुको। कार।", "থামুন। গাড়ি।"),
        "Stop. Obstacle." to p("रुको। अड़चन।", "থামুন। বাধা।"),
        "Car left." to p("कार बाईं ओर।", "গাড়ি বাঁ দিকে।"),
        "Car right." to p("कार दाईं ओर।", "গাড়ি ডান দিকে।"),
        "Obstacle left." to p("अड़चन बाईं ओर।", "বাধা বাঁ দিকে।"),
        "Obstacle right." to p("अड़चन दाईं ओर।", "বাধা ডান দিকে।"),
        "Car on your left." to p("कार आपकी बाईं ओर।", "গাড়ি আপনার বাঁ দিকে।"),
        "Car on your right." to p("कार आपकी दाईं ओर।", "গাড়ি আপনার ডান দিকে।"),
        "Obstacle on your left." to p("अड़चन आपकी बाईं ओर।", "বাধা আপনার বাঁ দিকে।"),
        "Obstacle on your right." to p("अड़चन आपकी दाईं ओर।", "বাধা আপনার ডান দিকে।")
    )

    // ---------------------------------------------------------
    //  Sentences that carry a name or a number
    // ---------------------------------------------------------
    private val R: List<Triple<Regex, String, String>> = listOf(
        Triple(
            Regex("^Destination set to (.+)\\. Tap start walking, or say, start walking\\.$"),
            "मंज़िल तय: {1}। चलना शुरू करने के लिए बटन दबाएँ, या कहें, चलना शुरू करो।",
            "গন্তব্য ঠিক হয়েছে: {1}। হাঁটা শুরু করতে বোতাম চাপুন, বা বলুন, হাঁটা শুরু করো।"
        ),
        Triple(
            Regex("^I could not find (.+) anywhere near you\\. Tap the map to choose the place\\.$"),
            "आपके आसपास {1} कहीं नहीं मिला। जगह चुनने के लिए नक्शे पर दबाएँ।",
            "আপনার আশপাশে {1} কোথাও পাইনি। জায়গা বাছতে ম্যাপে চাপুন।"
        ),
        Triple(
            Regex("^The nearest (.+) I found is (.+), (.+) away\\. Say, start walking, if that is the place\\.$"),
            "सबसे पास जो {1} मिला वह {2} है, {3} दूर। अगर यही जगह है तो कहें, चलना शुरू करो।",
            "সবচেয়ে কাছে যে {1} পেয়েছি সেটি {2}, {3} দূরে। এটাই হলে বলুন, হাঁটা শুরু করো।"
        ),
        Triple(
            Regex("^No place is chosen yet\\. Tap the map, or say, take me to, and then the name of the place\\.$"),
            "अभी कोई जगह नहीं चुनी। नक्शे पर दबाएँ, या कहें, मुझे यहाँ ले चलो, और जगह का नाम।",
            "এখনও কোনো জায়গা বাছা হয়নি। ম্যাপে চাপুন, বা বলুন, আমাকে এখানে নিয়ে চলো, আর জায়গার নাম।"
        ),
        Triple(
            Regex("^Your place is (.+), but I do not have it on the map yet\\. Say it again, or tap the map\\.$"),
            "आपकी जगह {1} है, पर वह अभी नक्शे पर नहीं है। फिर बोलें, या नक्शे पर दबाएँ।",
            "আপনার জায়গা {1}, কিন্তু সেটি এখনও ম্যাপে নেই। আবার বলুন, বা ম্যাপে চাপুন।"
        ),
        Triple(
            Regex("^(.+) is about ([0-9.]+) kilometres? from here\\.$"),
            "{1} यहाँ से लगभग {2} किलोमीटर दूर है।",
            "{1} এখান থেকে প্রায় {2} কিলোমিটার দূরে।"
        ),
        Triple(
            Regex("^(.+) is ([0-9]+) metres? from here\\.$"),
            "{1} यहाँ से {2} मीटर दूर है।",
            "{1} এখান থেকে {2} মিটার দূরে।"
        ),
        Triple(
            Regex("^Go left in ([0-9]+) metres?\\.$"),
            "बाईं ओर मुड़ें, {1} मीटर बाद।",
            "বাঁ দিকে যান, {1} মিটার পরে।"
        ),
        Triple(
            Regex("^Go right in ([0-9]+) metres?\\.$"),
            "दाईं ओर मुड़ें, {1} मीटर बाद।",
            "ডান দিকে যান, {1} মিটার পরে।"
        ),
        Triple(
            Regex("^About ([0-9]+) metres to go\\.$"),
            "अब भी लगभग {1} मीटर।",
            "আরও প্রায় {1} মিটার বাকি।"
        ),
        Triple(
            Regex("^Route ready\\. ([0-9]+) metres, about ([0-9]+) minutes\\. Walk straight until you feel a buzz\\.$"),
            "रास्ता तैयार। {1} मीटर, लगभग {2} मिनट। सीधे चलें, कंपन होने तक।",
            "পথ তৈরি। {1} মিটার, প্রায় {2} মিনিট। কাঁপুনি না পাওয়া পর্যন্ত সোজা চলুন।"
        ),
        Triple(
            Regex("^The phone battery is at ([0-9]+) percent\\.$"),
            "फ़ोन की बैटरी {1} प्रतिशत है।",
            "ফোনের ব্যাটারি {1} শতাংশ।"
        ),
        Triple(
            Regex("^Phone battery low, ([0-9]+) percent\\. Please charge soon\\.$"),
            "फ़ोन की बैटरी कम है, {1} प्रतिशत। कृपया जल्दी चार्ज करें।",
            "ফোনের ব্যাটারি কম, {1} শতাংশ। দয়া করে তাড়াতাড়ি চার্জ করুন।"
        ),
        Triple(
            Regex("^I could not find your location yet\\. Go outdoors and try again\\.$"),
            "आपकी जगह अभी नहीं मिली। बाहर जाकर फिर कोशिश करें।",
            "আপনার জায়গা এখনও পাইনি। বাইরে গিয়ে আবার চেষ্টা করুন।"
        ),
        Triple(
            Regex("^I cannot find where you are yet\\. Go outdoors and try again\\.$"),
            "आप कहाँ हैं यह अभी नहीं मिल रहा। बाहर जाकर फिर कोशिश करें।",
            "আপনি কোথায় আছেন এখনও পাচ্ছি না। বাইরে গিয়ে আবার চেষ্টা করুন।"
        ),
        Triple(
            Regex("^Looking for your location\\. Go outdoors if this takes a while\\.$"),
            "आपकी जगह ढूँढ रहा हूँ। देर लगे तो बाहर जाएँ।",
            "আপনার জায়গা খুঁজছি। দেরি হলে বাইরে যান।"
        ),
        Triple(
            Regex("^I could not reach the route service\\. Check your internet\\.$"),
            "रास्ता सेवा तक नहीं पहुँच पाया। इंटरनेट देखें।",
            "পথের পরিষেবায় পৌঁছাতে পারিনি। ইন্টারনেট দেখুন।"
        ),
        Triple(
            Regex("^I could not read the route\\. Please try again\\.$"),
            "रास्ता पढ़ नहीं पाया। कृपया फिर कोशिश करें।",
            "পথ পড়তে পারিনি। দয়া করে আবার চেষ্টা করুন।"
        ),
        Triple(
            Regex("^(.+), ([0-9.]+) kilometres away$"),
            "{1}, {2} किलोमीटर दूर",
            "{1}, {2} কিলোমিটার দূরে"
        )
    )

    // ---------------------------------------------------------
    //  Words the ears look for
    // ---------------------------------------------------------
    /**
     * Hindi and Bangla words, longest first, swapped for the English words
     * the command matcher already knows. Everything else in the sentence —
     * a shop, a street, a person's name — is left untouched so it can still
     * be used as a destination.
     */
    private val WORDS: List<Pair<String, String>> = listOf(
        // Hindi
        "सेफ स्टेप" to "safe step",
        "सेफस्टेप" to "safestep",
        "सुरक्षित कदम" to "safe step",
        "कहाँ जाना है" to "where go",
        "कहां जाना है" to "where go",
        "जाना है" to "go to",
        "चलना शुरू" to "start walking",
        "चलना बंद" to "stop walking",
        "कैमरा" to "camera",
        "कॅमेरा" to "camera",
        "फ्लैशलाइट" to "flashlight",
        "टॉर्च" to "torch",
        "चश्मा" to "glasses",
        "चश्मे" to "glasses",
        "बैटरी" to "battery",
        "नक्शा" to "map",
        "मैप" to "map",
        "मदद" to "help",
        "सामने" to "front",
        "आगे" to "ahead",
        "बाईं" to "left",
        "बाएँ" to "left",
        "बाएं" to "left",
        "दाईं" to "right",
        "दाएँ" to "right",
        "दाएं" to "right",
        "बंद" to "off",
        "बन्द" to "off",
        "चालू" to "on",
        "चालु" to "on",
        "शुरू" to "start",
        "रुको" to "stop",
        "रोको" to "stop",
        "ठहरो" to "stop",
        "चुप" to "quiet",
        "कहाँ" to "where",
        "कहां" to "where",
        "मैं" to "i",
        "मुझे" to "me",
        "हूँ" to "am",
        "हूं" to "am",
        "हैं" to "is",
        "है" to "is",
        "क्या" to "what",
        "बताओ" to "tell",
        "जाना" to "go",
        "चलो" to "go",
        "चलिए" to "go",
        "हाँ" to "yes",
        "हां" to "yes",
        "जी" to "yes",
        "नहीं" to "no",
        "ना" to "no",
        "कनेक्ट" to "connect",
        "जोड़ो" to "connect",
        "दिशा" to "directions",
        "रास्ता" to "route",

        // Bangla
        "সেফ স্টেপ" to "safe step",
        "নিরাপদ পদক্ষেপ" to "safe step",
        "কোথায় যাব" to "where go",
        "যেতে হবে" to "go to",
        "হাঁটা শুরু" to "start walking",
        "হাঁটা বন্ধ" to "stop walking",
        "ক্যামেরা" to "camera",
        "ফ্ল্যাশলাইট" to "flashlight",
        "টর্চ" to "torch",
        "চশমা" to "glasses",
        "ব্যাটারি" to "battery",
        "ম্যাপ" to "map",
        "সাহায্য" to "help",
        "সামনে" to "front",
        "এগিয়ে" to "ahead",
        "বাঁ" to "left",
        "বাম" to "left",
        "ডান" to "right",
        "বন্ধ" to "off",
        "চালু" to "on",
        "শুরু" to "start",
        "থামো" to "stop",
        "থামুন" to "stop",
        "চুপ" to "quiet",
        "কোথায়" to "where",
        "আমি" to "i",
        "আমাকে" to "me",
        "আছি" to "am",
        "আছেন" to "are",
        "আছে" to "is",
        "কী" to "what",
        "কি" to "what",
        "যাও" to "go",
        "যাব" to "go",
        "হ্যাঁ" to "yes",
        "ঠিক" to "yes",
        "না" to "no",
        "সংযোগ" to "connect",
        "দিক" to "directions",
        "পথ" to "route"
    ).sortedByDescending { it.first.length }

    /**
     * True when the sentence was written in Devanagari or Bengali, which is
     * what decides whether a destination name should be kept as it was said.
     */
    /**
     * The place name out of "take me to the market", "navigate to Andheri
     * station", or "बाजार जाना है" (which becomes "market go to").
     */
    fun placeFrom(said: String): String {
        val prefixes = listOf(
            "navigate to ", "directions to ", "route to ",
            "change destination to ", "change destination ",
            "set destination to ", "set destination ",
            "take me to ", "go to ", "destination "
        )
        // One trailing space, so a command at the very end of the sentence
        // still matches.
        val padded = "$said "
        for (prefix in prefixes) {
            val at = padded.indexOf(prefix)
            if (at < 0) continue
            val after = padded.substring(at + prefix.length).trim()
            if (after.isNotEmpty()) return after
            // Hindi and Bangla put the place first, so the name is what came
            // before the command words.
            val before = padded.substring(0, at).trim()
                .removePrefix("me ").removePrefix("take me ").removePrefix("please ")
                .removePrefix("i want to go ").removePrefix("the place ")
                .trim()
            if (before.isNotEmpty()) return before
        }
        return ""
    }

    fun hasIndicScript(text: String): Boolean = text.any { ch ->
        Character.UnicodeBlock.of(ch) == Character.UnicodeBlock.DEVANAGARI ||
            Character.UnicodeBlock.of(ch) == Character.UnicodeBlock.BENGALI
    }
}
