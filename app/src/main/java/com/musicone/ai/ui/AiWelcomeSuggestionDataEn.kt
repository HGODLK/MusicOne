package com.musicone

import com.musicone.AiWelcomeCategory.*
import com.musicone.AiWelcomeSeason.*
import com.musicone.AiWelcomeSlot.*

/** 英文版靈感句（備用，尚未接入介面）；結構與標籤同中文版，語氣貼近英文母語聽眾日常習慣。 */
internal val aiWelcomeSuggestionPoolEn: List<AiWelcomeSuggestion> by lazy {
    timePool() + scenePool() + moodPool() + genrePool() + artistPool() + listeningPool() +
        playlistPool() + playbackPool() + knowledgePool() + playerUiPoolEn()
}

/** 英文版大標題與副標題池。 */
internal val aiWelcomeHeadingsEn: List<AiWelcomeHeading> by lazy {
    listOf(
        AiWelcomeHeading("What are you in the mood for?", "Tell me how your day feels, or let me pick a few tracks."),
        AiWelcomeHeading("Headphones on?", "We can dig up something new, revisit classics, or just hit play."),
        AiWelcomeHeading("How's the mood right now?", "Upbeat, zoned out, or worn down—there's always a song that fits."),
        AiWelcomeHeading("Something fresh or an old favorite?", "New voices to discover, or straight back to your comfort tracks."),
        AiWelcomeHeading("Not sure what to play?", "Give me a rough vibe and I'll handle the rest."),
        AiWelcomeHeading("Good to see you. Want some music?", "Find tracks, tidy up playlists, or talk records anytime."),
        AiWelcomeHeading("Loud and driving, or soft and calm?", "Energy boost or quiet background company—your call."),
        AiWelcomeHeading("What's been stuck in your head?", "Name an artist you love and I'll trace where that sound goes."),
        AiWelcomeHeading("Got your hands full?", "I can put on something gentle that stays out of your way."),
        AiWelcomeHeading("Lyrics to sink into, or just instruments?", "Great songwriting or pure melody to clear your head."),
        AiWelcomeHeading("What's it like outside today?", "Sun, rain, or grey skies—tell me the vibe and I'll match it."),
        AiWelcomeHeading("Throwback hits or modern indie?", "2000s staples, 80s synth, or fresh bedroom pop."),
        AiWelcomeHeading("Need a little groove?", "Some funk, house, or crisp rock to get things moving."),
        AiWelcomeHeading("Where should your ears go today?", "Warm folk, midnight jazz, or cool minimalist electronics."),
        AiWelcomeHeading("Up for discovering someone new?", "Tell me who you've been playing and I'll find kindred artists."),
        AiWelcomeHeading("Playlists getting a bit messy?", "I can sort them by mood, check overlaps, or clean up duplicates."),
        AiWelcomeHeading("Love a song but can't follow the lyrics?", "I can add line-by-line translations or pronunciation notes."),
        AiWelcomeHeading("Feels like a good day for a real album.", "Tell me your taste and I'll pull together some rich arrangements."),
        AiWelcomeHeading("Don't feel like talking much?", "No small talk—just a couple of steady, comforting songs."),
        AiWelcomeHeading("Heading out for a walk?", "Let's find a few breezy tracks with an easy stride."),
        AiWelcomeHeading("Easy evening for a slow unwind.", "Warm R&B and soul fit the room nicely tonight.", setOf(EVENING, LATE_NIGHT)),
        AiWelcomeHeading("Still up this late?", "Soft, unhurried songs that won't wake the room.", setOf(LATE_NIGHT)),
        AiWelcomeHeading("Everything's quiet past midnight.", "Gentle instrumentals and late-night ballads if sleep won't come.", setOf(LATE_NIGHT)),
        AiWelcomeHeading("Morning. Ready to ease into the day?", "Light, clear tracks to wake up gently.", setOf(DAWN, MORNING)),
        AiWelcomeHeading("Afternoon slump hitting?", "Something groovy to perk up, or mellow to drift through.", setOf(NOON, AFTERNOON)),
        AiWelcomeHeading("Sun's going down. Time to slow down.", "Easy sunset songs to leave the day behind.", setOf(DUSK)),
        AiWelcomeHeading("No rush today.", "Spin a classic record or try a brand-new playlist."),
        AiWelcomeHeading("Chasing a certain sound?", "Describe the feel or instrument—you don't need the exact title."),
        AiWelcomeHeading("Missing lyrics or word-by-word sync?", "Tell me the track and I'll check if another source has them."),
        AiWelcomeHeading("No overthinking—just play something good.", "Tap a prompt below or tell me whatever comes to mind.")
    )
}

