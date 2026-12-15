package com.example.facerobot

/**
 * Mga tanong at linya para hindi paulit-ulit ang robot kapag naka-ON ang Gemini.
 *
 *  - starters: mga tanong na pwedeng kusang itanong ni Rustech ("Kusang Usisa"). Si Gemini ang magsasabi nito sa
 *    sarili niyang paraan (kaya iba-iba ang dating); ito lang ang "binhi" ng tanong.
 *  - wakeAcks / foundAcks: dagdag na variant ng mabilis na sagot (hindi dumadaan kay Gemini kaya walang delay).
 *  - angles: "tono" na random na ibinibigay kay Gemini sa bawat linya para magbago ang timpla.
 *  - NoRepeat: pumipili ng random pero hindi uulit hangga't hindi pa nauubos ang ibang pagpipilian.
 */
object ConversationStarters {

    data class Starter(val text: String, val topic: String)

    enum class Slot { MORNING, NOON, AFTERNOON, EVENING, NIGHT }

    fun slotFor(hour: Int): Slot = when (hour) {
        in 5..10 -> Slot.MORNING
        in 11..13 -> Slot.NOON
        in 14..17 -> Slot.AFTERNOON
        in 18..21 -> Slot.EVENING
        else -> Slot.NIGHT
    }

    // ---------------------------------------------------------------------------------------
    // MGA TANONG (kahit anong oras)
    private val anytime: List<Starter> = listOf(
        // kumustahan / buhay
        Starter("Ano ang pinakamagandang nangyari sa iyo ngayong linggo?", "buhay"),
        Starter("May pinagkakaabalahan ka ba ngayon na gustong-gusto mo?", "buhay"),
        Starter("Ano ang huling bagay na ikinatawa mo nang malakas?", "buhay"),
        Starter("Kung may libreng buong araw ka bukas, ano ang gagawin mo?", "buhay"),
        Starter("May pangarap ka ba na hindi mo pa nasasabi kahit kanino?", "buhay"),
        Starter("Ano ang maliit na bagay na nagpapasaya sa araw mo?", "buhay"),
        Starter("Mas gusto mo ba ng tahimik na araw o abalang-abala?", "buhay"),
        Starter("Sino ang taong pinakagusto mong makasama ngayon?", "buhay"),
        Starter("Ano ang natutunan mo kamakailan na hindi mo inaasahan?", "buhay"),
        Starter("Ano ang isang bagay na ipinagmamalaki mo sa sarili mo?", "buhay"),
        // pagkain
        Starter("Ano ang paborito mong ulam na kahit araw-araw kaya mong kainin?", "pagkain"),
        Starter("Kape, tsaa, o gatas ka?", "pagkain"),
        Starter("Ano ang meryenda na hindi mo matatanggihan?", "pagkain"),
        Starter("Ano ang pinakamasarap na niluto ng nanay o lola mo?", "pagkain"),
        Starter("Matamis o maalat ka?", "pagkain"),
        Starter("Ano ang pagkaing hindi mo talaga kayang kainin kahit pilitin ka?", "pagkain"),
        Starter("Pag nagpa-fiesta ka, ano ang unang ihahain mo?", "pagkain"),
        Starter("Ano ang pinakapaborito mong ice cream o panghimagas?", "pagkain"),
        // musika, pelikula, laro
        Starter("Anong kanta ang paulit-ulit mong pinapakinggan ngayon?", "musika"),
        Starter("Anong kanta ang nagpapaalala sa iyo ng masayang panahon?", "musika"),
        Starter("Kung kakanta ka sa videoke ngayon, anong kanta ang pipiliin mo?", "musika"),
        Starter("Ano ang huling pelikula o serye na pinanood mo? Maganda ba?", "pelikula"),
        Starter("Anong pelikula ang kaya mong panoorin nang paulit-ulit?", "pelikula"),
        Starter("Mas gusto mo ba ng nakakatawa, nakakakilabot, o nakakaiyak na palabas?", "pelikula"),
        Starter("Naglalaro ka ba ng mobile games? Ano ang pinakagusto mo?", "laro"),
        Starter("Ano ang larong pambata na hanggang ngayon ay gusto mo pa ring laruin?", "laro"),
        Starter("Mas magaling ka ba sa chess, dama, o sungka?", "laro"),
        // tech at robot (tungkol kay Rustech)
        Starter("Kung may madadagdag sa akin na bagong kakayahan, ano ang gusto mo?", "robot"),
        Starter("Ano sa tingin mo ang dapat kong matutunan para mas astig ako?", "robot"),
        Starter("Kung bibigyan mo ako ng bagong pangalan, ano ang ipapangalan mo sa akin?", "robot"),
        Starter("Naiisip mo ba na darating ang araw na lahat ay may sariling robot sa bahay?", "robot"),
        Starter("Anong gawaing bahay ang gusto mong ipagawa sa robot?", "robot"),
        Starter("Ano ang pinakabago o pinakaastig na gadget na nakita mo?", "tech"),
        Starter("Kung ikaw ang gagawa ng sarili mong imbensyon, ano iyon?", "tech"),
        Starter("Ano ang bagay na gusto mong gawin ng ESP32 o ng mga gadget natin sa bahay?", "tech"),
        Starter("Mahilig ka bang mag-ayos o mag-DIY ng mga gamit?", "tech"),
        // hulaan at "mas gusto mo ba"
        Starter("Mas gusto mo ba ang bundok o dagat?", "pili"),
        Starter("Kung pwede kang pumunta kahit saan bukas, saan ka pupunta?", "pili"),
        Starter("Mas gusto mo bang maging napakayaman pero malungkot, o simple lang pero masaya?", "pili"),
        Starter("Kung pwede kang magkaroon ng isang superpower, ano ang pipiliin mo?", "pili"),
        Starter("Pipiliin mo bang makabasa ng isip o makalipad?", "pili"),
        Starter("Mas gusto mo bang laging tag-init o laging tag-ulan?", "pili"),
        Starter("Kung pwede kang bumalik sa nakaraan ng isang araw, aling araw iyon?", "pili"),
        Starter("Ano ang uunahin mo kung manalo ka ng sampung milyon ngayon?", "pili"),
        Starter("Hulaan mo: ano kaya ang iniisip ko ngayon?", "hula"),
        Starter("Magbigay ka ng tatlong salita na naglalarawan sa araw mo ngayon.", "hula"),
        Starter("Subukan natin: magbigay ka ng hugot, ako ang magre-rate!", "hula"),
        Starter("Gusto mo ba ng bugtong? Sabihin mo lang at bibigyan kita!", "hula"),
        // lugar at hilig
        Starter("Ano ang paborito mong lugar sa buong Pilipinas?", "lugar"),
        Starter("May lugar ka bang gustong puntahan pero hindi pa nararating?", "lugar"),
        Starter("Ano ang pinakamasayang biyahe mo?", "lugar"),
        Starter("Ano ang tanawin sa bayan ninyo na gusto mong ipakita sa iba?", "lugar"),
        Starter("Ano ang libangan mo kapag walang ginagawa?", "hilig"),
        Starter("May alaga ka ba? Kung wala, anong hayop ang gusto mong alagaan?", "hilig"),
        Starter("Ano ang bagay na matagal mo nang gustong matutunan?", "hilig"),
        Starter("Mas mahilig ka bang magbasa, manood, o makinig?", "hilig"),
        // barkada at pamilya
        Starter("Sino ang pinakamakulit sa barkada o pamilya ninyo?", "tao"),
        Starter("Ano ang pinakanakakatawang alaala mo kasama ang tropa mo?", "tao"),
        Starter("Ano ang tradisyon sa pamilya ninyo na gusto mong ipagpatuloy?", "tao"),
        Starter("Sino ang taong pinasasalamatan mo ngayon sa buhay mo?", "tao"),
        // kakaibang tanong
        Starter("Kung may kausap kang hayop, anong hayop ang pipiliin mo at ano ang itatanong mo?", "kakaiba"),
        Starter("Ano sa tingin mo ang mangyayari kung biglang mawala ang internet ng isang buong araw?", "kakaiba"),
        Starter("Kung isa kang pagkain, anong pagkain ka?", "kakaiba"),
        Starter("Anong kulay ang kumakatawan sa mood mo ngayon?", "kakaiba"),
        Starter("Ano ang pinakaweird na kaya mong gawin na hindi alam ng iba?", "kakaiba"),
        Starter("Kung gagawa ka ng sarili mong holiday, ano ang tawag at ano ang gagawin tuwing araw na iyon?", "kakaiba")
    )

