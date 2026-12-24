package dev.nuvioremote.watch

/**
 * The rest of the leagues ESPN has a scoreboard for, past the main ones in [Sports.LEAGUES]: id, name, short name,
 * sport, what else a channel or guide calls it, and E for one event with many entrants (a race, a tournament).
 */
internal object Leagues {
    val more: List<Sports.League> by lazy {
        TABLE.trim().lines().map { line ->
            val f = line.trim().split('|')
            Sports.League(f[0], f[1], f[2], f[3], listOf(f[1]) + f[4].split(',').filter { it.isNotBlank() }, event = f[5] == "E")
        }
    }

    private const val TABLE = """
soccer/eng.3|League One|L1|Soccer|EFL|
soccer/eng.4|League Two|L2|Soccer|EFL|
soccer/sco.1|Scottish Premiership|SPFL|Soccer|SPFL|
soccer/eng.w.1|Women's Super League|WSL|Soccer|WSL|
soccer/uefa.europa.conf|Conference League|UECL|Soccer|UECL|
soccer/uefa.euro|European Championship|EURO|Soccer|UEFA Euro|
soccer/uefa.nations|Nations League|UNL|Soccer||
soccer/fifa.worldq.uefa|World Cup Qualifying (Europe)|WCQ|Soccer|World Cup Qualifier,World Cup Qualifying|
soccer/uefa.euroq|Euro Qualifying|EURO Q|Soccer|Euro Qualifier,European Qualifier|
soccer/fifa.friendly|International Friendlies|FRIENDLY|Soccer|International Friendly|
soccer/fifa.worldq.concacaf|World Cup Qualifying (CONCACAF)|WCQ|Soccer|World Cup Qualifier,World Cup Qualifying|
soccer/concacaf.nations.league|CONCACAF Nations League|CNL|Soccer|Nations League|
soccer/concacaf.gold|Gold Cup|GOLD CUP|Soccer||
soccer/conmebol.america|Copa América|COPA|Soccer|Copa America|
rugby/180659|Six Nations|6N|Rugby|6 Nations|
rugby/289234|Rugby Test Matches|TESTS|Rugby|Summer Tour,Rugby Union,Test Match,Lions Tour|
rugby/244293|The Rugby Championship|TRC|Rugby|Rugby Championship|
rugby/164205|Rugby World Cup|RWC|Rugby||
rugby/17567|Nations Championship|NATIONS|Rugby|Autumn Nations,Autumn Internationals|
rugby/289237|Women's Rugby World Cup|WRWC|Rugby||
rugby/267979|Premiership Rugby|PREM|Rugby|Gallagher Prem,Gallagher Premiership|
rugby/270557|United Rugby Championship|URC|Rugby|URC|
rugby/271937|Champions Cup|EPCR|Rugby|Investec Champions Cup|
rugby/272073|Challenge Cup|CHALL|Rugby|EPCR Challenge Cup|
rugby/270559|Top 14|TOP 14|Rugby||
rugby/242041|Super Rugby Pacific|SUPER|Rugby|Super Rugby|
rugby/270563|NPC (New Zealand)|NPC|Rugby|NPC,Bunnings NPC,Mitre 10 Cup|
rugby/270555|Currie Cup|CURRIE|Rugby||
rugby/289262|Major League Rugby|MLR|Rugby|MLR|
rugby-league/3|NRL|NRL|Rugby|National Rugby League,NRL Premiership|
cricket/8048|Indian Premier League|IPL|Cricket|IPL|
cricket/8044|Big Bash League|BBL|Cricket|Big Bash,BBL,KFC BBL|
cricket/21275|SA20|SA20|Cricket|Betway SA20|
cricket/21266|Major League Cricket|MLC|Cricket|MLC|
australian-football/afl|AFL|AFL|Aussie rules|Aussie Rules|
soccer/eng.5|National League|NL|Soccer|Vanarama National League|
soccer/eng.trophy|EFL Trophy|EFL TR|Soccer|Vertu Trophy|
soccer/eng.w.fa|Women's FA Cup|WFA|Soccer||
soccer/eng.w.league_cup|Women's League Cup|WLC|Soccer|Subway Cup|
soccer/sco.2|Scottish Championship|SCO 2|Soccer||
soccer/sco.tennents|Scottish Cup|SCO CUP|Soccer||
soccer/sco.cis|Scottish League Cup|SCO LC|Soccer|Premier Sports Cup|
soccer/uefa.wchampions|Women's Champions League|UWCL|Soccer|UWCL|
soccer/esp.2|LaLiga 2|LALIGA2|Soccer|LaLiga Hypermotion,Segunda|
soccer/ita.2|Serie B|SERIE B|Soccer||
soccer/ger.2|2. Bundesliga|BUNDES2|Soccer|Bundesliga 2|
soccer/fra.2|Ligue 2|LIGUE 2|Soccer||
soccer/ned.1|Eredivisie|ERE|Soccer||
soccer/por.1|Primeira Liga|POR|Soccer|Liga Portugal|
soccer/bel.1|Belgian Pro League|BEL|Soccer|Pro League,Jupiler Pro League|
soccer/tur.1|Süper Lig|TUR|Soccer|Super Lig|
soccer/gre.1|Greek Super League|GRE|Soccer||
soccer/aut.1|Austrian Bundesliga|AUT|Soccer||
soccer/den.1|Danish Superliga|DEN|Soccer|Superliga|
soccer/swe.1|Allsvenskan|SWE|Soccer||
soccer/nor.1|Eliteserien|NOR|Soccer||
soccer/rus.1|Russian Premier League|RUS|Soccer||
soccer/ksa.1|Saudi Pro League|SPL|Soccer|Roshn Saudi League|
soccer/esp.copa_del_rey|Copa del Rey|CDR|Soccer||
soccer/ger.dfb_pokal|DFB-Pokal|POKAL|Soccer|DFB Pokal,German Cup|
soccer/ita.coppa_italia|Coppa Italia|COPPA|Soccer||
soccer/fra.coupe_de_france|Coupe de France|CDF|Soccer||
soccer/ned.cup|KNVB Cup|KNVB|Soccer|KNVB Beker|
soccer/por.taca.portugal|Taça de Portugal|TACA|Soccer|Taca de Portugal|
soccer/uefa.super_cup|UEFA Super Cup|SUPER C|Soccer|Super Cup|
soccer/eng.charity|Community Shield|SHIELD|Soccer||
soccer/fifa.cwc|Club World Cup|CWC|Soccer||
soccer/bra.1|Brasileirão|BRA|Soccer|Brasileirao,Serie A Brazil|
soccer/arg.1|Liga Profesional (Argentina)|ARG|Soccer|Liga Profesional,Argentine|
soccer/col.1|Colombian Primera A|COL|Soccer|Primera A,Liga BetPlay|
soccer/chi.1|Chilean Primera|CHI|Soccer||
soccer/conmebol.libertadores|Copa Libertadores|LIBERT|Soccer|Libertadores|
soccer/conmebol.sudamericana|Copa Sudamericana|SUDAM|Soccer|Sudamericana|
soccer/usa.usl.1|USL Championship|USL|Soccer|USL|
soccer/usa.usl.l1|USL League One|USL1|Soccer||
soccer/usa.w.usl.1|USL Super League|USLS|Soccer||
soccer/usa.open|U.S. Open Cup|USOC|Soccer|US Open Cup|
soccer/concacaf.champions|CONCACAF Champions Cup|CCC|Soccer|Champions Cup,Concacaf Champions|
soccer/concacaf.leagues.cup|Leagues Cup|LGS CUP|Soccer||
soccer/mex.w.1|Liga MX Femenil|MX FEM|Soccer||
soccer/jpn.1|J1 League|J1|Soccer|J.League|
soccer/chn.1|Chinese Super League|CSL|Soccer||
soccer/ind.1|Indian Super League|ISL|Soccer|ISL|
soccer/aus.1|A-League Men|ALM|Soccer|A-League|
soccer/aus.w.1|A-League Women|ALW|Soccer||
soccer/afc.champions|AFC Champions League Elite|ACL|Soccer|AFC Champions League|
soccer/caf.champions|CAF Champions League|CAF CL|Soccer||
soccer/rsa.1|South African Premiership|PSL|Soccer|Betway Premiership|
soccer/fifa.wwc|Women's World Cup|WWC|Soccer||
soccer/uefa.weuro|Women's Euro|WEURO|Soccer|Women's European Championship|
soccer/uefa.w.nations|Women's Nations League|WUNL|Soccer||
soccer/fifa.friendly.w|Women's International Friendlies|W FRIEND|Soccer|Women's International,Women's Friendly|
soccer/concacaf.womens.championship|CONCACAF W Championship|W CHAMP|Soccer|Concacaf W Championship,CONCACAF Women's Championship|
soccer/bra.camp.paulista|Campeonato Paulista|PAULISTA|Soccer|Paulista,Paulistão|
soccer/bra.camp.carioca|Campeonato Carioca|CARIOCA|Soccer|Carioca,Cariocão|
soccer/bra.camp.mineiro|Campeonato Mineiro|MINEIRO|Soccer|Mineiro|
soccer/bra.camp.gaucho|Campeonato Gaúcho|GAUCHO|Soccer|Gaúcho,Gauchão|
soccer/fifa.worldq.conmebol|World Cup Qualifying (South America)|WCQ SA|Soccer|World Cup Qualifier,World Cup Qualifying|
soccer/fifa.worldq.afc|World Cup Qualifying (Asia)|WCQ AS|Soccer|World Cup Qualifier,World Cup Qualifying|
soccer/fifa.worldq.caf|World Cup Qualifying (Africa)|WCQ AF|Soccer|World Cup Qualifier,World Cup Qualifying|
soccer/fifa.worldq.ofc|World Cup Qualifying (Oceania)|WCQ OC|Soccer|World Cup Qualifier,World Cup Qualifying|
soccer/caf.nations|Africa Cup of Nations|AFCON|Soccer|AFCON|
soccer/caf.nations_qual|AFCON Qualifying|AFCON Q|Soccer|AFCON Qualifier,Africa Cup of Nations Qualifier,Africa Cup of Nations Qualifying|
soccer/afc.asian.cup|AFC Asian Cup|ASIAN|Soccer|Asian Cup|
soccer/fifa.olympics|Olympic Football|OLY|Soccer|Olympics Football|
soccer/club.friendly|Club Friendlies|FRIENDLY|Soccer|Club Friendly,Pre-Season Friendly,Friendly|
soccer/eng.fa_qual|FA Cup Qualifying|FA Q|Soccer||
soccer/sco.challenge|Scottish Challenge Cup|SCO CC|Soccer|SPFL Trust Trophy|
soccer/ned.2|Eerste Divisie|NED 2|Soccer|Keuken Kampioen Divisie|
soccer/esp.w.1|Liga F|LIGA F|Soccer||
soccer/fra.w.1|Première Ligue (Women)|FRA W|Soccer|Première Ligue,Arkema Première Ligue|
soccer/ned.w.1|Vrouwen Eredivisie|NED W|Soccer||
soccer/esp.copa_de_la_reina|Copa de la Reina|REINA|Soccer||
soccer/uefa.w.europa|Women's Europa Cup|UWEC|Soccer||
soccer/can.w.nsl|Northern Super League|NSL|Soccer||
soccer/bra.2|Brasileirão Série B|BRA 2|Soccer|Serie B Brazil|
soccer/bra.copa_do_brazil|Copa do Brasil|CDB|Soccer||
soccer/arg.2|Primera Nacional (Argentina)|ARG 2|Soccer|Primera Nacional,Nacional B|
soccer/arg.3|Primera B (Argentina)|ARG 3|Soccer|Primera B Metropolitana|
soccer/arg.copa|Copa Argentina|COPA ARG|Soccer||
soccer/col.copa|Copa Colombia|COPA COL|Soccer||
soccer/chi.copa_chi|Copa Chile|COPA CHI|Soccer||
soccer/per.1|Liga 1 (Peru)|PER|Soccer|Liga 1 Peru,Liga1|
soccer/par.1|Paraguayan Primera|PAR|Soccer|Primera División Paraguay|
soccer/par.1.supercopa|Supercopa Paraguay|SUPERCOPA|Soccer||
soccer/uru.1|Liga AUF (Uruguay)|URU|Soccer|Liga AUF,Uruguayan Primera|
soccer/ecu.1|LigaPro (Ecuador)|ECU|Soccer|LigaPro,Liga Pro Ecuador|
soccer/bol.1|Bolivian Primera|BOL|Soccer|Liga Profesional Boliviana|
soccer/ven.1|Venezuelan Primera|VEN|Soccer|Liga FUTVE|
soccer/mex.2|Liga de Expansión MX|MX 2|Soccer|Liga de Expansión|
soccer/gua.1|Liga Nacional (Guatemala)|GUA|Soccer|Liga Nacional Guatemala|
soccer/hon.1|Liga Nacional (Honduras)|HON|Soccer|Liga Nacional Honduras|
soccer/crc.1|Primera División (Costa Rica)|CRC|Soccer|Liga Promérica,Costa Rica Primera|
soccer/slv.1|Primera División (El Salvador)|SLV|Soccer|Primera División El Salvador|
soccer/concacaf.central.american.cup|Concacaf Central American Cup|CAC|Soccer|Central American Cup,Copa Centroamericana|
soccer/ksa.kings.cup|King's Cup (Saudi)|KINGS|Soccer|King's Cup|
soccer/ind.2|I-League|I-LEAGUE|Soccer||
soccer/afc.cup|AFC Champions League Two|ACL2|Soccer|ACL Two|
soccer/caf.confed|CAF Confederation Cup|CAF CC|Soccer|Confederation Cup|
soccer/fifa.world.u17|U-17 World Cup|U17 WC|Soccer|Under-17 World Cup|
soccer/fifa.wworld.u17|Women's U-17 World Cup|WU17|Soccer||
soccer/uefa.euro_u21_qual|U-21 Euro Qualifying|U21 Q|Soccer|Under-21,U21 Euro|
soccer/fifa.wworldq.uefa|Women's World Cup Qualifying (Europe)|WWCQ|Soccer|Women's World Cup Qualifier|
soccer/usa.ncaa.m.1|Men's College Soccer|NCAAS|Soccer|College Soccer,NCAA Soccer|
soccer/usa.ncaa.w.1|Women's College Soccer|NCAAWS|Soccer|NCAA Women's Soccer|
basketball/nba-development|NBA G League|G LEAGUE|Basketball|G League|
basketball/nbl|NBL (Australia)|NBL|Basketball|NBL|
hockey/mens-college-hockey|Men's College Hockey|NCAAH|Hockey|College Hockey,NCAA Hockey|
football/cfl|CFL|CFL|Football|Grey Cup|
football/ufl|UFL|UFL|Football||
baseball/college-baseball|College Baseball|NCAAB|Baseball|NCAA Baseball|
volleyball/womens-college-volleyball|Women's College Volleyball|NCAAV|Volleyball|College Volleyball,NCAA Volleyball|
lacrosse/pll|Premier Lacrosse League|PLL|Lacrosse|Premier Lacrosse,PLL|
lacrosse/nll|National Lacrosse League|NLL|Lacrosse|NLL|
hockey/womens-college-hockey|Women's College Hockey|NCAAWH|Hockey|NCAA Women's Hockey|
baseball/college-softball|College Softball|NCAASB|Baseball|NCAA Softball,Softball|
volleyball/mens-college-volleyball|Men's College Volleyball|NCAAMV|Volleyball|NCAA Men's Volleyball|
lacrosse/mens-college-lacrosse|Men's College Lacrosse|NCAAL|Lacrosse|College Lacrosse,NCAA Lacrosse|
lacrosse/womens-college-lacrosse|Women's College Lacrosse|NCAAWL|Lacrosse|NCAA Women's Lacrosse|
hockey/olympics-mens-ice-hockey|Olympic Hockey|OLY|Hockey|Olympics Ice Hockey,Men's Ice Hockey|
hockey/olympics-womens-ice-hockey|Olympic Women's Hockey|OLY W|Hockey|Women's Olympic Hockey,Women's Ice Hockey|
baseball/world-baseball-classic|World Baseball Classic|WBC|Baseball|WBC|
baseball/dominican-winter-league|Dominican Winter League|LIDOM|Baseball|LIDOM,Liga Dominicana|
baseball/puerto-rican-winter-league|Puerto Rican Winter League|LBPRC|Baseball|LBPRC,Puerto Rico Winter League|
baseball/venezuelan-winter-league|Venezuelan Winter League|LVBP|Baseball|LVBP|
baseball/mexican-winter-league|Mexican Pacific League|LMP|Baseball|LMP,Liga Mexicana del Pacífico|
baseball/caribbean-series|Caribbean Series|SERIE C|Baseball|Serie del Caribe|
field-hockey/womens-college-field-hockey|College Field Hockey|NCAAFH|Other|Field Hockey|
golf/ntw|Korn Ferry Tour|KFT|Golf||E
baseball/llb|Little League World Series|LLWS|Baseball|Little League|
mma/pfl|PFL|PFL|Fighting|Professional Fighters League|E
racing/nascar-secondary|NASCAR O'Reilly Series|NXS|Racing|O'Reilly Auto Parts Series,Xfinity Series|E
racing/nascar-truck|NASCAR Truck Series|TRUCKS|Racing|Truck Series|E
golf/liv|LIV Golf|LIV|Golf||E
golf/champions-tour|PGA Tour Champions|CHAMPS|Golf||E
racing/nascar-premier|NASCAR Cup|NASCAR|Racing|NASCAR|E
racing/irl|IndyCar|INDY|Racing||E
golf/pga|PGA Tour|PGA|Golf|Golf|E
golf/eur|DP World Tour|DPWT|Golf|Golf|E
golf/lpga|LPGA Tour|LPGA|Golf|LPGA,Golf|E
tennis/atp|ATP Tour|ATP|Tennis|ATP,Tennis|E
tennis/wta|WTA Tour|WTA|Tennis|WTA,Tennis|E
"""
}