/** 時段句。 */
private fun timePool() = aiWelcomePool(TIME) {
    during(DAWN) {
        +"Good morning—give me something soft to wake up to"
        +"Still half asleep, play warm acoustic folk to ease in"
        +"Morning coffee music with gentle fingerpicked guitar"
        +"Bright, sunny pop to go with breakfast"
        +"Steady electronic beats for an early morning run"
        +"Breezy indie folk for an early walk outside"
        +"Upbeat but not jarring songs for an early start"
        +"Quiet piano pieces while the streets are still empty"
        +"Light melodies to shake off sleep while getting ready"
        +"Smooth vocals for the morning train ride"
        +"Easy ambient instrumentals for a morning stretch"
        +"Warm morning jazz that feels like fresh coffee"
        +"Nothing too loud yet—just gentle morning folk"
        +"Bright 80s City Pop to start the morning off right"
        +"Crisp indie rock for a breezy morning bike ride"
        +"Familiar oldies I can hum along to as I wake up"
        +"Relaxed Bossa Nova while making breakfast"
        +"Calm acoustic instrumentals with a cup of morning tea"
        +"Soothing tracks to keep the morning rush stress-free"
        +"Feel-good indie pop for a cheerful morning"
        +"Airy ambient music as early sunlight hits the room"
        +"Quiet acoustic guitar before having to talk to anyone"
        +"Gentle, bright morning tracks that never rush"
        +"Clear, open instrumentals to watch the sunrise to"
        +"Soft female vocals for a chilly early morning"
        +"Fun vintage disco while tidying up the place early"
        +"Unforced morning songs for an unhurried stroll"
        onWeekend {
            +"Lazy tracks for staying in bed on a weekend morning"
            +"Soft instrumentals for sleeping in on the weekend"
        }
    }
    during(MORNING) {
        +"Bright indie pop to match a sunny morning"
        +"Smooth funk grooves to cure the mid-morning slump"
        +"Warm instrumentals for quiet reading this morning"
        +"Easygoing pop for running errands around town"
        +"Classic soul to pair with a mid-morning coffee"
        +"Warm acoustic songwriting by a sunny window"
        +"Gentle neoclassical tracks for a slower morning pace"
        +"Crisp indie rock for riding through quiet streets"
        +"Two upbeat songs for a quick mid-morning breather"
        +"Light, cheerful melodies for a walk in the park"
        +"Sunny oldies to keep a good morning mood going"
        +"Inspiring ambient music while sketching or journaling"
        +"Smooth road folk for a morning drive"
        +"Clean instrumental jazz to keep my head clear"
        +"Delicate acoustic music while sipping morning tea"
        +"Stylish City Pop for browsing shops this morning"
        +"Easy, mindless pop when I just want background sound"
        +"Breezy Bossa Nova while prepping lunch early"
        +"Timeless classics everyone enjoys on a family outing"
        +"Restrained solo piano for a rainy morning"
        +"Bright Japanese pop to bring back some spark"
        +"Groovy oldies for organizing my desk this morning"
        +"Wide-open anthems for a morning hike"
        +"Fresh folk vocals that feel like a morning breeze"
        +"Short, punchy tracks while waiting in line"
        +"Flowing melodies for a calm, steady morning"
        +"Rich vocal jazz with crisp morning clarity"
        onWeekend {
            +"Slow, cozy R&B for a late weekend morning"
            +"Upbeat grooves for weekend morning cleaning"
        }
    }
    during(NOON) {
        +"Easygoing midday songs after lunch"
        +"Cool indie electronics to beat the midday glare"
        +"Gentle ambient music for a twenty-minute noon nap"
        +"Clean acoustic guitar for zoning out by the window"
        +"Playful jazz tunes for a relaxed lunch break"
        +"Soft piano for resting my eyes without falling asleep"
        +"Unrushed tracks for a quick midday walk outside"
        +"Steady, lullaby-soft instrumentals for a midday rest"
        +"Crisp funk with an iced coffee at noon"
        +"Breezy coastal pop for a warm midday"
        +"Minimalist guitar solos for a quiet lunch break"
        +"Light background tunes while eating lunch"
        +"Sweet, gentle pop for waking up from a noon nap"
        +"Headphone-friendly tracks to tune out noon traffic"
        +"Balanced baroque pieces for quiet midday reading"
        +"Warm, nostalgic ballads for a soft midday mood"
        +"Peaceful acoustic instrumentals over noon tea"
        +"Upbeat tracks on my way to meet friends for lunch"
        +"Laid-back folk for a slow post-lunch stroll"
        +"Simple melodies to clear my mind for ten minutes"
        +"Sweet, understated acoustic vocals for midday"
        +"Warm California pop for a bright sunny noon"
        +"Still, cooling instrumentals when midday feels restless"
        +"A gentle boost to get moving again after noon break"
        +"Smooth modern R&B to switch up my midday vibe"
        +"Soft folk duets without any heavy bass"
        +"Relaxed Latin jazz instead of regular pop at noon"
        onWeekend {
            +"Slow jazz while lounging on a weekend afternoon"
            +"Cheerful oldies while cooking a big weekend lunch"
        }
    }
    during(AFTERNOON) {
        +"Catchy grooves to beat the afternoon drowsiness"
        +"Lazy Bossa Nova while sitting in afternoon sun"
        +"Warm vocal jazz for a quiet afternoon tea"
        +"Soft indie folk as an afternoon breeze blows in"
        +"Light, lively indie pop that keeps me awake"
        +"Smooth classic rock for an afternoon drive"
        +"Gentle chamber music for reading or daydreaming"
        +"Subtle Lo-Fi beats for an afternoon cafe session"
        +"Bright synth-pop for a 3 PM energy lift"
        +"Moody British rock for a sudden afternoon shower"
        +"Breezy City Pop while wandering around town"
        +"Warm acoustic sets for a peaceful afternoon"
        +"Building drum grooves to warm up for a workout"
        +"Comforting slow jams for sinking into the couch"
        +"Cinematic film scores full of afternoon drama"
        +"Bittersweet indie tracks under cloudy afternoon skies"
        +"Carefree songs for walking home after seeing friends"
        +"Punchy pop-punk when I can't afford to nap"
        +"Expressive piano works for afternoon inspiration"
        +"Organic, natural-sounding music on the park lawn"
        +"Bouncy vintage funk with great afternoon basslines"
        +"Tracks that gently open up toward late afternoon"
        +"Crisp Cantopop classics on the balcony this afternoon"
        +"Hidden-gem singles with clever afternoon textures"
        +"Steady folk tunes while working with my hands"
        onWeekend {
            +"Classic albums to spin on a slow weekend afternoon"
            +"Bright, happy pop for a sunny weekend afternoon"
        }
    }
    during(DUSK) {
        +"Warm, romantic folk as the sky starts to dim"
        +"Sweeping post-rock for watching the sunset"
        +"Tracks to wash off the day on the walk home"
        +"Nostalgic indie rock for a breezy evening bike ride"
        +"Lush Dream Pop to match a colorful sunset sky"
        +"Sincere old ballads when dusk softens the mood"
        +"Steady-tempo tracks for an evening jog"
        +"Calm, smooth songs for heavy sunset traffic"
        +"Warm, cozy tunes playing while making dinner"
        +"Romantic City Pop up on a rooftop at dusk"
        +"Rich, warm soul music as the evening cools down"
        +"Something comforting the second I walk through the door"
        +"Breezy tracks as soft as dusk wind by the river"
        +"Long, quiet instrumentals as the sun slips away"
        +"Gentle slow songs for sitting quietly at twilight"
        +"Fun warm-up tracks before meeting friends tonight"
        +"Light songs for an easy walk right after dinner"
        +"City jazz and Neo-Soul as streetlights flick on"
        +"Headphone tracks just for myself on the sunset train"
        +"Hazy neo-psychedelia as twilight turns deep purple"
        +"Simple, healing songs after a long day out"
        +"Intimate acoustic vocals without heavy production"
        +"Open, liberating folk-rock for a sunset drive"
        +"Warm classic jazz as indoor lamps turn on"
        +"Bittersweet melodies as the last light fades"
        onWeekend {
            +"Cheerful tracks heading to a weekend dinner"
            +"Classic Hong Kong pop on a breezy weekend dusk"
        }
    }
    during(EVENING) {
        +"Smooth R&B to finally unwind at home tonight"
        +"Moody jazz to match the city lights outside"
        +"Soft, pleasant melodies for an evening walk"
        +"Retro pop to sway to after a hot evening shower"
        +"Tipsy, grooving soul for a quiet drink tonight"
        +"Atmospheric scores before putting on an old movie"
        +"Steady electronic beats for a brisk night run"
        +"Immersive synthwave for driving across the city"
        +"Honest Mandarin ballads for shifting evening moods"
        +"Cool, restrained Nordic indie for tonight"
        +"Mellow Lo-Fi beats while scrolling in bed tonight"
        +"Storytelling blues like sitting in a quiet bar"
        +"Gentle folk to set the day's noise aside"
        +"Minimalist piano while sitting quietly at my desk"
        +"Live rock energy to let some steam off tonight"
        +"Sweet, romantic duets for a cozy night together"
        +"Slow-tempo indie pop as the night settles down"
        +"Lighthearted tunes on the walk back from night market"
        +"Spacious, atmospheric tracks on the balcony tonight"
        +"Quiet music to wind down half an hour before bed"
        +"Hidden-gem night tracks instead of the usual hits"
        +"Warm acoustic guitar while rain taps the window"
        +"Just surround me with great melodies tonight"
        +"Comforting tracks after wrapping up late evening work"
        +"Classic evening ballads that sound richer after dark"
        onWeekend {
            +"Feel-good dance tracks for a long weekend night"
            +"Groovy party songs for hanging out on the weekend"
        }
    }
    during(LATE_NIGHT) {
        +"Soft, unhurried ballads for still being up late"
        +"Steady sleep piano when my mind won't shut off"
        +"Deeply atmospheric tracks that don't feel heavy"
        +"Minimalist instrumentals for wide-awake midnight hours"
        +"Clean, quiet bedtime folk in a silent city"
        +"Warm oldies keeping fellow night owls company"
        +"Whisper-close vocals in a dark room late at night"
        +"Steady, soothing tracks for a midnight drive home"
        +"Flowing ambient pieces when sleep just won't come"
        +"Songs that understand sudden midnight loneliness"
        +"Hazy, blues-tinged slow jams past midnight"
        +"Low-key ambient electronics when loud music hurts"
        +"What fits five quiet minutes parked in the car late?"
        +"Gentle guitar pieces for resting my eyes at 2 AM"
        +"Calm, natural rhythms to quiet a restless night"
        +"Timeless vinyl-era records for late-night nostalgia"
        +"Quiet, spare pieces for a midnight glass of water"
        +"Pure melody for comfort without any preachy lyrics"
        +"Slow-building post-rock made for deep midnight hours"
        +"Overlooked gems that only click late at night"
        +"Soft piano for journaling quietly past midnight"
        +"Steadiest, softest lullabies at 4 AM"
        +"Whisper-light songs behind noise-canceling headphones"
        +"Late-night jazz to pair with soft midnight rain"
        +"Warm, healing ballads when staying up wears me out"
        onWeekend {
            +"Dreamy night-walk music for a late weekend night"
            +"Deep-cut album tracks for an unhurried weekend dawn"
        }
    }
}