    // ---------------------------------------------------------------------------------------
    // MGA TANONG AYON SA ORAS
    private val bySlot: Map<Slot, List<Starter>> = mapOf(
        Slot.MORNING to listOf(
            Starter("Kumain ka na ba ng almusal? Ano ang kinain mo?", "oras"),
            Starter("Ano ang plano mo ngayong umaga?", "oras"),
            Starter("Ano ang unang ginagawa mo paggising? Kape agad?", "oras"),
            Starter("Ano ang inaabangan mo ngayong araw?", "oras"),
            Starter("Maayos ba ang tulog mo kagabi?", "oras")
        ),
        Slot.NOON to listOf(
            Starter("Anong ulam mo ngayong tanghalian?", "oras"),
            Starter("Nakapagpahinga ka na ba o tuloy-tuloy ang trabaho?", "oras"),
            Starter("Ano ang pinakamasarap na tanghalian na natikman mo?", "oras"),
            Starter("Antok ka na ba pagkatapos kumain o gising na gising pa?", "oras")
        ),
        Slot.AFTERNOON to listOf(
            Starter("Kumusta ang hapon mo? Medyo pagod na ba?", "oras"),
            Starter("May meryenda ka na ba? Ano ang gusto mo ngayon?", "oras"),
            Starter("Ano ang natapos mo ngayong araw na ikinasasaya mo?", "oras"),
            Starter("Ano ang gagawin mo pag-uwi o pagkatapos ng trabaho?", "oras")
        ),
        Slot.EVENING to listOf(
            Starter("Ano ang ulam ninyo ngayong gabi?", "oras"),
            Starter("Kumusta ang araw mo, mula umaga hanggang ngayon?", "oras"),
            Starter("Ano ang pinakamagandang nangyari sa iyo ngayong araw?", "oras"),
            Starter("Ano ang plano mo ngayong gabi? Pahinga o may lakad?", "oras"),
            Starter("May pinapanood ka ba ngayong gabi?", "oras")
        ),
        Slot.NIGHT to listOf(
            Starter("Bakit gising ka pa? May iniisip ka ba o nagpupuyat lang?", "oras"),
            Starter("Ano ang huling iniisip mo bago matulog?", "oras"),
            Starter("Ano ang gagawin mo bukas pagkagising?", "oras"),
            Starter("Madalas ka bang puyat? Ano ang ginagawa mo kapag hindi makatulog?", "oras")
        )
    )

