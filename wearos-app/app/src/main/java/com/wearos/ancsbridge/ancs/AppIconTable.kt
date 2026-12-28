package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.R

/**
 * App 代碼（bundle ID）都用 App Store 的公開資料核對過（2026-12-28），大小寫必須完全相同：
 * 憑印象寫的代碼常常是錯的，圖示就永遠不會出現，也沒有任何錯誤訊息。
 *
 * 顏色取自各品牌的官方色。黑色或太深的（X、TikTok、Uber）已調亮，否則在黑底的手錶上看不見。
 */
internal val APP_ICONS: List<AppIcon> = listOf(
    // 品牌圖示
    AppIcon(R.drawable.ic_1password, 0xFF145FE4, "com.1password.1password"),
    AppIcon(R.drawable.ic_accuweather, 0xFFFF6600, "com.yourcompany.TestWithCustomTabs"),
    AppIcon(R.drawable.ic_adidas, 0xFF5C5C5C, "com.nineyi.shop.s041571"),
    AppIcon(R.drawable.ic_airasia, 0xFFFF0000, "com.airasia.mobile"),
    AppIcon(R.drawable.ic_airbnb, 0xFFFF5A5F, "com.airbnb.app"),
    AppIcon(R.drawable.ic_alipay, 0xFF1677FF, "com.alipay.iphoneclient"),
    AppIcon(R.drawable.ic_ana, 0xFF325C9E, "jp.co.ana.iphoneapp.Tabidachi jp.co.ana.anamile"),
    AppIcon(R.drawable.ic_anthropic, 0xFF5C5C5C, "com.anthropic.aibo"),
    AppIcon(R.drawable.ic_anydesk, 0xFFEF443B, "com.anydesk.AnyDesk"),
    AppIcon(R.drawable.ic_apple, 0xFF5C5C5C, "com.apple.supportapp"),
    AppIcon(R.drawable.ic_applemusic, 0xFFFA243C, "com.apple.Music com.apple.music.classical"),
    AppIcon(R.drawable.ic_applenews, 0xFFFD415E, "com.apple.news"),
    AppIcon(R.drawable.ic_applepay, 0xFF5C5C5C, "com.apple.Passbook", R.drawable.logo_applepay),
    AppIcon(R.drawable.ic_applepodcasts, 0xFF9933CC, "com.apple.podcasts"),
    AppIcon(R.drawable.ic_appletv, 0xFF5C5C5C, "com.apple.tv"),
    AppIcon(R.drawable.ic_appstore, 0xFF0D96F6, "com.apple.AppStore com.apple.TestFlight"),
    AppIcon(R.drawable.ic_asana, 0xFFF06A6A, "com.asana.Asana"),
    AppIcon(R.drawable.ic_audible, 0xFFF8991C, "com.audible.iphone"),
    AppIcon(R.drawable.ic_audiotechnica, 0xFF5C5C5C, "jp.co.audio-technica.connect"),
    AppIcon(R.drawable.ic_badoo, 0xFF783BF9, "com.badoo.Badoo"),
    AppIcon(R.drawable.ic_baidu, 0xFF3C44E4, "com.baidu.map com.baidu.netdisk"),
    AppIcon(R.drawable.ic_bandlab, 0xFFF12C18, "com.bandlab.bandlab.iphone"),
    AppIcon(R.drawable.ic_battledotnet, 0xFF4381C3, "com.blizzard.social"),
    AppIcon(R.drawable.ic_bilibili, 0xFF00A1D6, "com.bilibili.inter com.bilibili.bilicomic"),
    AppIcon(R.drawable.ic_binance, 0xFFF0B90B, "com.czzhao.binance"),
    AppIcon(R.drawable.ic_bitwarden, 0xFF175DDC, "com.8bit.bitwarden"),
    AppIcon(R.drawable.ic_bluesky, 0xFF1185FE, "xyz.blueskyweb.app"),
    AppIcon(R.drawable.ic_bmw, 0xFF0066B1, "de.bmw.connected.mobile20.row"),
    AppIcon(R.drawable.ic_bookingdotcom, 0xFF295AAA, "com.booking.BookingApp"),
    AppIcon(R.drawable.ic_box, 0xFF0061D5, "net.box.BoxNet"),
    AppIcon(R.drawable.ic_brave, 0xFFFB542B, "com.brave.ios.browser", R.drawable.logo_brave),
    AppIcon(R.drawable.ic_cashapp, 0xFF00C244, "com.squareup.cash"),
    AppIcon(R.drawable.ic_castbox, 0xFFF55B23, "fm.castbox.audiobook.radio.podcast"),
    AppIcon(R.drawable.ic_claude, 0xFFD97757, "com.anthropic.claude"),
    AppIcon(R.drawable.ic_clickup, 0xFF7B68EE, "com.clickup.mobile", R.drawable.logo_clickup),
    AppIcon(R.drawable.ic_cloudflare, 0xFFF38020, "com.cloudflare.1dot1dot1dot1"),
    AppIcon(R.drawable.ic_clubhouse, 0xFFFFE450, "co.alphaexploration.clubhouse"),
    AppIcon(R.drawable.ic_cnn, 0xFFCC0000, "com.cnn.iphone"),
    AppIcon(R.drawable.ic_coursera, 0xFF0056D2, "org.coursera.coursera"),
    AppIcon(R.drawable.ic_crunchyroll, 0xFFFF5E00, "com.crunchyroll.iphone"),
    AppIcon(R.drawable.ic_dazn, 0xFFF8F8F5, "com.dazn.theApp"),
    AppIcon(R.drawable.ic_deepl, 0xFF495E72, "com.linguee.DeepLMobileTranslator"),
    AppIcon(R.drawable.ic_deepseek, 0xFF5786FE, "com.deepseek.chat"),
    AppIcon(R.drawable.ic_deezer, 0xFFA238FF, "com.deezer.Deezer"),
    AppIcon(R.drawable.ic_discord, 0xFF5865F2, "com.hammerandchisel.discord"),
    AppIcon(R.drawable.ic_dropbox, 0xFF0061FF, "com.getdropbox.Dropbox"),
    AppIcon(R.drawable.ic_duolingo, 0xFF58CC02, "com.duolingo.DuolingoMobile"),
    AppIcon(R.drawable.ic_ea, 0xFF5C5C5C, "com.ea.ios.connect com.ea.ios.racenet"),
    AppIcon(R.drawable.ic_ebay, 0xFFE53238, "com.ebay.iphone"),
    AppIcon(R.drawable.ic_browser, 0xFF0F7CD8, "com.microsoft.msedge", R.drawable.logo_edge),
    AppIcon(R.drawable.ic_emirates, 0xFFD71921, "com.emirates.EKiPhone"),
    AppIcon(R.drawable.ic_epicgames, 0xFF5C5C5C, "com.epicgames.ega"),
    AppIcon(R.drawable.ic_etsy, 0xFFF16521, "com.etsy.etsyforios"),
    AppIcon(R.drawable.ic_evernote, 0xFF00A82D, "com.evernote.iPhone.Evernote"),
    AppIcon(R.drawable.ic_expedia, 0xFF575B70, "com.expedia.booking"),
    AppIcon(R.drawable.ic_expressvpn, 0xFFDA3940, "com.expressvpn.iosvpn"),
    AppIcon(R.drawable.ic_facebook, 0xFF0866FF, "com.facebook.Facebook com.facebook.PageAdminApp"),
    AppIcon(R.drawable.ic_feedly, 0xFF2BB24C, "com.devhd.feedly"),
    AppIcon(R.drawable.ic_figma, 0xFFF24E1E, "com.figma.FigmaMirror", R.drawable.logo_figma),
    AppIcon(R.drawable.ic_firefoxbrowser, 0xFFFF7139, """
        org.mozilla.ios.Firefox org.mozilla.ios.Focus
    """, R.drawable.logo_firefoxbrowser),
    AppIcon(R.drawable.ic_fitbit, 0xFF00B0B9, "com.fitbit.FitbitMobile"),
    AppIcon(R.drawable.ic_foodpanda, 0xFFD70F64, "com.global.foodpanda.ios com.deliveryhero.pandaportal"),
    AppIcon(R.drawable.ic_github, 0xFF5D5D5D, "com.github.stormbreaker.prod"),
    AppIcon(R.drawable.ic_gmail, 0xFFEA4335, "com.google.Gmail", R.drawable.logo_gmail),
    AppIcon(R.drawable.ic_goodreads, 0xFF5F5C58, "com.goodreads.Goodreads"),
    AppIcon(R.drawable.ic_google, 0xFF4285F4, """
        com.google.GoogleMobile com.google.b612 com.google.one com.google.FamilyLink com.google.Antigravity
        com.google.producer
    """, R.drawable.logo_google),
    AppIcon(R.drawable.ic_googleauthenticator, 0xFF4285F4, "com.google.Authenticator"),
    AppIcon(R.drawable.ic_googlecalendar, 0xFF4285F4, "com.google.calendar", R.drawable.logo_googlecalendar),
    AppIcon(R.drawable.ic_googlechat, 0xFF34A853, "com.google.Dynamite"),
    AppIcon(R.drawable.ic_googlechrome, 0xFF4285F4, "com.google.chrome.ios", R.drawable.logo_googlechrome),
    AppIcon(R.drawable.ic_googleclassroom, 0xFF0F9D58, "com.google.Classroom"),
    AppIcon(R.drawable.ic_googledocs, 0xFF4285F4, "com.google.Docs"),
    AppIcon(R.drawable.ic_googledrive, 0xFF4285F4, "com.google.Drive", R.drawable.logo_googledrive),
    AppIcon(R.drawable.ic_googlegemini, 0xFF8E75B2, "com.google.gemini", R.drawable.logo_googlegemini),
    AppIcon(R.drawable.ic_googlehome, 0xFF4285F4, "com.google.Chromecast", R.drawable.logo_googlehome),
    AppIcon(R.drawable.ic_googlekeep, 0xFFFFBB00, "com.google.Keep", R.drawable.logo_googlekeep),
    AppIcon(R.drawable.ic_googlemaps, 0xFF4285F4, "com.google.Maps", R.drawable.logo_googlemaps),
    AppIcon(R.drawable.ic_googlemeet, 0xFF00897B, "com.google.Tachyon", R.drawable.logo_googlemeet),
    AppIcon(R.drawable.ic_googlenews, 0xFF275AAC, "com.google.GoogleDigitalEditions"),
    AppIcon(R.drawable.ic_googlephotos, 0xFF4285F4, "com.google.photos", R.drawable.logo_googlephotos),
    AppIcon(R.drawable.ic_googleplay, 0xFF5C5C5C, "com.google.GoogleBooks", R.drawable.logo_googleplay),
    AppIcon(R.drawable.ic_googlesheets, 0xFF34A853, "com.google.Sheets"),
    AppIcon(R.drawable.ic_googleslides, 0xFFFBBC04, "com.google.Slides"),
    AppIcon(R.drawable.ic_googletasks, 0xFF2684FC, "com.google.tasks"),
    AppIcon(R.drawable.ic_googletranslate, 0xFF4285F4, "com.google.Translate"),
    AppIcon(R.drawable.ic_googletv, 0xFF4285F4, "com.google.Movies"),
    AppIcon(R.drawable.ic_grab, 0xFF00B14F, "com.grabtaxi.iphone"),
    AppIcon(R.drawable.ic_grammarly, 0xFF027E6F, "com.grammarly.keyboard"),
    AppIcon(R.drawable.ic_hbomax, 0xFF5C5C5C, "com.wbd.stream"),
    AppIcon(R.drawable.ic_hevy, 0xFF5C5C5C, "com.hevyapp.hevy"),
    AppIcon(R.drawable.ic_homeassistant, 0xFF18BCF2, "io.robbie.HomeAssistant"),
    AppIcon(R.drawable.ic_honda, 0xFFE40521, "com.ottocity.hondafun"),
    AppIcon(R.drawable.ic_hotelsdotcom, 0xFFEF3346, "com.hotels.HotelsNearMe"),
    AppIcon(R.drawable.ic_hp, 0xFF0096D6, "com.hp.printer.control"),
    AppIcon(R.drawable.ic_hsbc, 0xFFDB0011, """
        tw.com.hsbc.hsbctaiwan tw.com.hsbctaiwancreditcard hk.com.hsbc.hsbchkmobilebanking
    """),
    AppIcon(R.drawable.ic_ifttt, 0xFF5C5C5C, "com.ifttt.ifttt"),
    AppIcon(R.drawable.ic_ikea, 0xFF085DA6, "tw.com.ikea.app.ios com.ingka.ikea.app"),
    AppIcon(R.drawable.ic_imessage, 0xFF34DA50, "com.apple.MobileSMS"),
    AppIcon(R.drawable.ic_inoreader, 0xFF1875F3, "com.innologica.inoreader"),
    AppIcon(R.drawable.ic_insta360, 0xFFFFEE00, "com.insta360.oner"),
    AppIcon(R.drawable.ic_instagram, 0xFFFF0069, "com.burbn.instagram com.burbn.moonshot", R.drawable.logo_instagram),
    AppIcon(R.drawable.ic_instapaper, 0xFF5E5E5E, "com.marcoarment.instapaperpro"),
    AppIcon(R.drawable.ic_japanairlines, 0xFFC00000, "jp.co.jal.dom jp.co.jal.lounge"),
    AppIcon(R.drawable.ic_jbl, 0xFFFF3300, "com.jbl.connect com.jbl.oneapp com.jbl.Headphones"),
    AppIcon(R.drawable.ic_jcb, 0xFF1F5CA9, "jcb.myjapanplus.app", R.drawable.logo_jcb),
    AppIcon(R.drawable.ic_jira, 0xFF0354CD, "com.atlassian.jira.app", R.drawable.logo_jira),
    AppIcon(R.drawable.ic_kahoot, 0xFF6D48A7, "no.mobitroll.kahoot.controller"),
    AppIcon(R.drawable.ic_kakaotalk, 0xFFFFCD00, "com.iwilab.KakaoTalk"),
    AppIcon(R.drawable.ic_kfc, 0xFFF40027, "com.yum.kfc.brand"),
    AppIcon(R.drawable.ic_khanacademy, 0xFF14BF96, "org.khanacademy.Khan-Academy"),
    AppIcon(R.drawable.ic_kick, 0xFF53FC19, "com.kick.mobile"),
    AppIcon(R.drawable.ic_klook, 0xFFFF5722, "com.klook.klook"),
    AppIcon(R.drawable.ic_letterboxd, 0xFF565C62, "com.letterboxd.LetterboxdApp"),
    AppIcon(R.drawable.ic_lg, 0xFFB01F4C, "com.lgeha.nuts"),
    AppIcon(R.drawable.ic_line, 0xFF00C300, """
        jp.naver.line com.linepaytw.upay com.linecorp.LGWKTW com.linecorp.creatorsstudio com.linecorp.Shim
        com.linepaycorp.pos.tw com.linebank.tw com.chocolabs.dramacrazy com.taxigo.taxigo-rider-ios
        com.linecorp.linemanth
    """),
    AppIcon(R.drawable.ic_linear, 0xFF5E6AD2, "com.linear.ios"),
    AppIcon(R.drawable.ic_work, 0xFF0A66C2, "com.linkedin.LinkedIn", R.drawable.logo_linkedin),
    AppIcon(R.drawable.ic_linktree, 0xFF43E55E, "ee.linktr.admin"),
    AppIcon(R.drawable.ic_localsend, 0xFF008080, "org.localsend.localsendApp"),
    AppIcon(R.drawable.ic_lyft, 0xFFFF00BF, "com.zimride.instant"),
    AppIcon(R.drawable.ic_marriott, 0xFFB21F3D, "com.marriott.iphoneprod"),
    AppIcon(R.drawable.ic_mazda, 0xFF5C5C5C, "com.ottocity.ownerplus.mazda"),
    AppIcon(R.drawable.ic_mcdonalds, 0xFFFBC817, "com.mcdonalds.mobileapp com.mcdonalds.gma com.mcdonalds.gma.cn"),
    AppIcon(R.drawable.ic_medium, 0xFF5C5C5C, "com.medium.reader"),
    AppIcon(R.drawable.ic_meetup, 0xFFED1C40, "com.meetup.iphone"),
    AppIcon(R.drawable.ic_mega, 0xFFD9272E, "mega.ios"),
    AppIcon(R.drawable.ic_messenger, 0xFF0866FF, "com.facebook.Messenger"),
    AppIcon(R.drawable.ic_meta, 0xFF0467DF, "com.facebook.hatch com.facebook.stellaapp com.facebook.MAdMan"),
    AppIcon(R.drawable.ic_naver, 0xFF03C75A, "com.nhncorp.NaverSearch com.nhncorp.NaverMap com.naver.papago"),
    AppIcon(R.drawable.ic_nba, 0xFF4A5C8B, "com.nbaimd.gametime.universal com.yahoo.ffootball2009"),
    AppIcon(R.drawable.ic_netflix, 0xFFE50914, "com.netflix.Netflix"),
    AppIcon(R.drawable.ic_nike, 0xFF5D5D5D, "com.nike.omega com.nike.nikeplus-gps com.nike.niketrainingclub"),
    AppIcon(R.drawable.ic_nordvpn, 0xFF4687FF, "com.nordvpn.NordVPN"),
    AppIcon(R.drawable.ic_notion, 0xFF5C5C5C, "notion.id", R.drawable.logo_notion),
    AppIcon(R.drawable.ic_obsidian, 0xFF7C3AED, "md.obsidian"),
    AppIcon(R.drawable.ic_okta, 0xFF007DC1, "com.okta.mobile"),
    AppIcon(R.drawable.ic_okx, 0xFF5C5C5C, "com.okex.OKExAppstoreFull"),
    AppIcon(R.drawable.ic_cloud, 0xFF1490DF, "com.microsoft.skydrive", R.drawable.logo_onedrive),
    AppIcon(R.drawable.ic_opera, 0xFFFF1B2D, "com.opera.OperaTouch com.opera.gx", R.drawable.logo_opera),
    AppIcon(R.drawable.ic_organicmaps, 0xFF006C35, "app.organicmaps"),
    AppIcon(R.drawable.ic_overcast, 0xFFFC7E0F, "fm.overcast.overcast"),
    AppIcon(R.drawable.ic_patreon, 0xFF5C5C5C, "com.patreon.iphone"),
    AppIcon(R.drawable.ic_paypal, 0xFF3858A9, "com.yourcompany.PPClient", R.drawable.logo_paypal),
    AppIcon(R.drawable.ic_perplexity, 0xFF1FB8CD, "ai.perplexity.app"),
    AppIcon(R.drawable.ic_philipshue, 0xFF0065D3, "com.philips.lighting.hue2"),
    AppIcon(R.drawable.ic_pinterest, 0xFFBD081C, "pinterest"),
    AppIcon(R.drawable.ic_pixiv, 0xFF0096FA, "net.pxv.iphone"),
    AppIcon(R.drawable.ic_playstation, 0xFF0070D1, """
        com.playstation.eu.playstationadhoc com.playstation.psremoteplay
    """),
    AppIcon(R.drawable.ic_plex, 0xFFEBAF00, "com.plexapp.plex"),
    AppIcon(R.drawable.ic_pocketcasts, 0xFFF43E37, "au.com.shiftyjelly.podcasts"),
    AppIcon(R.drawable.ic_premierleague, 0xFF705373, "com.premierleague.main"),
    AppIcon(R.drawable.ic_protonmail, 0xFF6D4AFF, "ch.protonmail.protonmail"),
    AppIcon(R.drawable.ic_protonvpn, 0xFF66DEB1, "ch.protonmail.vpn"),
    AppIcon(R.drawable.ic_pubg, 0xFFF4B942, "com.rekoo.pubgm"),
    AppIcon(R.drawable.ic_puma, 0xFF595E61, "com.nineyi.shop.s040187"),
    AppIcon(R.drawable.ic_qq, 0xFF1EBAFC, "com.tencent.mqq"),
    AppIcon(R.drawable.ic_quizlet, 0xFF4255FF, "com.quizlet.quizlet"),
    AppIcon(R.drawable.ic_quora, 0xFFB92B27, "com.quora.app.mobile"),
    AppIcon(R.drawable.ic_rakuten, 0xFFBF0000, "jp.co.rakuten.Shopping com.rakuten.travel.consumer com.ricb.ebank"),
    AppIcon(R.drawable.ic_reddit, 0xFFFF4500, "com.reddit.Reddit"),
    AppIcon(R.drawable.ic_revolut, 0xFF595C5E, "com.revolut.revolut"),
    AppIcon(R.drawable.ic_ring, 0xFF1C9AD6, "com.ring"),
    AppIcon(R.drawable.ic_riotgames, 0xFFEB0029, "com.riotgames.mobile.leagueconnect"),
    AppIcon(R.drawable.ic_roblox, 0xFF5C5C5C, "com.roblox.robloxmobile"),
    AppIcon(R.drawable.ic_roku, 0xFF78469E, "roku.app"),
    AppIcon(R.drawable.ic_safari, 0xFF006CFF, "com.apple.mobilesafari", R.drawable.logo_safari),
    AppIcon(R.drawable.ic_shazam, 0xFF0088FF, "com.shazam.Shazam"),
    AppIcon(R.drawable.ic_shopee, 0xFFEE4D2D, "com.beeasy.shopee.tw"),
    AppIcon(R.drawable.ic_signal, 0xFF3B45FD, "org.whispersystems.signal"),
    AppIcon(R.drawable.ic_sinaweibo, 0xFFE6162D, "com.sina.weibo"),
    AppIcon(R.drawable.ic_singaporeairlines, 0xFFF99F1C, "com.amadeus.sqmobile SQKPC"),
    AppIcon(R.drawable.ic_slack, 0xFF775078, "com.tinyspeck.chatlyio", R.drawable.logo_slack),
    AppIcon(R.drawable.ic_smartthings, 0xFF15BFFF, "com.samsung.oneconnect4ios"),
    AppIcon(R.drawable.ic_snapchat, 0xFFFFFC00, "com.toyopagroup.picaboo"),
    AppIcon(R.drawable.ic_soundcloud, 0xFFFF5500, "com.soundcloud.TouchApp"),
    AppIcon(R.drawable.ic_speedtest, 0xFF5A5B67, "com.ookla.speedtest"),
    AppIcon(R.drawable.ic_spotify, 0xFF1ED760, "com.spotify.client com.anchorfminc.Anchor"),
    AppIcon(R.drawable.ic_starbucks, 0xFF0D6A4A, "com.starbucks.mystarbucks com.starbucks.tw"),
    AppIcon(R.drawable.ic_steam, 0xFF5C5C5C, "com.valvesoftware.Steam com.valvesoftware.Steam.friendsui"),
    AppIcon(R.drawable.ic_strava, 0xFFFC4C02, "com.strava.stravaride"),
    AppIcon(R.drawable.ic_substack, 0xFFFF6719, "com.substack.Substack"),
    AppIcon(R.drawable.ic_suno, 0xFF5C5C5C, "ai.suno.ios"),
    AppIcon(R.drawable.ic_surfshark, 0xFF1EBFBF, "com.surfshark.vpnclient.ios"),
    AppIcon(R.drawable.ic_tabelog, 0xFFF2CC38, "com.kakaku.tabelog.tourists"),
    AppIcon(R.drawable.ic_tablecheck, 0xFF7935D2, "jp.kkvesper.tablecheck"),
    AppIcon(R.drawable.ic_tailscale, 0xFF5D5D5D, "io.tailscale.ipn.ios"),
    AppIcon(R.drawable.ic_taobao, 0xFFE94F20, "com.taobao.taobao4iphone"),
    AppIcon(R.drawable.ic_groups, 0xFF5059C9, "com.microsoft.skype.teams", R.drawable.logo_teams),
    AppIcon(R.drawable.ic_teamviewer, 0xFF555889, "com.teamviewer.rc"),
    AppIcon(R.drawable.ic_telegram, 0xFF26A5E4, "ph.telegra.Telegraph"),
    AppIcon(R.drawable.ic_tesla, 0xFFCC0000, "com.teslamotors.TeslaApp"),
    AppIcon(R.drawable.ic_theweatherchannel, 0xFF2E58AB, "com.weather.TWC"),
    AppIcon(R.drawable.ic_threads, 0xFF5C5C5C, "com.burbn.barcelona"),
    AppIcon(R.drawable.ic_ticktick, 0xFF4772FA, "com.TickTick.task"),
    AppIcon(R.drawable.ic_tidal, 0xFF5C5C5C, "com.aspiro.TIDAL"),
    AppIcon(R.drawable.ic_tiktok, 0xFF5C5C5C, """
        com.zhiliaoapp.musically com.ss.iphone.ugc.Ame com.ss.iphone.ugc.tiktok.lite
        com.ss.iphone.tt.creator
    """, R.drawable.logo_tiktok),
    AppIcon(R.drawable.ic_tinder, 0xFFFF6B6B, "com.cardify.tinder"),
    AppIcon(R.drawable.ic_todoist, 0xFFE44332, "com.todoist.ios"),
    AppIcon(R.drawable.ic_toyota, 0xFFEB0A1E, "com.hotai.toyota.driveplus3.official com.hotaimotor.citydriver"),
    AppIcon(R.drawable.ic_tplink, 0xFF4ACBD6, """
        com.tplink.tapo com.tplink.kasa-ios com.tplink.tether com.tplink.aria
    """),
    AppIcon(R.drawable.ic_trello, 0xFF0354CD, "com.fogcreek.trello"),
    AppIcon(R.drawable.ic_tripadvisor, 0xFF34E0A1, "com.tripadvisor.LocalPicks"),
    AppIcon(R.drawable.ic_tripdotcom, 0xFF287DFA, "com.ctrip.EBooking ctrip.com"),
    AppIcon(R.drawable.ic_tumblr, 0xFF505E72, "com.tumblr.tumblr"),
    AppIcon(R.drawable.ic_twitch, 0xFF9146FF, "tv.twitch"),
    AppIcon(R.drawable.ic_uber, 0xFF5C5C5C, "com.ubercab.UberClient com.ubercab.UberPartner"),
    AppIcon(R.drawable.ic_ubereats, 0xFF06C167, "com.ubercab.UberEats"),
    AppIcon(R.drawable.ic_ubiquiti, 0xFF0559C9, """
        com.ubnt.protect com.ubnt.unifiac com.ubnt.unifi-access com.ubnt.wifiman
    """),
    AppIcon(R.drawable.ic_udemy, 0xFFA435F0, "com.udemy com.udemy.ufb"),
    AppIcon(R.drawable.ic_uniqlo, 0xFFFF0000, "com.uniqlo.catalogue com.uniqlo.main.tw"),
    AppIcon(R.drawable.ic_ups, 0xFF655957, "com.ups.m.iphone"),
    AppIcon(R.drawable.ic_viber, 0xFF7360F2, "com.viber"),
    AppIcon(R.drawable.ic_vlcmediaplayer, 0xFFFF8800, "org.videolan.vlc-ios"),
    AppIcon(R.drawable.ic_wattpad, 0xFFFF500A, "com.fivemobile.wattpad"),
    AppIcon(R.drawable.ic_waze, 0xFF33CCFF, "com.waze.iphone"),
    AppIcon(R.drawable.ic_webtoon, 0xFF00D564, "com.naver.linewebtoon"),
    AppIcon(R.drawable.ic_wechat, 0xFF07C160, "com.tencent.xin"),
    AppIcon(R.drawable.ic_wetransfer, 0xFF409FFF, "com.wetransfer.transfer"),
    AppIcon(R.drawable.ic_whatsapp, 0xFF25D366, "net.whatsapp.WhatsApp net.whatsapp.WhatsAppSMB"),
    AppIcon(R.drawable.ic_wikipedia, 0xFF5C5C5C, "org.wikimedia.wikipedia"),
    AppIcon(R.drawable.ic_wireguard, 0xFF9B3C3F, "com.wireguard.ios"),
    AppIcon(R.drawable.ic_wise, 0xFF9FE870, "com.transferwise.Transferwise"),
    AppIcon(R.drawable.ic_x, 0xFF5C5C5C, "com.atebits.Tweetie2"),
    AppIcon(R.drawable.ic_xiaohongshu, 0xFFFF2442, "com.xingin.discover"),
    AppIcon(R.drawable.ic_xiaomi, 0xFFFF6900, "com.xiaomi.mihome com.xiaomi.miwatch.pro com.mi.earphone"),
    AppIcon(R.drawable.ic_youtube, 0xFFFF0000, """
        com.google.ios.youtube com.google.ios.youtubeproducer
    """, R.drawable.logo_youtube),
    AppIcon(R.drawable.ic_youtubekids, 0xFFFF0000, "com.google.ios.youtubekids"),
    AppIcon(R.drawable.ic_youtubemusic, 0xFFFF0000, "com.google.ios.youtubemusic"),
    AppIcon(R.drawable.ic_youtubestudio, 0xFFFF0000, "com.google.ios.ytcreator"),
    AppIcon(R.drawable.ic_zalo, 0xFF0068FF, "vn.com.vng.zingalo"),
    AppIcon(R.drawable.ic_zara, 0xFF5C5C5C, "com.inditex.zara.iphone"),
    AppIcon(R.drawable.ic_zhihu, 0xFF0084FF, "com.zhihu.ios"),
    AppIcon(R.drawable.ic_zoom, 0xFF0B5CFF, "us.zoom.videomeetings"),

    // 沒有品牌圖示的 App 依用途歸類，例如各家銀行
    AppIcon(R.drawable.ic_ai, 0xFF912BAD, """
        com.openai.chat tech.butterfly.app ai.x.GrokApp com.mixerbox.ios.priva-browser com.GuiVilFeno.com
        co.anysphere.sand com.topmuse.newmuse com.google.NotebookLM com.microsoft.officemobile
        co.vulcanlabs.moodtracker com.aliyun.ios.tongyi ai.nousresearch.hermes.mobile com.bigrowth.templates
    """),
    AppIcon(R.drawable.ic_apartment, 0xFF8D6E63, "com.Addcn.house591 com.rakuya.mobile.iosapp"),
    AppIcon(R.drawable.ic_baby, 0xFFD81B60, """
        com.hanunglee.eungapp2.prd tw.com.parenting.storytime jp.co.sakabou.piyolog
        com.amanefactory.totsukitoka com.growwithyou.app com.nighp.babytracker com.slothdevel.contractions
        com.interesting.babydiary cloud.inncom.cathay com.bluemobile.babylife com.funbox
    """),
    AppIcon(R.drawable.ic_badge, 0xFF5C6BC0, """
        osha.gov.tw.OSCCardAPP tw.gov.moi.tfido tw.gov.taipei.doit.Taipeipass gov.dhs.cbp.esta
        tw.com.iscom.Funtaichung tw.gov.npa.110APP com.taoyuan.TaoleCard
    """),
    AppIcon(R.drawable.ic_bank, 0xFF1E88E5, """
        tw.com.mma.xphone tw.com.landbank.mb.newrelease com.fubon.aibank tw.com.taishinbank.mobile
        tw.com.taishinbank.richart tw.gov.post.mpost tw.com.taishinbank.cardaily
        com.sunnybank.newmobilebankios tw.com.bok.bokmbapp com.chinatrust.mobilebank
        com.cathayholdings.mymobione com.yuantabank.bankinginyour.superapp.personal com.cathaybk.cathaybk
        tw.com.ESunbank.mobilebanking.release com.feib.mobile.pmb com.bot.ibank.p com.chb.mobile.pmb
        tw.com.hncb.NMBank com.firstbank.mBankForLite com.sinopac.dacard tw.com.tcb-bank.mbbank.released
        tw.com.megabank.mobilebank.pre com.ubot.wbank com.kgib.maib.prod com.firstbank.mbank
        com.sinopac.dawho com.dbs.cardplus.tw com.tbb.mb.prod tw.com.megabank.ffido.m com.entrust.pro.ios
        tw.com.scsb.ios.mbank com.obank.tw.ebank com.nextbank.ncbportal com.skbank.iphone.skbank
        tw.com.tcbbank.mobilebank au.com.westpac.ConsultWPC com.kakaobank.channel
    """),
    AppIcon(R.drawable.ic_beauty, 0xFFD81B60, "com.openlife.ios.poya com.osim.oneapp com.cafe24.ec.pluseoliveyoung"),
    AppIcon(R.drawable.ic_bike, 0xFF43A047, """
        tw.com.youbike.plus tw.com.youbike.psr com.moov.jets.sharingapp2 co.velodash.app
    """),
    AppIcon(R.drawable.ic_book, 0xFF8D6E63, """
        com.eslite.tw tv.lifechurch.bible com.nexa.pdf.yatin com.wedevote.WeDevoteBible org.lds.gospelstudy
        com.wedevote.bibleapp com.hyweb.mobileGIP.HyLibHCHCC2 com.claridy.TCLibApp
        TaoYuan.Public.Library.2.0 com.bookcast.podcast com.catNovel.novelApp com.amazon.Lassen
        com.books.barcoder com.tcsb.eshop tw.com.kland.hamibook com.readmoo.mooReader3 com.hyread.reader.v3
        com.apple.iBooks
    """),
    AppIcon(R.drawable.ic_browser, 0xFF1E88E5, "com.quark.browser"),
    AppIcon(R.drawable.ic_bus, 0xFF43A047, """
        tw.com.ubus.allnewubus tw.bus-plus.busplus nexti.ios.BusTaipei tw.hohsintw.location01.ios
        nexti.ios.BusTaiwan tw.com.beyond.KMLMAAS nexti.ios.BusTaichung com.bluejie.ebusTaoyuan
        tw.com.TMS.i84.highway com.foxconn.ibusios
    """),
    AppIcon(R.drawable.ic_cafe, 0xFF8D6E63, """
        com.wishmobile.cafe85 retex.app.tenren ml.technopartner.kopikenangan com.cama.app
        com.chagee.application com.chagee.application.zh com.nineyi.shop.s000451 stopover.cc.tearch
        com.nineyi.shop.s041208
    """),
    AppIcon(R.drawable.ic_calendar, 0xFFE53935, """
        works.jubilee.timetree com.chii.idays com.sawadaru.calendar com.abishkking.periodcalendar
        com.apple.mobilecal
    """),
    AppIcon(R.drawable.ic_camera, 0xFF912BAD, """
        com.dongwoo.ForReel com.lemon.lvoverseas co.retopro.memorylink com.burbn.basel io.lonepalm.Retro
        com.meitu.wink com.snowcorp.epik com.canva.canvaeditor dazz.camera.vintagecamera dev.mult
        com.meitu.mtxx pro.squeeze.compressor com.dopedevelopment.Panels io.lonepalm.Recaps
        com.Prominent.AICatch co.hanpo.Suila com.kakucut.editor com.photoeditor.retouchme.photography
        com.darinsoft.vimo com.cardinalblue.MusicBeatVideo com.nuphototw.vivisticker com.meitu.myxj
        com.imokahhhh com.nuphototw.vivipic com.dji.mimo com.xt.retouchoversea com.fanyingze.gloamcam
        com.shotex.videoeditor org.fanggu.filmroll com.fumio.tumugu-vlog com.jeyluta.camera7free
        com.shatter.app.ios com.zijayrate.analogcam co.hanpo.SuilaPix com.nuphototw.nuPhotoPlus
        com.blackmagic-design.DaVinciCamera com.lumi400.camera com.rawdirect.app com.trilliwon.pockettok
        com.liveyap.TimeHut com.quvideo.XiaoYing com.linecorp.b612 ylee.studio.instories com.snowcorp.soda
        com.xingtuai.app com.camerasideas.InstaShot com.frameoneapps.Crsel com.wondershare.FilmoraGo
        studio.flashcam.app tw.nianpri.PhotoPrint2 com.zh.timestamp.timemark.date.gps.time.stamp.camera
        com.cyberlink.youperfect com.adobe.lrmobilephone com.niksoftware.snapseedforipad com.mycam
        lightinlife.FlipYear com.campmobile.snow com.tapmuz.MapAnim com.YunFang.PhotoGrid sparko.app.com
        com.memvault jp.gr.java-conf.siranet.idphoto com.camera.photo.video.watermark.story.WatermarkCamera
        com.kiva.ios com.dubtake.app com.ricohimaging.grworld com.deepix.animefypic com.kwai.videoeditor
        com.Benqumark.KuaiMeiKuaiZhuang com.mediaeditor.video com.runwayml.mobiletest com.meitu.action
        com.vidure.6zhentan io.exitek.plasma jp.co.canon.ic.cameraconnect com.yengshine.proccd
        com.andyworks.camera com.abeecam.dv com.perfectcorp.ycvb com.jimengai.app com.patrick.Era
        com.hiti.Likoda-Photo com.light.beautyabroad com.dance.elephant.AICamera com.frontrow.vlog
        nami.ai.video.generator com.apple.camera com.apple.mobileslideshow AlexisBarreyat.BeReal
    """),
    AppIcon(R.drawable.ic_car, 0xFF78909C, """
        tw.com.ainvest.outpack com.cht.easyrent.iRent com.carplus.goSmart.store com.loopmaas.customer
        com.aicar.mod com.wowtchout.app com.FarEasternElectronic.ETC com.goxradar.map.navigation
        com.polstargps.cloudteam.polstar-map-ios tw.gov.freeway1968Ver2.Freeway1968HD app.doitwell.cctvs
        app.replit.tunnelvision com.iknow99.ezETC com.cruisecloud.SpeedCamera com.yangping.ios.newsbroadcast
        com.kingwaytek.TelematicsRaider app.doitwell.speedCamera org.asdvstudio.cctv com.Addcn.car8891
        com.daimler.ris.mercedesme.ap.ios com.hotaimotor.lexusplus
    """),
    AppIcon(R.drawable.ic_cloud, 0xFF039BE5, """
        com.pikcloud.pikpak.ios com.apple.iCloudDriveApp com.qnap.qmanager com.qnap.qfile
        com.synology.DSfinder com.synology.DSmail com.synology.kailash com.synology.DSdrive
        com.synology.DSphoto com.synology.DSfile
    """),
    AppIcon(R.drawable.ic_contacts, 0xFF78909C, "com.apple.MobileAddressBook"),
    AppIcon(R.drawable.ic_crypto, 0xFFFFB300, "com.bitoex.bitopronew com.vilcsak.bitcoin2"),
    AppIcon(R.drawable.ic_dating, 0xFFD81B60, """
        com.tantantribe.tribe sg.omi.chat com.asiaxokj.mm.mm co.cc.leslite com.litatom.Litmatch
        jp.eure.pairs-tw com.one.goodnight enterprises.dating.boo com.dopa.tw com.mosy.app
        com.grindrguy.grindrx com.theppy.app com.hooma com.moxco.bumble com.coffeemeetsbagel.mobile.ios
        pro.godok.gymworkconnect com.wakoo.app com.tsm.beebar com.facebar
    """),
    AppIcon(R.drawable.ic_document, 0xFF1E88E5, """
        com.orangeflytech.filescanner com.adobe.Adobe-Reader com.ocr.camscan com.smmservice.pdfeditor
        com.smmservice.office7 com.pdfreader.pdfscanner.documentscanner com.edetw.nextapp
        com.spn.scanxpro.prd com.editor.pdf.read.view.file com.tech.pdfviewerpro.pdftool.pdfviewerpro
        app.swiftpdf.advanced.converter com.roosterx.pdfreader.pdfeditor com.microsoft.Office.Word
        com.microsoft.Office.Excel com.microsoft.Office.Powerpoint com.view.picture.create.image
        com.a1office.docx.editor com.cuilingshi.fileextract com.rho.A1-Document-Editor
        com.kingsoft.www.office.wpsoffice com.apple.DocumentsApp
    """),
    AppIcon(R.drawable.ic_email, 0xFF1E88E5, "com.microsoft.Office.Outlook com.yahoo.Aerogram com.apple.mobilemail"),
    AppIcon(R.drawable.ic_entertainment, 0xFF912BAD, """
        com.bonjays.skcinema.test com.netty.cliff com.xinhe.tataxingqiu2 com.wejoy.weplay
        com.farsun.shortplay com.dreamelse.popop ai.babechat.app0 so.novelaplay com.ekrem.mediatool
        com.draw.guess.ios chat.melting.app com.seonwookkim.wakppubol com.hn816.wakppu com.eumhana.iu
        com.youyisia.peiwan com.printage.floze ai.crushie.app tw.com.e7play.E7PlayApp ai.frontia.app
        com.mallangball.app com.jiangjia.gif com.funeticspte.noviplay ai.tikita.tikitaMobile
        com.competegames.MyCard art.teamlab.exhibitions.app ai.tain.reelso com.dino.chat
        com.fungames.colorbynumber com.qx.popsquish com.kblue.valoshoptracker com.peterapps.radios.tw
        com.ufuk.carvia com.kamhee.plotzap com.livehivecorp.realchat live.mymi.ios com.meteor.miraimind
        com.lego.legobuildinginstructions cn.damai.iphone com.haoyunshengbei.app foot.ladycapcross.secret
        com.njl.cpy tw.com.xpark.ar
    """),
    AppIcon(R.drawable.ic_ev, 0xFF43A047, """
        com.norionenergy.icharging com.stockfeel.pluginntech com.yeunho.lvdian tw.com.evoasis.cpms.app
        com.upower com.denden.dendenapp tw.com.frihed.evalues tw.com.flyelephant.evbar com.xatori.plugshare
        com.compal.chargereel com.rays.ev.info
    """),
    AppIcon(R.drawable.ic_fastfood, 0xFFFB8C00, """
        com.ptc.logistics.mwd com.qburger.app2 co.thefeelgoodproject.pickle com.linkwish.mosorder
        au.com.dominos.Dominos tw.com.pizzahut.webapp com.spoonstream.bklebanon tw.com.pkcard
    """),
    AppIcon(R.drawable.ic_fitness, 0xFF43A047, """
        com.tracerofficial.tracer com.biji.hikingApp com.DominicChan.CaLoMei io.h2u.fitfoodlog
        build.designand.rise pro.godok.sozil jp.co.runners.tatta com.foodscanner.ai com.taroko.plus
        com.dreamiapp.dreami jp.co.omron.healthcare.omronconnect io.h2u.pano me.ffapp
        com.worldgymtaiwan.wgapp com.yaoyutech.HealthTracker com.taejinketo.inoutwebviewapp
        com.calorietrack.ten.jyw cn.fitdays.fitdays tw.com.xuanen.appwd2 com.fan.HemoVantaBPTracker
        com.topapp.Interlocution com.fatsecret.caloriecounter com.StratixLimited.CarePal
        com.apr.digitalclinic com.inbody.inbody2014 com.bunnit.hajaios Taiwan.Zheng-Xiang-Ke.Hikingbook
        com.pulsenow.heartcheck com.nuli.app com.ideation.Stress com.tw.vkang.wow3
        com.wisemeal.ai.calorietracker gen.tech.BetterMe com.nutruelife.mealplan com.gunthermarktl.stepapp
        com.magicparklabs.Zestimer co.luminaapps.EchoTree step.rank.dominivisio com.chipsea.btWeighEn
        com.huawo.larmi iTravel-Tech.Marathon com.condiapp.condi cofit.me com.handa.dafit
        com.myfitnesspal.mfp com.bookfastpos.MoreFit com.pacer.pacerapp com.clarymind.clarymind
        com.ito-technologies.Pedometer app.molife.tracker cc.relive.reliveapp com.ceonlabs.zones
        tw.com.xuanen.appcyc2 co.hyperwell.prod com.ansn.healthcare.app.prod com.huami.watch
        com.fit.bodynote calife.calories.food.scanner.ai tw.com.tvbs.gobbleverse com.calog.calog
        com.cohesiondata.dhp.hrb com.rabchun.dayboards com.fourdesire.spacewalk com.mecotech.youdon
        com.huawei.iossporthealth com.fit-foxconn.FitLOHAS com.kxpilates tw.com.xuanen.appfe
        health.sleep.sounds.tracker.alarm.calm tw.com.xuanen.appfu03 com.xs.imoni
        com.dream4today.HeartRate.Free com.omceanbooking.app
        app.welldo.ai.stress.tracker.hrv.watch.health.monitor com.bookfastpos.beyourfitness
        com.weiwentech.dishes com.amwayglobal.healthyhome com.pg.oralb.1314.im.0046 com.chipsea.btWeigh
        com.aanug.kokoroom de.nuttyco.mymory com.alltrails.AllTrails com.apple.Fitness
        com.garmin.connect.mobile com.garmin.connectiq com.garmin.golf com.garmin.Dive com.garmin.inreach
        com.garmin.gecko
    """),
    AppIcon(R.drawable.ic_flight, 0xFF039BE5, """
        com.evaair.evamobile com.starlux.cale com.chinaairlines.mobile30 com.flightyapp.flighty
        com.mccann.CXMobile net.skyscanner.iphone com.tigerairtw.ios com.uni.UniMobile
        com.mandarin-airlines.app se.resenatverket.FlightRadar24-Free com.flyscoot.ios
        com.AsiaMiles.AsiaMiles com.delta.iphone.ver1 com.flightaware.iphone.live-flight-tracker
    """),
    AppIcon(R.drawable.ic_fuel, 0xFFF4511E, """
        com.cpc.cpcpay com.fpcc.formosa tw.com.npcgas.member tw.com.mechsmile.app
    """),
    AppIcon(R.drawable.ic_gaming, 0xFF912BAD, """
        com.lxy.forum com.find.finger.house com.aly.global.tf.ios com.slg.policewar com.northlane.stepCty
        com.topking.ios com.wuwangzhang1216.crispysquish com.akkram.cozybyte
        com.lasertag.lightwars.paintball com.oakever.meowdoku com.coopkitchenllc.familystyle2
        com.jigsaw.master.horror.ios puzzle.yarn.sort.craze com.farlightgames.pgame.ios com.xia.basedemolish
        com.grandgames.catblockjam com.herogame.ios.xxyz.rpg.tw com.agavegames.findthecat2
        com.projecthibiya.badminton com.iyagames.flotshelter.global com.lml.tricky2 com.silverwingtw.ios
        com.fatmerge.global com.blockpuzzle.us.ios com.hollywood.merge com.nebula.rotaterings.ios
        com.werewolfios.global com.dynoracer.game com.openew.monster com.pg.slice com.ttpcw.words.puzzle.ios
        com.vitastudio.mahjong com.fartbuddies.game com.CircleGames.TidyRoom com.grandgames.magicsort
        com.moonactive.cmboard com.sialiagames.sgzzqb.tw com.elementagames.silverpalace.apple
        com.merge.game.foodstars com.friedrichhenle.steptownapp com.game.xcompute.ltd com.manacell.hamster
        com.Chodun.CatGunner com.playland.wytlj net.gameduo.ks com.igs.starparty.ios com.gof.global
        com.project.idle.cd com.epicoro.castleclashers sorting.tile.triple.match.3d.goods.puzzle.games
        com.brain.crazy.joygame.ios com.uncosoft.wordpuzzle com.oakever.arrows net.gameduo.jt
        com.multicastgames.butcher com.rotatelab.cubeblast com.fartgame.farttogether com.wool.jigsaw.connect
        com.moonactive.jellybusters com.garena.game.mho com.playstrom.shikblock com.supercell.laser
        com.tomato.ios.hkssbhc ios.gridplus.busjam.carpuzzle com.playrix.township-ios com.pzsg.ssgd
        com.fox.jstwios com.loop.moneysort com.akkram.littlebean com.loop.packedloop
        com.sniper.shoot.hide.game com.sled.surfers.game com.ecffri.arrows com.survivor.ace
        com.mobirix.hamdoku com.garena.game.kgtw com.mobibrain.championforge com.boge.lgmahjongios
        com.legendwx.ios com.riftsky.mfo.ap.ios wood.bolt.wordle.screw.nuts.puzzle
        nut.sort.color.puzzle.screw.stack.organize com.playstrom.keycap com.garena.game.df
        com.lemjoy.oversea.ios.roomsortpuzzle com.diydyue.twolaz com.leyoios.mylittlelandlord
        com.MelsoftGames.FamilyIsland com.symflo.cozytinystays com.pixery.mythicsurvivors
        com.run.tower.defense jp.co.goodroid.hyper.puzzle.arrows3dcubepuzzle com.gearpaw.defenders.td.game
        com.top.detective.ios com.starutopia.global.ios com.JindoBlu.OfflineGamesIOS
        com.unicostudio.braintest com.finger.hsgame com.s01.global com.microsoft.smartglass
        com.nintendo.znca com.nintendo.znsa com.apple.games com.rileytestut.Delta
    """),
    AppIcon(R.drawable.ic_groups, 0xFF1E88E5, "com.cisco.squared"),
    AppIcon(R.drawable.ic_headphones, 0xFF912BAD, """
        com.zoundindustries.MarshallBluetooth com.marshallgroup.marshall com.tpvision.headphone
        com.mono.speaker.headphones.connect com.bose.bosemusic com.bose.boseconnect jp.co.sony.songpal.mdr
        jp.co.sony.audio.companion
    """),
    AppIcon(R.drawable.ic_health, 0xFFD81B60, """
        org.iggymedia.periodtracker com.withings.wiScaleNG com.philips.ph.hw.ohc.sonicare com.apple.Health
    """),
    AppIcon(R.drawable.ic_home, 0xFFFB8C00, """
        com.dreame.smarthome com.tuya.smart com.tvremote-smart.app com.secom.myvita3 com.dyson.dysonlink
        com.roborock.smart com.tuya.smartlife com.philips.cl.nutriu com.nestlabs.jasper.release
        com.wohand.wohand com.eco.global.app com.eufylife.EufyHome com.oceanwing.z.smarthome
        com.lumiunited.pre.homekit com.amazon.echo com.apple.Home com.panasonic.smartapp
    """),
    AppIcon(R.drawable.ic_hospital, 0xFFE53935, """
        tw.com.everfortuneai.pd.healthaiprocess.app.cmuh io.h2u.examine.pano tw.gov.nhi.NHIAppPhone
        com.fesc.ehpay tw.gov.ntuh.regapp cmuh.tw.CMUHRegSystem tw.gov.vghtpe.queryprocess io.sparktech.tmuh
        io.sparktech.shh org.mmh.phonereg com.abbott.librelink.tw org.cgh.app tw.ntucc.app com.cidt.tpech
        com.ebmtech.TsghPapp tw.org.cch.HospitalRegistration tw.edu.ncku.hosp.mail.teset tw.org.chgh.aiapps
        tw.org.kmuh.app.ios.netreg com.einstein.VGHTC com.h2sync.h2syncapp2 com.revivasoftworks.Snore-Lab
        com.24drs.ShowSmartHealthCare com.mds.volunteer.ast tw.org.csh.aiapp com.lsh.lshreg org.skh.app.tw
        tw.com.vghks.VGHKS-Online-Registration io.sparktech.wfhios com.ktgh.APP1 com.cidt.sph
        com.firhed.Hospital.Register.ArmedForceTYSD com.tzuchi.tzuchimedicalapp tw.com.sw168.forcerehab
        tw.com.kingcome org.tpech.virtualhospital com.sltung.appreg com.auhmedicalreact
        com.IndexBody.IndexBodySpine com.goodliver.healthcheck cych.register.app org.jah.phonereg
        com.ghsha.HomeAngel com.resmed.myair.apac com.frihed.hospitalregister.binkun org.cthyh.yhreg
        tw.org.chimei.CMHApp001 com.firhed.Hospital.Register.CCGH com.bionime.GP980-CGM-iOS
        com.frihed.hospital.Tcmg com.eda.myapp com.pek.mackay.ermis
        com.tzuchiorganization.TaichungTzuchiMedicalApp DeLin.DLAR.YK tw.org.eck.frihed-hospital cn.hsa.app
        com.frihed.Hospital.ArmedForceTCSD org.nativescript.LibreLinkUp com.bionime.GP920-iOS-Rightest-care
        app.bpjs.mobile tw.com.yuanhosp.YGHApp com.production.JFofficial iscmlab.HeadacheMedicalDiary
        com.boehringer.goodHealthPartner com.uic.uicapp tw.gov.PTVGH-Online-Registration com.uancare.tygh
        com.stm.hospital com.pegavision.Lens com.connexx.rta com.veccs.recovercprapp
        com.aligntech.myinvisalign-apac app.estork.info org.pohai.pohaihealthplus com.oticon.app
        com.frihed.hospital.ArmedForceZYSD com.frihed.hospital.CSHSD tw.com.kobayashi.member.app
        com.ivftaiwan.careu cloud.inncom.lcy com.uptodate.expertai com.frihed.Hospital.Chanhung
        com.may.hma0131 DeLin.DLAR-UM com.raiing.iThermonitor org.reactjs.native.example.CL-APP
        tw.org.joseph.JosephHospitalAPP01 com.bionime.gp926 tw.gCreate.quee vn.frt.longchau.client
        org.kfsyscc.patappiOS com.resmed.montecarlo com.healingpaper.GangnamSister com.galaxy.health.bp
    """),
    AppIcon(R.drawable.ic_hotel, 0xFF5C6BC0, """
        com.agoda.consumer com.ihg.priorityclubrewards com.giant.Fullon-Hotels
    """),
    AppIcon(R.drawable.ic_insurance, 0xFF00897B, """
        com.nanshan.iphoneapp.ces com.fubonlife.mobileCplus tw.com.cathaylife.CathayLifeB2C
        tw.org.lia.roc.passbook com.mli.MliMobile com.skfh.iphone.skl tw.com.chinalife.customer
        com.chinatrustlife.push com.fubon.insurance.ios.B2C
    """),
    AppIcon(R.drawable.ic_key, 0xFF78909C, """
        com.microsoft.azureauthenticator com.duosecurity.DuoMobile com.wisdomalls.auth com.apple.Passwords
    """),
    AppIcon(R.drawable.ic_location, 0xFF43A047, """
        com.chaiche.drivesafe com.navitime.inbound.commerce com.gpstracker.sharelocation.app
        com.speedometerproapp.Speedometer com.kingwaytek.NavikingTelematics com.austronesiatw.gotw
        gps.godmaps.tw net.daum.maps tw.com.TMS.i84TC2 jp.co.denso.NaviBridge com.live.earth.EarthVista
        br.com.papanis.NaoDurmaNoPonto com.wayzen.app com.hantek.app at.wienerlinien.wienmobillab
        com.feibi.delta com.topmost.RevsApp tw.gis.bu.tgcar co.32tech.dashla tw.samejantravel.Samejan
        com.vianavigo.iphone com.gps.maps.navigation cc.ev-charge-route jp.co.navitime.NAVITIME
        net.suann.ranger com.yamaha.tngr azdev.citymapper com.linbros.ev com.papagoinc.papago.papagonavi
        com.gnavigation.mobile com.vasu.streetly.street.view.map com.weapon6666.geoobjectmap.Toilet
        com.mitac.SpeedGuardApp com.polstargps.polnav.PolnavMobile com.noodoe.noodoe
        com.kingwaytek.NaviKing3D.Std jp.co.toyota.myroute tw.gov.KSGTruck com.hantek.ltc-driver-kaohsiung
        studio.autoit.spotping com.locchanger.app org.gesrt.drawing jp.co.poppop.Orbis com.michika.app
        com.ankagis.SatelliteMap th.ac.mahidol.clare.gorail com.kakao.metro jp.d-advantage.locasma
        com.hpeak.parking com.autonavi.amap com.apple.Maps com.apple.findmy com.apple.compass
    """),
    AppIcon(R.drawable.ic_lottery, 0xFFE53935, """
        com.TaiwanLottery.NewMobileSelect tw.idv.pilio com.giantstudio.TaiwanLotto
    """),
    AppIcon(R.drawable.ic_luggage, 0xFFFB8C00, """
        tw.com.fontrip.citypass.taiwan.production com.kkday.member com.globalblue.ios.Global-Blue
        com.globaleur.taxi com.hotaimotor.chicTrip tw.com.eztravel.ezTravelApp jp.co.usj.guideapp
        taichung.accident com.liontravel.ios.consummer com.msccruises.MSCForMe com.jc.travelstamp
        th.go.immigration.thim com.disney.hongkongdisneyland com.junlando.japan.menu
        com.disney.shanghaidisneyland com.willie.Funlidays com.mezhevikin.converter
        tw.com.chailease.ios.shareCar com.WanDaTong.tbs com.handysoft.higoScooterApp com.flypeach.flypeach
        com.konest.MapCN com.collinson.prioritypass.aire group.otcs.jptransit com.lumianimation.travelguide
        com.koreanair.passenger tw.com.colatour
    """),
    AppIcon(R.drawable.ic_messages, 0xFF43A047, "com.mplusapp.mplus com.zello.client.main"),
    AppIcon(R.drawable.ic_mic, 0xFFE53935, """
        com.record.ocrnote.voicetotext com.starmakerapp.starmaker tw.net.ibiz.ios.CashBox
        tw.net.ibiz.ios.Holiday com.cmedia.HiKaraRemoteController com.apple.VoiceMemos
    """),
    AppIcon(R.drawable.ic_movie, 0xFF912BAD, """
        com.showtimelive.app tw.com.maimai.showtimes tw.com.langshin.AmbassadorLookMovie com.movie.Mirmar
        com.douban.frodo
    """),
    AppIcon(R.drawable.ic_music, 0xFFD81B60, """
        lucasleung.flytix com.rymo.musicvideo com.mwm.piano-app tw.com.skysoft.iPhone
        com.oceanwing.SoundCore com.song.ailab com.DamFin.com com.mpaghq.mymusicfive com.bing.lyrics
        com.tencent.QQMusic net.residentadvisor.RA-Guide com.soundcorset.client.ios com.mwm.sampler-app
        com.my.gaoge com.clhs09.piano com.headset.Shokz ai.suno.sonus
        com.visualmidi.app.perfectpiano.Perfect-Piano com.kugou.kgyouth com.mwm.guitartuner
        com.panoramicsoft.metronome co.weverse.album com.jixianghao.fmradio mobi.digitalminds.itunerfree
        com.harmankardon.oneapp streetvoice.streetvoice.streetvoice com.kareokie.ios com.ovelin.guitartuna
        com.sonkins.tguitar com.zeroeratech.lyricisland com.goodmusic-corp.KaraDoReMi
        com.coachguitar.coachtuner com.hemin.mp3editor app.hitokara com.jlab.audio com.dmslabs
        com.musescore.player com.bkcoding.radiogoapp com.audioeditor.supersound com.bang-olufsen.OneApp
        net.yuuwoods.CallNotif com.accurate.rich.recogize tw.com.olis.bestradio com.ninerwong.MuYu
        com.audioobjects.tone.gen com.jsplash.tuner tech.miidii.MDVinyl com.hemin.mp42mp3 ai.moises
        com.jaeyoungcho.crescendo com.frozenape.tempolite com.muzlive.KihnoAlbumPlayer free.music.downloader
        com.pixery.songai com.podio.podcasts.radio com.easybrain.make-music ihara-product
        jp.zumec.SimplePiano com.melodis.soundhound.free app.podcast.cosmos piano.edu.gismart
        bg.adamou.kyriakos.music com.synic.app co.rocket-apps.ios.radio tw.com.olis.HitFM
        com.ryuudev.kumasan com.91pu.app com.positivegrid.jamupeditor com.ou.reverseplay
        com.archetstudio.metrotune com.nintendo.znba com.kihno.player com.streamsoftinc.sony360RAmobile
        com.liyao.nexfes com.autumnrockdev.Nail-the-Pitch com.blitie.soda li.kexin.lyrics
        dev.y.nobu.ReversePlay co.exploreapps.aimusic com.mobiunity.htmusic com.apple.MobileStore
    """),
    AppIcon(R.drawable.ic_news, 0xFFE53935, """
        com.oath.super cc.vocus.app com.starlux.clio tw.taiwandreamer.warroom.public com.ettoday.ETNews
        net.52886.app com.tencent.info tw.com.tvbs.tvbsnewswebbase uk.co.bbc.news
        tw.com.cw.commonwealth.cwapp jp.or.nhk.nhkworld.tv com.udn.edn.plus com.soundon com.netease.news
        com.ltn.news com.yahoo.twNews tw.com.ustv.news.iosApp com.cna.newsforiphone rs.objektiv.app
        com.SETN.SET com.ctee.mobilenewsreader tw.com.cw.commonwealth.cwmag com.udn.UDNNews
        dev.ctinews.jbravo.userapp tw.com.uanalyze.Article com.bw.business.ap02 com.nytimes.NYTimes
        tw.net.ebc.EBCNews com.thekono.konolibrary com.sina.sinanews tw.com.news98.appmg
        com.lokintech.modaiji jp.gocro.SmartNews com.owletlab.Gnews tw.com.infotimes.chinatimes
        tw.com.ustv.biz.iosApp com.dowjones.WSJ.ipad com.economist.lamarr cc.nexdoor.stormmedia
        com.thomsonreuters.Reuters gov.bbg.voa cn.com.people.communistparty sdzwfwiPhone com.kemendag.kdei
        com.iscreen.wealthgrp tw.com.infotimes.PicassoPhone news.nextapple au.com.nexty.SydneyToday
        com.sctv.scfocus com.nikkei.asia com.microsoft.axp-ios.BingNews com.digitimes.digitimes-news-adhoc
        com.mirrortv.mnews com.ranchero.NetNewsWire.iOS cn.thepaper.paper com.5e.5eplay
        com.jiuqiu.blockbeats com.kocpc.kocapp com.nytimes.cnReaderiPad org.ddm.magazine.anhe
        tw.com.taiwanplus com.sph.cnd.zaobao.iphone.row com.cna.newsworldforiphone
        com.nbcuni.cnbc.cnbcrtipad tw.ailabs.pttai.miin com.nownews.news com.newmobilelife.xsfreepro
        com.newmedia.bccnews com.evolve.podcast com.evevo-tech.arkwarning come.bw.Business.AP01
        jp.ntv.ntv-app com.now.news com.invest.Investor com.apnews.ipad.mobilenewsdevel
        com.podbean.app.podcast
    """),
    AppIcon(R.drawable.ic_notes, 0xFFFFB300, """
        com.sawadaru.memo tw.com.taiwanIntelligentlife.cardService com.yocto.melonote com.nomoreviolence.kil
        com.microsoft.to-do com.microsoft.onenote com.apple.mobilenotes com.apple.journal com.apple.freeform
    """),
    AppIcon(R.drawable.ic_package, 0xFF8D6E63, """
        com.tradevan.ios.forms com.sf-express.SuYunTongHMTO com.feimajy.taijiyun com.easyvan.user
        com.suda.icat com.bankpro.enpt.suda.scat com.idigifun.mailtracker com.dhl.exp.dhlmobile
        com.fedex.mobile.home
    """),
    AppIcon(R.drawable.ic_parking, 0xFF1E88E5, """
        io.piesystems.customer fetci.eTagGO.PRD com.uspace.uspacepremium com.alfred.parkinglot
        tw.com.park24.parkingapp com.pklotcorp.autopassapp com.uparking.space4car com.vivi-park.vivipark
        com.ryanjan.minicarPublic
    """),
    AppIcon(R.drawable.ic_pets, 0xFF8D6E63, "com.etipets.app tw.com.petpark.prod"),
    AppIcon(R.drawable.ic_pharmacy, 0xFF43A047, """
        com.greattree.storemember tw.com.watsons.app com.tintin.tintinapp com.matsukiyo.app
        com.nineyi.shop.s002131
    """),
    AppIcon(R.drawable.ic_phone, 0xFF43A047, """
        gogolook.whoscall com.yulon.yescharging com.apple.mobilephone com.apple.facetime com.jio.myjio
    """),
    AppIcon(R.drawable.ic_power, 0xFFFFB300, "com.taipower.taipowerapp"),
    AppIcon(R.drawable.ic_print, 0xFF78909C, "com.suofang.jcbqdy com.epson.Epson-Smart"),
    AppIcon(R.drawable.ic_receipt, 0xFF00897B, """
        money.com.invoicemanager com.getone.itonii tw.cof.invoice tw.gov.invoice com.ajinerp.invoicego
        money.com.smoney ez.chen.invoice com.kevlina.budgetplus com.jc.rollymoneytracker
        com.swalloworks.rakurakukakeibo com.gogolook.rooney com.tw.FriendoLoyaltyCards
        com.ecloudmobi.CloudInvoice com.krniu.pays tw.bearsaving.cockpit com.spark.account
        com.lightsplit.Lightsplit com.fourdesire.fortunecity
    """),
    AppIcon(R.drawable.ic_restaurant, 0xFFF4511E, """
        com.wowprime.app com.tastetaiwan.client com.club31.tw com.lakaffa.app com.ieat.app com.wa10.member
        shop.howsense.nidin-member-app com.xurf.lamorning tw.co.akindo-sushiro.ay.sushiroApp
        com.mercuries.app co.catchtable.m2 com.giant.Ichiran.tw com.chientu.app
        com.weecreation.shop.rododohotpot com.weibyapps.iorder com.jawebs.baedal tw.com.familygourmet.FIGapp
        tw.com.33mori.morimoriyakiniku com.meituan.itakeaway com.MitacHikari.Myqueue com.toponepot.app
        com.contextoptional.OpenTable com.weecreation.shop.sahansisteak com.dtf.dtfapp
        com.weecreation.shop.ippudotw com.chaochaoshishi.nosh com.weecreation.shop.donutestw
        com.thepolydice.icook com.tw.cokeplus.app tw.com.jinher.tzmlApp2 com.joyo.client
        com.cloudxurf.fivestar com.weecreation.shop.gokujo com.fang.vip jp.mcdonalds.coupon
        com.KADXUSqHEnAY.LuckyMeal com.autoreserve.AutoReserve com.weecreation.shop.choxuyuantw
        tw.com.tvbs.news.food.topnews.bestfood.restaurant.news.supertaste.news.ratings.news
        com.weecreation.shop.donq me.ele.ios.eleme com.nineyi.shop.s000410 com.cinpos.morning
        com.humblehouse.humblehouseApp com.edenred.saboten com.2350.vip com.weecreation.shop.gooddeedstw
        com.eatr.eatr com.goshuttle com.sankuai.sailor.ifooddelivery com.iosmandroid.tarifdefteri
        com.kakapengpeng.app com.hungryPanda.waimai com.gb.com.GBLifeAPP com.weecreation.shop.shiangtw
        com.eztable.eztable com.allthecooks.ios com.nestle.us.nespresso.nespressosmartmachines com.wdk.hmxs
        com.weecreation.shop.apliustreetittw com.greenbite.vegigo com.dd1331.beggarmap
        com.weecreation.shop.moopottw com.mealant.tabling app.recimora.mobile com.c4mprod.lafourchette
        com.hty.present com.indolj.movenpick com.boostime.poke com.linkwish.dayungsapp com.HungryHubiOSApp
        com.tpblog.www io.goSnappy.Snappy.cococalgary com.flaps.shiheryue
    """),
    AppIcon(R.drawable.ic_scanner, 0xFF78909C, """
        com.dreamappstudio.scannerfree com.adobe.scan.ios com.zuletteran.scannerfree
        com.technest.QRCodeScannerforiPhone.barcodescanner.qrreader qr.code.barcode.reader.scanner.ai.app
        com.firepk.qrcode com.nengwentech.qrcode com.intsig.CamScannerLite com.glority.everlens
        com.voyagerx.scanner com.sawadaru.qr
    """),
    AppIcon(R.drawable.ic_schedule, 0xFFFB8C00, """
        com.hzjuzhi.FloatingClock com.forestapp.Forest com.nuhox.superjogging CMoney.SlowJogging
        com.apple.reminders com.apple.mobiletimer
    """),
    AppIcon(R.drawable.ic_school, 0xFF5C6BC0, """
        tw.zuvio.IRS com.FinancialLicenseQuiz kr.epopsoft.word com.selabs.speak-v2
        com.betterme.leapahead.bookcast com.moymer.falou ai.praktika.app ai.ahaboard.app com.skimmify.toeic
        com.LongTanEntertainment.DroneTestSimulatorTaiwan com.langster.languages
        io.orbitstudios.widgetvocabulary com.EnglishCool.Vocab com.karteto.application com.grimReaperWords
        com.theanemonelab.dailykanji com.wisdomgarden.trpc com.sentiaread.app ai.loora.Loora-iOS
        com.listenLeap.app com.coolenglish.TestCool com.tokoinc.tokotutor io.learnjapanese.SuperKanaDrill
        com.zeon.GuardianCare com.aideastudio.schooladventure cn.danatech.xingseus
        com.brilliantcorp.japanesetube es.monkimun.lingokids com.amikoapp tw.zeroegg.bopowrite
        com.popodog.stories com.amc.english4u CMoney.EnglishWidget com.wordup.iosapp cool.sat.knowledge
        com.TFAM com.codeway.aitutor com.sociallix.tfrc com.extramile.testora com.impublishing.imreadingpen
        dash.Lingard com.us.nobarriers.elsa-ios in.hahow.Hahow2C com.hypernovacorp.navatar
        com.talkme.speak.english tw.tyche.voicetube com.NTCL.ibook com.maxstudy.maxstudy tw.edu.tp.cooc
        com.pallo.passionTimerScoped mobi.eup.jpnews com.nihongotojapan.app com.inflab.thaw
        com.amazingtalker.tutor.platform cc.pressplay.quill com.yamol.exam com.tripodsocial.apps.tandem
        me.mycake tw.ischool.mobile.NewTaipei com.mizuvt.jlpt-client.free com.boniotw.global.pagamo
        net.1campus.app com.tutorabc.tutorglobal com.yiho.gsatprototype tw.com.vocabknow.vocabgameApp
        com.lingwa app.topikseed com.picoai.languageapp com.astra-ai.app
        com.lingivo.ailanguagetutor.learning.speak com.yakforenglish.app com.eup.heyjapan com.lingodeer
        com.vitotechnology.StarWalk2Free org.tabf.lovelearning com.perng.handy990 tw.com.ltedu.englishgogogo
        com.noctuasoftware.stellarium-mobile-plus com.readleafy.app com.tocaboca.tocalifeworld
        com.mizuvt.topikplus com.picturerock.rock com.dogtor.superbFlutterApp com.chihlee.plus.ChihleePlus
        com.cleverlearn.saylo com.deepstash.application com.SingingFish.SudokuGame com.desmos.Desmos
        wenlu.store com.stayjp.app math.games.toddler.and.kids fengyi.apps.DrivingLicense
        fengyi.apps.MotorLicense
    """),
    AppIcon(R.drawable.ic_scooter, 0xFF00897B, """
        com.gogoro.MobileApp com.wemoscooter.ios com.limebike com.gogoro.goshare com.Luup.LUUP
    """),
    AppIcon(R.drawable.ic_settings, 0xFF78909C, "com.apple.Preferences"),
    AppIcon(R.drawable.ic_shopping, 0xFFF4511E, """
        com.gu-global.customer.app.tw com.coupang.lightspeed com.nineyi.shop.s041566 com.alibaba.wireless
        com.momoshop.momoshopapp com.testritegroup.crm.holaapp com.testritegroup.crm.loyaltyapp
        com.xunmeng.pinduoduo tw.com.nitori.points sg.decathlon.app com.mercari.globalone.ios shop.koca.app
        com.nineyi.shop.s041337 com.nineyi.shop.s042105 com.nineyi.shop.s041490
        com.uniprosperity.qcommerceapp zzkko.com.ZZKKO com.musinsa.global com.nineyi.shop.s042077
        com.mercuriesassociates.familyshoes px.com.nineyi.shop.s000002 com.popchill.popchillapp
        com.abcmart.ios com.shoplineapp.sl50percentshopline com.nineyi.shop.s042198
        com.japan-toreca.falcon9.prod Com.tkec.kuai3 io.taiyi.tw.online1kuji com.taobao.fleamarket
        com.mbcwjc.appstore tw.com.uvaco.app tw.com.gohappy.www com.amazon.Amazon com.thecarousell.Carousell
        jp.fastmedia.05BC8643 com.nineyi.shop.s016525 tw.familymart.supersell com.nineyi.shop.s041442
        tw.com.dataexpress.memberapp us.sinsa.dopa com.jytapp.app com.360buy.jdmobile
        com.nineyi.shop.s041953 com.rym.door.inter com.nineyi.shop.s041053 com.unistyle.unistyleapp
        com.momentum.momapp com.nineyi.shop.s037223 travel.kup.app com.ruten.rutenBid
        com.nineyi.shop.s001257 com.nineyi.shop.s002164 com.nineyi.shop.s041994 jp.fastmedia.F2A4841D
        com.nineyi.shop.s040127 com.maas.heimavista.okrtcoios.as com.toas2t.ios iHerb.iHerb
        com.nineyi.shop.s041320 com.URLivingFintech.URLiving com.nineyi.shop.s039836
        com.fastretailing.stylehint tw.com.game4fun.www.V2 com.nineyi.shop.s041885 com.nineyi.shop.s038911
        com.buynship.BuyandshipApp com.pchome.shopping com.yahoo.ECShoppingApp com.linecorp.twshopping
        com.afterpay.afterpay-consumer com.siwuai.duapp com.alibaba.iAliexpress
    """),
    AppIcon(R.drawable.ic_social, 0xFF1E88E5, """
        com.ryuckle.chalkshare com.O3O.PicPetNewVersion com.newchat.hai co.benx.weverse com.maker.sugo
        com.pikabu.Pikabu com.campingroom.app dev.ymin.Peeps com.mixerbox.tomodoko co.melikey.ios
        com.yangpark.connecting com.addcn.duyo site.pooki.pooki tw.com.cfd.Voxy com.audio.yoho.ios
        jp.co.cynex.bana net.222studio.everytime com.makingm.spaceplayer us.bloomi
        com.isharing.iSharing-Lite com.funiverse.purpo com.gg.gleezy com.kakaoent.berriz
        com.dearu.bubble.jyp chat.hifun.ios com.skool.skoolcommunities com.cardinalblue.buzz com.soulapp.cn
        com.jype.fans com.vr.sayheymandi Kr1s.Valorant com.oaxis.socialcircle com.super-smash.bumpy
        com.cameracapsule.app com.life360.safetymap com.netease.lofter com.studiow.MagicHour
        live.citymate.app com.postype.app com.tt.new.pdlive com.miHoYo.HoYoLAB tw.com.eatgether.EatGetHer
        com.locket.Locket tw.com.gamer.bahabook com.everysing.lysn com.unigents.unigents io.twostrangers.ios
        com.www.moji com.gryphline.skport com.nhncorp.m2app kr.thingsflow.HelloBot com.hpcnt.azar
        com.sunmee.app com.vostic.ios com.oun.hearting com.choso.duyenhouse ooo.foo com.dcard.app.Dcard
    """),
    AppIcon(R.drawable.ic_sports, 0xFF43A047, """
        com.timsucompany.taiwanfishingmap jp.co.knowhere.smarttrackgolf app.laiyiju.mobile
        com.consumedbycode.slopes com.dude.fishingApp com.pickletown.app jp.co.knowhere.smartscout
        com.servetw.serve com.weecreation.shop.reagensport jp.co.kdl.yukiyama jp.skisos.app gg.dupr
        co.reclub com.YYsports app.goskinow.goskinow com.yscoco.watch com.2ksports.sherpa golf.teepa.app
        com.hupu.games.pro com.spo.CJSportsCenter com.poca.scoreKeeper com.laclippers.fanapp
        tw.com.yobro.app tw.com.dabiapp.cyc com.jetlab.chairgunelitelight tw.com.fucity.app
        com.hungyi.zipiowatchios com.greenJacketSports.Golface-iPhone tw.com.sportsgiant.app
        com.bookfastpos.qianjinnew com.AppliedBallistics.Iphone com.pipibro.app
        com.jollyturns.JollyTurnsSkiRide tw.com.xuanen.appgl com.xiangqi.prod app.snowcompass.mobile
        com.sally.danceappmcp com.data4sports.app jp.co.runners.dorehashiru app.ctpclub.player
        com.edwinchan.Scoreboard com.milkidea.Golfriend com.fenxuekeji.SkiSpeed cc.playsport.playsport
        com.Smooth-Swing.Golf-GPS-Smooth-Swing com.athleticsline.golfca com.swing.iCaddie
        com.tencent.sportskbs com.jsports.jplay com.credot.golf.reserve.app jp.fastmedia.7C057045
        com.beybladeai.app org.gnuyen.bstimer com.bookfastpos.brickboxfitness
        com.greenJacketSports.golface-ecommerce-iphone com.impulsiolabs.card com.bookendstudio.shiomeweb
        com.shimano-etubeproject.iphone cn.golfonline.golfjoyspace2app com.foxwq.yhwqhd
        com.osmgolf.18Birdies pitchlab.PitchLabAI com.tide.window.ellsworth com.toosterx.app
        com.supersports.point.member com.dennisli.volleyballboard com.evlonsoft.coachBasketballBoardFree
        com.adibo.faqiuji jp.luxza.GranDarts vg.real jp.co.yamap com.goforone365.abc com.nonoia.shaply
        com.jotangi.smile com.limret.undotsushin com.jsty.app com.nakapon.bsc com.bookfastpos.impactfit
        net.metatensor.boxmaxxing com.tsg.skyhawksIT com.fodmltd.OfficialF1 com.onesports.score
        com.espn.ScoreCenter com.acer.CtbcSports CMoney.BrianSlowJogging com.cardhobby.usa
        com.giant.app.RideLifeFamily2.0 cc.playsport com.international-training.app com.qiutangoal.score
    """),
    AppIcon(R.drawable.ic_stocks, 0xFF43A047, """
        com.twca.twid.ios.prod com.cnyes.news.ios com.wallstreetcn.news.global tw.com.tdcc.epassbook
        com.yuanta.nexus.ios com.fubon.securities.fubonaipro tw.cathaysec.STP com.SinoPac.iSmartStock
        CMoney.Chipk CMoney.SuperTrendK tw.com.mitake.touchstock.mtk com.ctbcsec.insight com.mitrade.mobile
        com.esunsec.EsunService CMoney.ActiveETF tw.com.mitake.touchstock.fbs com.SinoPac.Wealth
        com.cathay.securities.tw.mBroker tw.com.tcbbank.touchstock com.stake.stake com.apple.stocks
        app.tw.tide
    """),
    AppIcon(R.drawable.ic_store, 0xFFFB8C00, """
        com.uniprosperity.mobile.one tw.com.eskyland.app com.nice.niceplaza com.richi.breeze
        com.familymart.familymart com.skm.siapp com.etmgup.pxmart com.feds.official
        com.SimpleMartRetail.SimpleMart com.ecoworkinc.taimall.TaiMall com.ifgmall.app com.crm.syntrend.prod
        tw.com.dream-mall.DreamMall com.UDNDigitalDev.-01-MALL PonDing.SOGO com.hanshin.dualcare
        com.mitsui.app com.nineyi.shop.s041219 com.mitsukoshiisetanjapan com.twglobalmall.GlobalLife
        com.hongwell.ios com.everrichapp com.qsquare.qsquare com.fe.amart com.whatsmedia.ChungYoApp
        CL.Metrowalk.TW com.tsmall.tsmallapp com.costco.tw.app com.presco.shopmore
    """),
    AppIcon(R.drawable.ic_taxi, 0xFFFFB300, """
        tw.com.taiwantaxi.CallStation com.dena.automotive.taxibell ee.mtakso.client tw.com.yoxi.rider
        com.xiaojukeji.didi com.didi.global.passenger com.kakaomobility.kride com.kakao.taxi
        com.sleepnova.findtaxi com.hostar.mtaxi.173 com.gsm.customer com.hostar.mtaxi ee.taxify.driver
    """),
    AppIcon(R.drawable.ic_telecom, 0xFF039BE5, """
        com.cht.customerService cn.10086.app chttl.cosmos.meshwifi com.dianyintech.globepocket jp.trifa
        com.saily.ios com.nttbp.jw2 com.gigsky.gigsky com.taiwanmobile.TTNTapp net.fetnet.scapp
        com.kbro.Kbro-Portal com.tfm.TFM-Portal
    """),
    AppIcon(R.drawable.ic_ticket, 0xFFF4511E, """
        com.vieshow.vscinemas com.junlando.japan.travel.coupon com.fubon.BravesTickets
        edu.ntch.oa.plus.ticket com.kkbox.kktix tw.fujitsu.famiportapp jp.tokyodisneyresort.portalapp
        com.acer.KhamTickets com.udn.udn---- com.mna.tickets
    """),
    AppIcon(R.drawable.ic_train, 0xFF5C6BC0, """
        tw.gov.tra.twtraffic tw.com.thsrc.TExpress tw.com.thsrc.Enterprise tw.railisland.app
        com.tsumii.TrainSchedule tw.com.trtc.trtcAPP cn.12306.rails12306 com.bluejie.TaiwanRailway
        com.hanchao.subway jp.co.jorudan.NorikaeAnnai com.jihaseom.app jp.co.jreast.jreastapp
        com.Imagedrome.SubWaySeoul jp.co.navitime.Transfer com.xinlukou.metroman.tb tw.com.tmrt.app
        tw.com.npcgas.ev.member good.metro.taipei com.xinlukou.metroman.hk com.whynotai.TaipeiMetro
    """),
    AppIcon(R.drawable.ic_translate, 0xFF1E88E5, """
        com.redbridge.translate.ai com.translator.translate.lxl cloud.coefont.cir-ios
        solutions.wzp.translator com.applabs.tools.instant.translator com.topjoy.pprecord
        com.es.translator.ai.app jp.feat-ltd.ios.voicetra-plus com.ezkey.translator com.transgull.translator
        co.appnation.aivoicetranslator com.codeway.translatorapp com.heytranslator.app
        com.flu.id.trans.eas.lat com.claudwang.RealtimeSubtitles com.erudite.translator
        com.gotranslate.traveltranslate andriiliakh.InstTranslate-ios-free com.naver.papago.plus
        com.gpt.langpt com.study.thai com.hamastar.IndigenousDictionaryAPP com.triplens.ios
        com.inversemetric.artranslator youdaoPro com.immersivetranslate.Immersive-Translate
        com.bravolol.bravoLang.chineseDictionary com.apple.Translate
    """),
    AppIcon(R.drawable.ic_tv, 0xFFE53935, """
        com.phoenix.video com.newleaf.app.ios.vic com.netshort.abroad com.newreading.goodreels
        com.storymatrix.drama com.dramabuzz.app com.videoland.streaming com.lang.lang sg.bigo.live
        live.free.tv com.ftv.ftvnews tw.com.eracom com.ttv.accuvally com.pts.hakkatv
        tw.com.nexttv.nexttvnews2013 com.ptsplus.app com.storymatrix.lite com.disney.disneyplus
        com.shdj.testios net.hinet.hichannel com.iqiyi.i18n tw.friday.video.iphone
        video.player.music.stream.ios com.taiwanmobile.myVideo1 com.amazon.aiv.AIVApp com.hephai.hephocado
        com.catchplay.AsiaPlay com.tencent.qqlivei18n com.iptv.player.live.stream com.4g.tv com.shuangju.app
        tv.eltaott.app com.youku.YouKu com.ppptools.video com.favordrama.spark com.codejoy.drama.go.ios
        live.shorttv.ios com.tiger.hwduanju tw.com.gamer.anime com.kktv.ios.kktv com.starz.starzplay
    """),
    AppIcon(R.drawable.ic_videocam, 0xFFE53935, """
        com.pengantai.superliveplus com.avtech.dvr com.myspotcam.spotcam com.mitac.ios.mitubepro
        com.arlo.app com.reo.link com.security.BatteryCam com.hualai.WyzeCam
    """),
    AppIcon(R.drawable.ic_vpn, 0xFF5C6BC0, """
        net.pulsesecure.pulsesecure com.microsoft.scmx com.vpn.cat com.chtapp.callguard com.hako.network
        com.fobwifi.fobwifi mobi.mobilejump.freevpn com.appcobber.ovpnspider
    """),
    AppIcon(R.drawable.ic_wallet, 0xFF00897B, """
        com.edenred.tw.myedenredtaiwan tw.com.openpoint.member tw.com.easycard.easycardwallet
        com.ipass.ipassmoney com.fartrust.FTAPP014 com.amfc.BuddyLoan com.happyfan7.app tw.gov.moda.diw
        com.unipcsc.uniopen com.dingding.happygo2 tw.netprotections.aftee-app com.pxpayplus.app
        tw.com.esunbank.app.esunwallet com.jkos.JKOS tw.com.icash.i.icashpay tw.com.twmp.twhcewallet
        com.cht.HamiWallet jp.co.jreast.suica.app com.tmoney.tmpay com.vivarepublica.cash
        tw.com.yurich.bnplplus tw.com.chailease.company.app.MAPP-CCFAPP-CUST com.octopuscards.tourist
        com.hfc.pay4u tw.com.ecpay.app.gwpay com.fisc.eBill com.octopuscards.octopus tw.com.kgi.ecapp
        tw.com.pluspay.oneapp com.ctbcsec.customservices org.naffic.mbank tw.com.SCBreeze
        com.lottecard.Check.appstore com.shopback.ShopBack com.amfc.DirectorMatch com.hfc.carloan
        net.kortina.labs.Venmo com.kakaopay.payapp.store
    """),
    AppIcon(R.drawable.ic_watch, 0xFF78909C, "com.simple.specialwatch com.apple.Bridge"),
    AppIcon(R.drawable.ic_water, 0xFF039BE5, """
        tw.gov.water.twcmobile com.mahotech.mWater com.vitalii.water com.lawriecate.mizu
    """),
    AppIcon(R.drawable.ic_weather, 0xFF039BE5, """
        com.openpet.petweather tw.gov.cwb.service jp.or.jwa.tenkijp1 com.windytv.ios net.vtapps.Thermometer
        jp.co.rcsc.safetyTips.ios app.lighthud.ios com.getone.getweather com.weathernews.weather
        com.jrustonapps.My-Aurora-Forecast com.OutdoorTemperatureCheckerPro26spclpr.app
        com.moweather.weather tw.gov.epa.living com.room.digital.thermometer.weather.humidity
        com.newblue.weather com.the.theWeather com.stratusea.ios project-fi.WeatherApp
        com.thinkyes.app.ios.ncdr com.snowforecast.snowforecastapp com.minlsm.weather
        com.deeporbit.weatherandradar com.zengzhisui.tianhou com.grailr.CARROTweather
        com.avilessoftware.RainAlarm com.apalonapps.wlf tw.com.funcrowd.raingo com.kfpun.twaqi
        room.thermometer.indoor.ambient.temperature.home.checker.weather Bee.liveWeather.app
        com.modeleon.Northen-Lights-Alert com.happystudio.weatherguardx app.twradar.TWRadar
        com.tinacinc.auroraforecast com.joedev.TaiwanEEW com.exptech.dpip.dpip com.tgstartup.thermoweather
        com.airvisual.airvisual com.metservice.iphoneapp com.moji.MojiWeather co.windyapp.Windy
        com.medalheimur.faerd-og-vedur com.tsumii.weathercamera is.stokkur.zidane com.apalonapps.radarfree
        aurorahunt.app com.kny.tweew eu.moon.litt mo.gov.dsmg.weather com.chii.MyWeather me.tidesnear.free
        com.letovaltsev.AuroraAlerts com.yahoo.weather com.zorami.livewx ch.admin.meteoswiss
        com.smallpig.EmotionWeather com.antonchuiko.wthrd tw.gov.wra.fhy.wrawarnapp com.hotiki.app
        com.hayatomonma.rainfrog net.morethan.Hygro fi.kooditehdas.auroraalert.realtime com.solot.GlobalTide
        kv.zky no.nrk.yr com.action.weather com.ai.weatherly.app com.jeremybarbet.helloaurora
        tw.gov.cwb.tmsc.qpesums com.OutdoorTemperatureChecker25spc.app com.in-meteo.ventusky
        com.patzerllc.AuroraForecast mobi.byss.instaweatherfree com.bluestrike.app
        com.alice51849.LumiWeather fresh-ideas.DirtyBeijing com.monirapps.thermomete tw.weatherisle.app
        it.francescoevangelisti.dotWeather jp.co.poppop.Hokkaido com.sz.Instantweather
        com.walkingbad.aurorame com.knockdream.astronomy com.andyworks.weather com.boat8.app
        com.cugi.pwsMobile com.iisi.trfin com.badmonkey.weathercast24 com.volkan.homethermometer
        tw.com.cloudybay.fwm com.iOSDeveloperApp.WeatherTools com.medalheimur.aurora
        com.funkent.FishingPorts com.uavforecast be.sanderclaes.aurora com.walkingbad.snowforecast
        com.chirpyweather.app tw.gov.tfd.www com.apple.weather
    """),
    AppIcon(R.drawable.ic_work, 0xFF8D6E63, """
        com.beeasy.seller com.104.jobbank com.518App.Parttime tw.com.worky.labor.ios com.client945App
        com.microsoft.CompanyPortal com.flexii.flexii.tw com.storeasy.storeasyApp com.518App
        com.tencent.tencentmeeting com.104.pro com.mayohr.tube tw.addcn.Tasker com.scs.aidescscloud
        com.104.max com.viettel.ttcntt.viettelapp net.deali.Sinsangmarket tw.com.qware.adpad.igift
        tw.com.chailease.company.ios.DigitalPlatform com.jobfrog.app com.tencent.ww com.mayohr.hr
        tw.com.gogojob.app com.femascloud.femashr com.smmservice.spreadsheets com.pro360.app-pro
        com.huanuage.skytube com.greenpoint.plus com.fet.prepaid com.yuloncity.app com.cakeresume.app
        com.microsoft.msapps com.aweray.awesun.abroadcontrol com.osolve.part com.flaps.wcard
        com.myzenstar.haopaipan com.yes123.yes123jobs com.antnex.app.nexmemberapp com.workday.workdayapp
        tw.com.tradevan.troad com.104.vip com.smmservice.presentation com.larksuite.lark
        com.sks.wlsecurity2Plus com.conti.tw.tcp.prod cloud.aile.ailepronext com.microsoft.rdc.ios SCSHRGM
        com.laiwang.DingTalk tw.interview.interview-app com.hpbr.bosszhipin tw.com.worky.employer.ios
        com.pro360.app-consumer
    """)
)