/** 場景與生活片段。 */
private fun scenePool() = aiWelcomePool(SCENE) {
    +"Easy-paced tracks for stepping out on a walk"
    +"Immersive songs for zoning out on the subway"
    +"Steady, driving rock for a long highway trip"
    +"Warm jazz or folk for a cozy rainy day indoors"
    +"Clean, sparkling songs right after the rain stops"
    +"Breezy, flowing tracks for a windy walk outside"
    +"Soft, bright pop to lift a grey overcast day"
    +"Sunny, feel-good songs for a clear blue sky"
    +"Consistent BPM tracks for a steady-pace run"
    +"Hard-hitting songs for a heavy gym session"
    +"Slow, breathing instrumentals for yoga or stretching"
    +"Crisp indie pop for biking through neighborhood streets"
    +"Album deep cuts for resting on a long train or flight"
    +"Slow, sultry R&B while soaking in the bath"
    +"Big sing-along hits for belting in the shower"
    +"Warm, lively tunes for cooking dinner at home"
    +"Snappy funk to get me moving while cleaning up"
    +"Wordless piano or classical for quiet reading"
    +"Steady Lo-Fi beats for deep focus and creative work"
    +"Warm folk sing-alongs around a campfire with friends"
    +"Breezy Bossa Nova on a picnic blanket outdoors"
    +"Tasteful party tracks that set an easy social vibe"
    +"Mellow vocal jazz sitting alone by a cafe window"
    +"Warm, comforting songs for settling into a new home"
    +"Jubilant tracks to celebrate finishing a big milestone"
    +"Wandering indie music for exploring an unfamiliar city"
    +"Breezy surf rock or electronics by the ocean"
    +"Sweeping instrumentals at the top of a mountain hike"
    +"Sweet, understated love songs for walking together"
    +"Gentle goodbye songs after seeing a friend off"
    +"Honest, comforting ballads after a fresh breakup"
    +"Nostalgic classics for wandering through old town streets"
    +"Minimalist ambient soundscapes for quiet meditation"
    +"Delicate Eastern instrumentals over a pot of tea"
    +"High-energy synth or rock while gaming"
    +"Crisp classic rock for riding out into the countryside"
    +"Gentle timeless oldies for driving with older family"
    +"Expansive post-rock while watching clouds drift by"
    +"Turning headphones up on the train to shut out work"
    +"Airy instrumentals waiting for dawn by the water"
    +"Easy crowd-pleasing duets to warm up before karaoke"
    +"Big anthems to belt out alone in the car"
    +"Slow, groovy soul when a little tipsy"
    +"Rich album tracks for doing nothing at all indoors"
    +"Light, breezy songs to collapse onto the couch to"
    +"Hazy Dream Pop for a thick foggy morning"
    +"Dramatic film scores during an indoor thunderstorm"
    +"Ultra-slow, soothing tracks when tossing and turning"
    +"Quiet instrumental sketches browsing a bookshop"
    +"Gentle ballads on the last train home"
    +"Nostalgic favorites on the way to meet old friends"
    +"Warm vinyl-era jazz under a single living room lamp"
    +"Ten minutes of calm songs staring out the window"
    +"Crisp indie pop walking out for a warm drink"
    +"Clean minimalist pieces before or after a gallery visit"
    during(DUSK, EVENING) {
        +"City-lit tracks for rooftop air and skyline views"
        +"Easy acoustic tunes for an evening bike ride"
        +"Punchy electronic beats for a riverside night run"
        +"Authentic live jazz for a quiet evening bar"
    }
    during(EVENING, LATE_NIGHT) {
        +"One quiet song sitting in the parked car late"
        +"Comforting tracks heading home from late overtime"
        +"Ten minutes of soft whispers before falling asleep"
    }
    during(DAWN, MORNING) {
        +"Gentle songs to ease into the morning commute"
        +"Fresh folk as early sun fills the bedroom"
    }
    during(NOON, AFTERNOON) {
        +"Slow acoustic tunes for dozing in afternoon sun"
        +"Bright pop to freshen up an afternoon indoors"
    }
    inSeason(SPRING) {
        +"Bright, blooming melodies for a spring walk"
        +"Soft, damp piano pieces for gentle spring rain"
        +"Breezy Japanese folk in warm spring air"
    }
    inSeason(SUMMER) {
        +"Crisp, soda-pop-fresh songs for a hot summer day"
        +"Carefree surf rock for summer beach breezes"
        during(NOON, AFTERNOON) { +"Lazy pop with AC and watermelon on a summer afternoon" }
        during(DUSK, EVENING) { +"Warm nostalgic oldies on a summer night stroll" }
    }
    inSeason(AUTUMN) {
        +"Gentle, crisp folk for walking on autumn leaves"
        +"Rich vintage jazz as cool autumn winds pick up"
        during(NOON, AFTERNOON) { +"Mellow jazz pop with warm coffee on an autumn afternoon" }
    }
    inSeason(WINTER) {
        +"Cozy, warming ballads curled up under a winter blanket"
        +"Clear, quiet piano watching winter snow outside"
        +"Rich folk or R&B on a freezing winter night"
    }
    onWeekend {
        +"Cozy classics for doing nothing on the weekend"
        +"Happy, bright tunes driving out for a weekend camp"
        +"Free-spirited road playlist for a weekend drive"
        +"Fun dance grooves for a laid-back weekend night"
    }
}