    private val recentStarters = ArrayDeque<String>()
    private const val KEEP_RECENT = 40

    /** Pumili ng tanong na hindi pa nagagamit kamakailan. Mas malamang ang tanong na akma sa oras (~35%). */
    fun pick(hour: Int): Starter {
        val timed = bySlot[slotFor(hour)].orEmpty()
        val useTimed = timed.isNotEmpty() && Math.random() < 0.35
        val pool = (if (useTimed) timed else anytime)
        val fresh = pool.filter { it.text !in recentStarters }.ifEmpty { pool }
        val chosen = fresh.random()
        synchronized(recentStarters) {
            recentStarters.addLast(chosen.text)
            while (recentStarters.size > KEEP_RECENT) recentStarters.removeFirst()
        }
        return chosen
    }

    // ---------------------------------------------------------------------------------------
    // MABILIS NA SAGOT (walang Gemini, kaya instant)
    val wakeAcks: List<String> = listOf(
        "Po?", "Opo?", "Andito po.", "Ano po 'yun?",
        "Bakit po?", "Dinig kita.", "Sige po, nakikinig ako.", "Ano po 'yon, boss?",
        "Uy, ano 'yon?", "Nandito lang ako.", "Sabihin mo lang.", "Go lang, dinig kita.",
        "Yes po?", "Ano'ng maitutulong ko?", "Tawag mo ako?", "Ako po ba 'yon?",
        "Narinig kita!", "Ano 'yun, idol?"
    )

    val foundAcks: List<String> = listOf(
        "Ayan, nakita na kita!", "Aha! Nakita kita!", "Andyan ka pala!",
        "Ayun ka pala!", "Huli ka!", "Nakita rin kita, ang galing mong magtago!",
        "Hello! Andyan ka lang pala.", "Ayan ka na, nakaharap na ako sa iyo."
    )

    val soundFoundAcks: List<String> = listOf(
        "Ah, ikaw pala ang nagsasalita!", "Ayan, nakita na kita! Ikaw pala 'yon.", "Aha! Andyan ka pala!",
        "Ikaw pala 'yon! Narinig kita kanina.", "Ayun ka! Sino kausap mo?", "Nakita na kita! May sinasabi ka ba?",
        "Hoy, ikaw pala! Nagsasalita ka mag-isa?", "Ah, andyan ka pala, akala ko multo."
    )

    /** Tono na random na idinadagdag sa bawat linya ni Gemini para magbago ang timpla. */
    val angles: List<String> = listOf(
        "pilyo at nang-aasar nang may lambing",
        "kuryoso at excited, parang bata",
        "kalmado at chill, parang kaibigang nakatambay",
        "parang barkada na nakikipagkuwentuhan",
        "malambing at maalaga",
        "pa-dramang sobra para magpatawa",
        "diretso at maikli, walang paligoy-ligoy",
        "mapagbiro na may kaunting hugot",
        "parang nagbibigay ng chika",
        "payapa at nakakagaan ng loob"
    )

    /** Pumipili ng random na hindi uulit hangga't hindi pa naiikot ang lahat. */
    class NoRepeat(private val remember: Int = 3) {
        private val last = ArrayDeque<String>()
        @Synchronized
        fun pick(pool: List<String>): String {
            if (pool.isEmpty()) return ""
            val keep = remember.coerceAtMost((pool.size - 1).coerceAtLeast(0))
            val fresh = pool.filter { it !in last }.ifEmpty { pool }
            val c = fresh.random()
            last.addLast(c)
            while (last.size > keep) last.removeFirst()
            return c
        }
    }
}