/** 心情與情緒共鳴。 */
private fun moodPool() = aiWelcomePool(MOOD) {
    +"Feeling restless—play something to calm my nerves"
    +"Got a lump in my throat—find slow songs that get it"
    +"In a great mood today! Play bright, joyful tracks"
    +"Feeling low and stuck—something gentle, not fake"
    +"Stressed out today—music that lets me breathe deep"
    +"A bit lonely right now—warm voices like close company"
    +"Feeling empty inside—thick, comforting slow songs"
    +"Nostalgic out of nowhere—old melodies from younger days"
    +"Lost about what's next—grounded songs with quiet strength"
    +"Need to blow off steam—loud, honest hard rock"
    +"Too tired to talk—calm, steady background company"
    +"Head feels scattered—cool, crisp instrumentals to focus"
    +"Life feels flat—give me a track that sparks something"
    +"Randomly happy today—sweet little tunes to match it"
    +"At peace right now—songs as smooth as water"
    +"Want cool, solitary beauty without feeling gloomy"
    +"Slip into a quiet, mysterious soundscape"
    +"Buried in chores—wide, open songs to breathe again"
    +"Ready to let something go—gentle songs of closure"
    +"Missing someone right now—tender love songs, not melodrama"
    +"Simple, direct joy—crisp pop-rock with zero pretension"
    +"Emotions stuck halfway—music that pulls the feeling out"
    +"Need a spark without all the noise"
    +"Songs that make the world feel kinder again"
    +"Shut my brain off for thirty minutes with pure ambience"
    +"Feeling quietly proud—groovy songs with a little swagger"
    +"Missing that fearless youth—earnest, wide-eyed tracks"
    +"Words I can't say—songs with lyrics that say it better"
    +"Running on empty—vibrant funk to recharge my batteries"
    +"Torn and conflicted—songs full of emotional tension"
    +"No motivational speeches—just genuinely relaxing songs"
    +"Missing a little romance—warm, tipsy love songs"
    +"Holding back tears—songs that finally let it out"
    +"Need clarity and cool heads—sharp minimal electronics"
    +"Mood clearing up like sunshine—bright, open folk"
    +"Want to get away from here—open-road songs"
    +"Fired up today—driving rock with smart arrangements"
    +"Lighter after a good cry—warm, quiet closing songs"
    +"Dry humor and clever lyrics that make me smile"
    +"World's too loud—just voice, strings, and breathing room"
    +"Thinking something through—steady tunes that don't intrude"
    +"Can't get motivated—songs that slowly warm me up"
    +"Need quiet courage for one big step forward"
    +"Feel like humming along—catchy choruses I know fast"
    +"Floating untethered—earthy folk to bring me back down"
    +"Mind racing—steady, grounded piano patterns"
    +"Feeling rebellious—carefree songs that ignore the rules"
    +"Strangely moved—delicate tracks to match the moment"
    +"Skip the heartbreak—play songs about walking away free"
    +"Made it through a rough patch—lighthearted victory tracks"
    +"Get lost in a beautiful daydream—hazy Dream Pop"
    +"Stillness inside—poetic instrumentals with plenty of space"
    +"Things are looking up—warm, hopeful songs"
    +"Treating myself gently today—my coziest comfort sounds"
    +"Want to shout along—explosive live rock energy"
    +"Carrying small worries—folk that lets my guard down"
    +"Skip the deep analysis—pure, direct, joyful energy"
    +"Hurt and tired of explaining—quiet music that just listens"
    +"Quietly grounded today—warm, bright acoustic guitar"
    +"Just a hint of sweetness—light, un-cheesy love tunes"
    +"Bittersweet acceptance—songs with a lingering aftertaste"
    +"Done being an adult today—playful, quirky little tracks"
    +"Carried by a big melody—sweeping, gentle arrangements"
    +"Remembering an old chapter—vintage nostalgia"
    +"Drifting off track—tight drum grooves to snap back"
    +"Sadness with real beauty—never cheap or cliché"
    +"Today feels worth marking—songs with real weight"
    +"Shifting skies inside—tracks that build from dark to light"
    +"Toss worries aside—carefree vintage disco grooves"
    +"Quiet longing held inside—restrained, deep classics"
    +"Unexplained ache—slow cello pieces to smooth it out"
    +"Bring back excitement for life—vivid, lively songs"
    +"Totally zoned out—floating cloud-like ambient tracks"
    +"Not pleasing anyone today—sharp, unapologetic indie"
    +"Nothing weighing on me—light acoustic sketches"
    +"Brain is fried—simple, unmistakably pretty melodies"
    +"Longing for somewhere far—travel-stained acoustic sounds"
    +"Hit by sudden tenderness—equally delicate tracks"
    +"Quiet fire inside—anthemic rock that builds momentum"
    +"Want today to move in slow motion—cinematic scores"
    +"Tired of routine—songs smelling like open wind"
    +"Just keep me company softly—warm, human vocals"
}

/** 曲風與年代風格。 */
private fun genrePool() = aiWelcomePool(GENRE) {
    +"Hidden-gem Japanese City Pop tracks worth hearing"
    +"Laid-back Bossa Nova or mellow acoustic jazz"
    +"Classic 80s and 90s Hong Kong Cantopop hits"
    +"Sincere Chinese indie folk that ages well"
    +"Sweeping classic post-rock that builds slowly"
    +"Approachable classical piano pieces to ease into"
    +"Warm, slightly tipsy modern R&B or Neo-Soul"
    +"Classic rock tracks with unforgettable guitar solos"
    +"Airy, finely arranged Japanese indie female vocals"
    +"Calm, non-distracting Lo-Fi Beats"
    +"2000s Mandopop classics from a golden era"
    +"Melodic Britpop and British rock with sharp arrangements"
    +"Fresh modern City Pop made in recent years"
    +"Hazy, lush Shoegaze to sink into"
    +"Warm, vinyl-textured vintage jazz records"
    +"Retro 80s Synthwave with glowing analog tones"
    +"Lazy, cinematic French chanson classics"
    +"Irresistible vintage funk that makes you nod along"
    +"Warm, woody fingerstyle acoustic guitar instrumentals"
    +"Crisp, clean Nordic indie pop melodies"
    +"Smooth, easy-on-the-ears Chillwave or soft electronics"
    +"Unadorned Mandarin folk like busking on a street corner"
    +"Rich, soulful vocals drenched in classic blues"
    +"Lyrical chamber pieces led by cello and violin"
    +"Bouncy Nu-Disco for walking or head-nodding"
    +"Dream Pop best heard through good headphones"
    +"Hazy 60s and 70s psychedelic rock gems"
    +"Underground indie female singer-songwriters"
    +"Grand orchestral film scores full of drama"
    +"Bouncy, joyful vintage soul tracks"
    +"Intimate vocal jazz with lots of breathing room"
    +"Bright, warm 80s synth-pop favorites"
    +"Downtempo funk where drums and bass lock tight"
    +"Quiet, minimalist modern neoclassical piano"
    +"Poetic tracks from Taiwan's 70s campus folk wave"
    +"Cool, sci-fi-tinged ambient electronics"
    +"Steady, timeless Motown and classic soul"
    +"Light, swinging jazz standards to start with"
    +"Strong modern Cantopop tracks worth discovering"
    +"Warm, heartfelt Taiwanese Hokkien classics"
    +"Beloved Japanese anime soundtracks and themes"
    +"Hidden gems from Japanese indie bands"
    +"Smooth Korean R&B and indie tracks"
    +"Unforgettable K-drama or J-drama OSTs"
    +"Catchy, breezy classic K-Pop dance songs"
    +"Warm, lively Spanish-language pop tracks"
    +"Gentle Brazilian Portuguese Bossa Nova classics"
    +"Catchy modern French pop beyond old chanson"
    +"Cold, ethereal Icelandic indie and post-rock"
    +"Stunning instrumental themes from video game OSTs"
    +"Early classics of Chinese rock music"
    +"Iconic bands from Hong Kong's rock golden age"
    +"Standout indie bands from Taiwan's music scene"
    +"Modern instrumental music using Eastern instruments"
    +"Gentle, melodic British folk tunes"
    +"Groovy modern House dance tracks"
    +"Smooth old-school East Coast jazz hip-hop"
    +"Crisp, intricate Math Rock guitar work"
    +"High-energy, anthemic pop-punk favorites"
    +"Classical-meets-electronic crossover pieces"
    +"Richly arranged 90s love ballads that never age"
    +"Albums with brilliant jazz piano improvisation"
    +"Psychedelic-leaning indie synth-pop"
    +"Accessible, warm jazz guitar tracks"
    +"Cool, atmospheric British Trip-Hop classics"
    +"Deep-groove 70s soul cuts"
    +"Warm, clean Mandarin male singer-songwriters"
    +"Evocative New Age instrumentals"
    +"Modern jazz fused with electronic beats"
    +"Youthful Taiwanese band rock ballads"
    +"Warm, grounded country folk storytelling"
    +"Groovy Japanese funk and urban pop"
    +"Smoky, laid-back Western indie female vocals"
    +"Timeless songs from classic movie soundtracks"
    +"Indie rock weaving guitars and synths together"
    +"Tense, stylish post-punk revival tracks"
    +"Infectious vintage disco classics"
    +"Pure, quiet classical string quartets"
    +"Sunny pop tracks with crisp Latin rhythms"
    +"Polished, smooth contemporary R&B"
    +"Distinctive, unmistakable indie female voices"
    +"Heartwarming animated film score favorites"
    +"Warm acoustic Nordic folk-rock"
    +"Traditional vocal jazz like black-and-white cinema"
    +"Symphonic pop-rock epics"
    +"Playful Japanese instrumental rock"
    +"Neon-lit modern synth-pop"
    +"Pure harp or classical guitar to close my eyes to"
}

/** 相似藝人推薦：保留西語代表並確保每條包含指引詞。 */
private fun artistPool() = aiWelcomePool(ARTIST) {
    // International & Latin (including 5 required Spanish-language artists)
    artist("Rosalía", "Love Rosalía's bold flamenco pop—who else sounds similar?")
    artist("Bad Bunny", "Into Bad Bunny's Latin trap and reggaeton—any similar artists?")
    artist("Soda Stereo", "Love Soda Stereo's classic Latin rock—what other bands fit?")
    artist("Celia Cruz", "Adore Celia Cruz's joyful salsa—who else brings that energy?")
    artist("Silvio Rodríguez", "Love Silvio Rodríguez's poetic trova—any similar songwriters?")
    artist("Taylor Swift", "Love Taylor Swift's folk storytelling albums—who else is similar?")
    artist("Adele", "Love Adele's powerhouse soul voice—any other singers like her?")
    artist("Ed Sheeran", "Enjoy Ed Sheeran's acoustic storytelling—who else sounds similar?")
    artist("Billie Eilish", "Into Billie Eilish's hushed dark pop—any similar artists?")
    artist("Lana Del Rey", "Love Lana Del Rey's cinematic nostalgia—who else feels like that?")
    artist("Bruno Mars", "Love Bruno Mars's retro funk—any other artists with that groove?")
    artist("The Weeknd", "Into The Weeknd's 80s synth R&B—who else is similar?")
    artist("Dua Lipa", "Love Dua Lipa's sleek disco pop—any similar artists?")
    artist("Michael Jackson", "Love Michael Jackson's pop classics—who else from that era fits?")
    artist("Coldplay", "Miss Coldplay's soaring early Britpop—what other bands are similar?")
    artist("Oasis", "Love Oasis's big sing-along rock—any other bands like that?")
    artist("Radiohead", "Hooked on Radiohead's moody alt-rock—who else sounds similar?")
    artist("The Beatles", "Love The Beatles' timeless songwriting—what other bands fit?")
    artist("Queen", "Adore Queen's theatrical rock anthems—any similar bands?")
    artist("Pink Floyd", "Love Pink Floyd's sprawling psych rock—who else is similar?")
    artist("Nirvana", "Into Nirvana's raw grunge sound—any other bands like that?")
    artist("David Bowie", "Love David Bowie's art-rock chameleon style—who else is similar?")
    artist("Linkin Park", "Love Linkin Park's driving rock—any similar bands to try?")
    artist("Cigarettes After Sex", "Love Cigarettes After Sex's hazy Dream Pop—who else sounds similar?")
    artist("Norah Jones", "Love Norah Jones's cozy cafe jazz—any other singers like her?")
    artist("Laufey", "Adore Laufey's fresh jazz pop—any similar young songwriters?")
    artist("John Mayer", "Love John Mayer's bluesy guitar pop—who else sounds similar?")
    artist("Jason Mraz", "Enjoy Jason Mraz's sunny acoustic grooves—any similar singers?")
    artist("John Lennon", "Love John Lennon's heartfelt melodies—who else writes like that?")
    artist("Bob Dylan", "Love Bob Dylan's poetic folk—any other songwriters similar?")
    artist("Leonard Cohen", "Adore Leonard Cohen's deep, poetic voice—who else is similar?")
    artist("Daft Punk", "Love Daft Punk's sleek French electronic—any similar duos or acts?")
    artist("Frank Ocean", "Hooked on Frank Ocean's fluid alt-R&B—who else sounds similar?")
    artist("SZA", "Love SZA's candid modern R&B—any other singers like her?")
    artist("Kendrick Lamar", "Admire Kendrick Lamar's lyrical hip-hop—who else is similar?")
    artist("Eminem", "Love Eminem's sharp storytelling rap—any similar artists?")
    artist("Amy Winehouse", "Love Amy Winehouse's smoky retro soul—who else sounds similar?")
    artist("Lady Gaga", "Love Lady Gaga's bold dance-pop—any other artists like her?")
    artist("Rihanna", "Into Rihanna's effortless pop R&B—who else has similar vibes?")
    artist("Beyoncé", "Love Beyoncé's powerhouse R&B—any other singers like her?")
    artist("Ariana Grande", "Love Ariana Grande's silky R&B vocals—who else is similar?")
    artist("Harry Styles", "Enjoy Harry Styles's retro pop-rock—any similar artists?")
    artist("Imagine Dragons", "Love Imagine Dragons' anthemic rock—what other bands fit?")
    artist("Maroon 5", "Like Maroon 5's funky pop—any similar bands to check out?")
    artist("OneRepublic", "Love OneRepublic's sweeping pop-rock—any other bands like that?")
    artist("The Smiths", "Love The Smiths' jangly indie rock—who else sounds similar?")
    artist("The Cure", "Into The Cure's moody post-punk pop—any similar bands?")
    artist("Blur", "Love Blur's witty Britpop—what other bands from that scene fit?")
    artist("Led Zeppelin", "Love Led Zeppelin's heavy classic rock—any similar legends?")
    artist("The Rolling Stones", "Love The Rolling Stones' bluesy rock—who else sounds like that?")
    artist("Stevie Wonder", "Love Stevie Wonder's joyful classic soul—any other legends like him?")
    artist("Miles Davis", "Love Miles Davis's cool jazz—who else in jazz is similar?")
    artist("Ella Fitzgerald", "Adore Ella Fitzgerald's timeless jazz voice—any other classics?")
    artist("Nina Simone", "Love Nina Simone's fierce, soulful jazz—who else sounds similar?")
    artist("Aretha Franklin", "Love Aretha Franklin's soaring soul—any other singers like her?")
    artist("Marvin Gaye", "Love Marvin Gaye's velvet classic soul—who else is similar?")
    artist("Prince", "Love Prince's funky genius—any other artists with similar flair?")
    artist("Fleetwood Mac", "Adore Fleetwood Mac's warm soft rock—any similar bands?")
    artist("Arctic Monkeys", "Into Arctic Monkeys' sharp indie rock—who else sounds similar?")
    artist("The Strokes", "Love The Strokes' garage rock cool—any other bands like that?")
    artist("Tame Impala", "Love Tame Impala's psychedelic synth rock—who else is similar?")
    artist("Vampire Weekend", "Enjoy Vampire Weekend's upbeat indie pop—any similar bands?")
    artist("Bon Iver", "Love Bon Iver's layered indie folk—who else sounds similar?")
    artist("Phoebe Bridgers", "Into Phoebe Bridgers's bittersweet folk—any similar artists?")
    artist("Mitski", "Love Mitski's raw indie songwriting—who else writes like that?")
    artist("Clairo", "Like Clairo's cozy bedroom pop—any similar artists to try?")
    artist("Mac DeMarco", "Love Mac DeMarco's slacker indie—who else sounds like that?")
    artist("Khruangbin", "Love Khruangbin's dreamy instrumental grooves—any similar bands?")
    artist("Jack Johnson", "Enjoy Jack Johnson's breezy surf folk—who else sounds similar?")
    artist("Damien Rice", "Love Damien Rice's raw acoustic folk—any other singers like him?")
    artist("Keane", "Love Keane's soaring piano rock—what other bands are similar?")
    artist("Snow Patrol", "Like Snow Patrol's emotional British rock—any similar bands?")
    artist("Sting", "Love Sting's polished pop-rock and jazz hints—who else is similar?")
    artist("Joni Mitchell", "Adore Joni Mitchell's poetic folk—any other songwriters like her?")
    artist("Simon & Garfunkel", "Love Simon & Garfunkel's warm harmonies—who else is similar?")
    artist("Carpenters", "Love Carpenters' tender 70s classics—any other acts like that?")
    artist("ABBA", "Love ABBA's sparkling pop hooks—who else from that era is similar?")
    artist("Bee Gees", "Love Bee Gees' golden disco grooves—any similar classic bands?")
    artist("Gorillaz", "Into Gorillaz's genre-blending alt-pop—who else sounds similar?")
    artist("Muse", "Love Muse's dramatic alt-rock—what other bands sound like that?")
    artist("Green Day", "Love Green Day's punchy punk rock—any other bands like that?")
    artist("Foo Fighters", "Enjoy Foo Fighters' driving rock—any similar bands to listen to?")
    artist("Red Hot Chili Peppers", "Love Red Hot Chili Peppers' funk rock—who else sounds similar?")
    artist("U2", "Love U2's widescreen stadium rock—any other bands like that?")
    artist("Depeche Mode", "Into Depeche Mode's dark synth-pop—who else sounds similar?")
    artist("Björk", "Adore Björk's boundary-pushing art pop—any similar artists?")
    artist("Sigur Rós", "Love Sigur Rós's ethereal Icelandic post-rock—who else is similar?")
    artist("Explosions in the Sky", "Love Explosions in the Sky's soaring post-rock—any similar bands?")
    artist("Ludovico Einaudi", "Love Ludovico Einaudi's gentle piano—any similar composers?")
    artist("Max Richter", "Into Max Richter's emotional neoclassical works—who else is similar?")
    artist("Hans Zimmer", "Love Hans Zimmer's epic film scores—what other composers fit?")
    artist("Ennio Morricone", "Adore Ennio Morricone's timeless film themes—who else is similar?")
    artist("João Gilberto", "Love João Gilberto's pure Bossa Nova—any similar artists?")
    artist("Buena Vista Social Club", "Love Buena Vista Social Club's Cuban warmth—who else is similar?")
    artist("Natalia Lafourcade", "Adore Natalia Lafourcade's Latin folk—any similar artists?")
    artist("Jorge Drexler", "Love Jorge Drexler's warm poetic songs—who else sounds similar?")
    artist("Stromae", "Into Stromae's smart French electro-pop—who else is similar?")
    artist("Édith Piaf", "Love Édith Piaf's classic French chanson—any other singers like her?")
    artist("Serge Gainsbourg", "Into Serge Gainsbourg's cool French pop—who else is similar?")
    artist("Kacey Musgraves", "Love Kacey Musgraves's breezy country pop—any similar artists?")
    artist("Johnny Cash", "Love Johnny Cash's timeless outlaw country—who else is similar?")
    artist("Hozier", "Love Hozier's soulful indie folk—any other artists like him?")
    artist("Florence + The Machine", "Love Florence + The Machine's dramatic indie—who else is similar?")
    artist("Lord Huron", "Into Lord Huron's cinematic folk-rock—what other bands fit?")
    artist("Bonobo", "Love Bonobo's warm downtempo electronics—any similar producers?")
    artist("Tycho", "Enjoy Tycho's sunny ambient electronics—who else sounds similar?")
    artist("Kaytranada", "Love Kaytranada's bouncy house-R&B grooves—any similar producers?")
    artist("Anderson .Paak", "Love Anderson .Paak's joyful funk and soul—who else is similar?")
    artist("Thundercat", "Into Thundercat's wild jazz-funk bass—any similar artists?")
    artist("D'Angelo", "Love D'Angelo's deep Neo-Soul grooves—who else sounds like that?")
    artist("Erykah Badu", "Adore Erykah Badu's soulful Neo-Soul—any other singers like her?")
    artist("Lauryn Hill", "Love Lauryn Hill's classic R&B and hip-hop—who else is similar?")
    artist("Nas", "Admire Nas's classic East Coast storytelling—any similar rappers?")
    artist("Tyler, The Creator", "Love Tyler, The Creator's colorful hip-hop—who else is similar?")
    // Japanese & Korean
    artist("Hikaru Utada", "Love Hikaru Utada's J-R&B pop—who else sounds similar?")
    artist("Ryuichi Sakamoto", "Love Ryuichi Sakamoto's poetic piano—any similar composers?")
    artist("Joe Hisaishi", "Adore Joe Hisaishi's warm film scores—who else writes like that?")
    artist("Tatsuro Yamashita", "Hooked on Tatsuro Yamashita's City Pop—who else from that era fits?")
    artist("Mariya Takeuchi", "Love Mariya Takeuchi's breezy City Pop—any similar singers?")
    artist("Anri", "Love Anri's sunny 80s City Pop—who else sounds similar?")
    artist("Nujabes", "Love Nujabes's warm jazz hip-hop—any similar producers?")
    artist("Kenshi Yonezu", "Into Kenshi Yonezu's inventive J-pop—who else is similar?")
    artist("YOASOBI", "Love YOASOBI's fast electronic J-pop—any similar acts?")
    artist("Fujii Kaze", "Love Fujii Kaze's smooth piano R&B—who else sounds similar?")
    artist("King Gnu", "Into King Gnu's genre-blending J-rock—any similar bands?")
    artist("RADWIMPS", "Love RADWIMPS's heartfelt rock—what other Japanese bands fit?")
    artist("Lamp", "Adore Lamp's dreamy Japanese indie—any similar bands to try?")
    artist("toe", "Love toe's crisp math rock—what other instrumental bands fit?")
    artist("Lisa Ono", "Love Lisa Ono's silky Bossa Nova—any other singers like her?")
    artist("IU", "Love IU's sweet, versatile Korean pop—who else sounds similar?")
    artist("Taeyeon", "Adore Taeyeon's crisp ballad vocals—any similar Korean singers?")
    artist("NewJeans", "Love NewJeans's breezy retro pop—any other groups like that?")
    artist("HYUKOH", "Into HYUKOH's laid-back Korean indie rock—any similar bands?")
    artist("DEAN", "Love DEAN's moody Korean alt-R&B—who else sounds similar?")
    artist("Yerin Baek", "Love Yerin Baek's dreamy English and Korean tracks—who else fits?")
    artist("BTS", "Love BTS's dynamic pop and hip-hop—any similar groups to explore?")
    artist("BLACKPINK", "Love BLACKPINK's bold K-pop anthems—any other groups like that?")
    // Chinese
    artist("Jay Chou", "Grew up on Jay Chou's classic Mandopop—who else sounds similar?")
    artist("Eason Chan", "Love Eason Chan's warm storytelling vocals—any similar singers?")
    artist("JJ Lin", "Love JJ Lin's polished Mandopop ballads—who else is similar?")
    artist("Faye Wong", "Adore Faye Wong's ethereal, edgy voice—any other singers like her?")
    artist("David Tao", "Love David Tao's classic Mandarin R&B—who else sounds similar?")
    artist("Khalil Fong", "Love Khalil Fong's soulful grooves—any similar Chinese artists?")
    artist("Leslie Cheung", "Love Leslie Cheung's timeless Cantopop—who else from that era fits?")
    artist("Teresa Teng", "Adore Teresa Teng's sweet classics—any other singers like her?")
    artist("Mayday", "Love Mayday's youthful Chinese rock—any similar bands?")
    artist("Sunset Rollercoaster", "Love Sunset Rollercoaster's retro synth-rock—who else sounds similar?")
    artist("No Party For Cao Dong", "Love No Party For Cao Dong's raw indie tension—any similar bands?")
    artist("Lexie Liu", "Into Lexie Liu's sleek alt-pop—who else sounds similar?")
}

/** 聽感探索與歌詞能力。 */
private fun listeningPool() = aiWelcomePool(LISTENING) {
    +"Overlooked songs with melodies that stick right away"
    +"Richly layered arrangements that reveal more on replays"
    +"Songs good enough to leave on repeat all day"
    +"Tracks whose lyrics read like short poetry"
    +"Songs with a killer key change in the final chorus"
    +"Underrated tracks with genuinely top-notch production"
    +"Songs with slow builds and unforgettable endings"
    +"Intimate vocals mixed close like singing right to you"
    +"Acoustic tracks with crisp, woody guitar picking"
    +"Songs carried by a super catchy bassline"
    +"Ballads where simple piano does all the heavy lifting"
    +"Vintage songs with warm vinyl crackle and grit"
    +"Live versions that hit harder than studio cuts"
    +"Stripped-back unplugged versions full of warmth"
    +"Covers that completely reinvent a classic song"
    +"Great duets where two voices balance perfectly"
    +"Crowd-pleasing anthems made for singing along"
    +"Minimal songs with just a couple of instruments"
    +"Ballads lifted by lush, sweeping string sections"
    +"Tracks with a warm saxophone or trumpet solo"
    +"Deep, clear low end made for good headphones"
    +"Cozy songs blending in rain or ocean sounds"
    +"Tracks that hook you in the first three seconds"
    +"Short, sweet songs under three minutes long"
    +"Fast-paced tracks that still feel easy on the ears"
    +"Witty songs with dry humor in the lyrics"
    +"Long, sprawling tracks over six minutes that fly by"
    +"Songs blending traditional instruments with modern beats"
    +"Tracks with rich, stacked vocal harmonies"
    +"Quiet verses that explode into soaring choruses"
    +"Nostalgic songs that instantly pull back old memories"
    +"Extended outros you never want to skip"
    +"Drums that snap tight and drive the whole track"
    +"Warm guitar distortion that never feels harsh"
    +"Natural, unhurried grooves that breathe"
    +"Original tracks and covers both worth keeping"
    +"Just one voice and a guitar holding the whole room"
    +"Restrained slow songs that linger long after"
    +"Warm analog synths that feel almost human"
    +"Album deep cuts that deserved to be singles"
    // Lyrics tools
    +"Translate the lyrics of this playing song line by line"
    +"Add furigana pronunciation notes to this Japanese track"
    +"Add romaji to these lyrics so I can sing along"
    +"Show me the lyrics and translations for what's playing"
    +"No lyrics here—check other sources for this song"
    +"Swap in word-by-word synced lyrics if another source has them"
    +"Clear the AI translations or pronunciation notes on this track"
    +"Unlink my manual lyrics from this song"
    withWeb {
        +"Look up the accurate original lyrics for what's playing"
        +"Search the story and meaning behind these lyrics"
    }
}

/** 歌單整理與跨源管理。 */
private fun playlistPool() = aiWelcomePool(PLAYLIST) {
    +"Look over my playlists and tell me what styles I have"
    +"Based on my playlists, what does my taste lean toward?"
    +"Count how many unique songs I have across all playlists"
    +"Compare two of my playlists and find duplicate songs"
    +"Find tracks shared by two playlists into a new list"
    +"Show songs that appear in one playlist but not the other"
    +"Remove duplicate tracks hiding inside my playlist"
    +"Pull gentle slow songs from my playlists into a new one"
    +"Split instrumentals and vocal songs into two playlists"
    +"Combine two similar local playlists into one"
    +"List the remote playlists synced on my enabled sources"
    +"Copy one of my remote playlists into a local playlist"
    +"Browse the multi-part items saved in my supplemental source"
    +"Import selected items from my supplemental source locally"
    +"Search my local library to see where an artist appears"
    +"Help me come up with better names for my playlists"
    +"Trim a huge playlist down to a tight twenty-song highlight"
    +"Undo the playlist changes I just ran"
    +"Clean up messy song titles or extra tags in my playlist"
    +"Delete an empty local playlist I don't need anymore"
    +"Build an hour-long breezy commute list from my playlists"
    +"Sort my messy playlists by mood"
    +"Pull the softest tracks into a calm relaxation playlist"
    during(EVENING, LATE_NIGHT) {
        +"Group slow midnight-friendly songs into a wind-down list"
        +"Gather gentle tracks into a calm bedtime playlist"
    }
}

/** 播放與佇列控制。 */
private fun playbackPool() = aiWelcomePool(PLAYBACK) {
    +"What's playing now, and what's coming up in my queue?"
    +"Check my shuffle mode and how many tracks remain"
    +"Queue a few similar songs right after what's playing"
    +"Insert something upbeat as the next track"
    +"Replace the rest of my queue with calm instrumentals"
    +"Play my mixed favorites playlist right now"
    +"Put on any of my local playlists"
    +"Find a ready-made City Pop playlist and play it"
    +"Play a gentle ready-made indie folk playlist"
    +"Show me a few great jazz playlists to pick from"
    +"Put a few easy songs on—I'm not picky"
    +"Surprise me with a few songs I might like today"
    +"Search indie pop using only my primary music source"
    +"Check another enabled source for the song playing now"
    +"Append more top tracks by the current artist to queue"
    +"Find covers or live versions of the current song"
    +"Play a classic full album from start to finish"
    +"Play some local audio files stored on my phone"
    +"Switch the next track to something slower and quieter"
    +"Play that episode from my supplemental multi-part list"
    during(EVENING, LATE_NIGHT) { +"Play a ready-made chill bedtime playlist" }
    during(DAWN, MORNING) { +"Play a fresh morning playlist to start the day" }
}

/** 音樂知識與聯網新動態。 */
private fun knowledgePool() = aiWelcomePool(KNOWLEDGE) {
    +"How did Japanese City Pop take off? Play a few classics"
    +"What sets post-rock apart from regular rock? Give examples"
    +"What are the main styles of jazz? Play one from each"
    +"Why is Shoegaze called that? Play a few starter tracks"
    +"How are R&B and Soul different? Play one of each"
    +"What was Taiwan's campus folk movement? Play a few classics"
    +"What records defined Hong Kong's Cantopop golden era?"
    +"What makes Bossa Nova swing like that? Play the classics"
    +"Tell me how Trip-Hop came together and play a few"
    +"Where should someone start with classical music?"
    +"Which essential jazz albums should a beginner try first?"
    +"Why do certain tracks scream 80s nostalgia right away?"
    +"How does Dream Pop differ from Shoegaze?"
    +"Tell me about the early days of Chinese rock"
    +"Why do rich harmonies hit so hard? Play great examples"
    +"How do film composers use musical motifs? Give examples"
    withWeb {
        +"What new albums are getting great reviews lately?"
        +"Look up the story behind the song playing right now"
        +"Which indie bands released standout albums this year?"
        +"Check the latest news on the artist playing now"
        +"What great new songs came out lately?"
        +"Which Western albums got the best buzz this year?"
        +"Any great new Japanese releases worth hearing lately?"
        +"What fresh film or game soundtracks stood out this year?"
        +"Look up who wrote and produced the song playing now"
        +"Any great new Korean indie tracks out lately?"
    }
}

private fun playerUiPoolEn() = aiWelcomePool(PLAYER_UI) {
    +"Design a clean minimalist custom player screen for me"
    +"Build a spinning vinyl player layout that follows album colors"
    +"Sketch a retro cassette tape player interface draft"
}
