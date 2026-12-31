package dev.nuvioremote.watch

/**
 * Which launcher a TV box uses for Home, and the tune-up tweaks, as plain shell commands and parsers with no Android
 * dependencies (tested in HomeSetupTest). The commands match Notflix Launcher's own setup page (its DeviceCommands),
 * so a box set up from the phone ends up exactly as the launcher expects.
 */
object HomeSetup {
    const val PRIME = "com.nuvio.tv.prime"
    const val NOTFLIX = "com.nuvio.tv.notflixlauncher"

    /** Dave's launchers, which know this setup; the first one a box has is the one it's set up with. */
    val OWN = listOf(PRIME, NOTFLIX)

    const val GOOGLE_TV = "com.google.android.apps.tv.launcherx"
    const val ANDROID_TV = "com.google.android.tvlauncher"
    const val LEANBACK = "com.google.android.leanbacklauncher"

    /** Google TV's setup service. Left alone on purpose: turning it off took a box's Wi-Fi down (Notflix's notes). */
    const val GOOGLE_TV_SETUP = "com.google.android.tungsten.setupwraith"

    /** The launchers a box comes with. Removing these is what "the only launcher" means. */
    val STOCK = listOf(GOOGLE_TV, ANDROID_TV, LEANBACK)

    /** Notification access (the bell on Home) of a launcher in [OWN]; their class names are all com.nuvio.tv's. */
    fun listener(pkg: String) = "$pkg/com.nuvio.tv.core.notification.LauncherNotificationListenerService"

    private const val HOME_QUERY = "-a android.intent.action.MAIN -c android.intent.category.HOME"
    const val LIST_HOMES = "cmd package query-activities $HOME_QUERY"
    const val ROLE_HOLDER = "cmd role get-role-holders --user 0 android.app.role.HOME"
    const val RESOLVE_HOME = "cmd package resolve-activity $HOME_QUERY"

    /** Everything the Home card needs in one round trip, split by markers. */
    val STATUS = listOf(
        "echo @@homes", LIST_HOMES,
        "echo @@role", "$ROLE_HOLDER 2>/dev/null",
        "echo @@resolve", RESOLVE_HOME,
        "echo @@all", "pm list packages -u",
        "echo @@on", "pm list packages -e",
        "echo @@off", "pm list packages -d",
        "echo @@anim", "settings get global animator_duration_scale",
        "echo @@doze", "dumpsys deviceidle whitelist",
        "echo @@end",
    ).joinToString("; ")

    data class Launcher(val pkg: String, val activity: String) {
        val component get() = "$pkg/$activity"
        val label get() = labelFor(pkg)
        val stock get() = pkg in STOCK
    }

    /** A stock launcher's state on this box. */
    enum class StockState(val word: String) { ON("On"), OFF("Turned off"), REMOVED("Removed"), ABSENT("Not on this box") }

    data class Status(
        val launchers: List<Launcher>,
        val home: String?,
        val stock: Map<String, StockState>,
        val installed: Set<String>,
        val enabled: Set<String>,
        val animScale: Float?,
        val keptRunning: Set<String>,
    ) {
        /** The launcher in [OWN] this box uses: the one that is Home, else the first one it has. */
        val own: String? get() = OWN.firstOrNull { it == home } ?: OWN.firstOrNull { p -> p in enabled || launchers.any { it.pkg == p } }
        /** The stock launchers this box actually has (on, off or removed). */
        val stockPresent get() = stock.filterValues { it != StockState.ABSENT }
        val stockAllGone get() = stockPresent.isNotEmpty() && stockPresent.values.none { it == StockState.ON }
        val onlyOwn get() = own != null && home == own && (stockPresent.isEmpty() || stockAllGone)
    }

    // MARK: Parsing

    /** The sections of [STATUS]'s reply. */
    fun sections(out: String): Map<String, String> {
        val map = LinkedHashMap<String, StringBuilder>()
        var cur: StringBuilder? = null
        for (line in out.lines()) {
            val t = line.trim()
            if (t.startsWith("@@")) {
                cur = StringBuilder().also { map[t.removePrefix("@@")] = it }
            } else cur?.appendLine(line)
        }
        return map.mapValues { it.value.toString() }
    }

    fun parseStatus(out: String): Status {
        val s = sections(out)
        val launchers = parseHomes(s["homes"].orEmpty())
        val all = packages(s["all"].orEmpty())
        val on = packages(s["on"].orEmpty())
        val off = packages(s["off"].orEmpty())
        val home = roleHolder(s["role"].orEmpty()) ?: resolvedPackage(s["resolve"].orEmpty())
        val stock = STOCK.associateWith { stockState(it, all, on, off, launchers) }
        return Status(launchers, home, stock, all, on, s["anim"]?.trim()?.toFloatOrNull(), dozeWhitelist(s["doze"].orEmpty()))
    }

    /**
     * Launchers from `cmd package query-activities`: each `name=` line followed by its `packageName=` line, or a
     * `package/activity` line (the --brief form). Android's own fallback Home screens are left out.
     */
    fun parseHomes(out: String): List<Launcher> {
        val found = LinkedHashMap<String, Launcher>()
        var name: String? = null
        val comp = Regex("""^([A-Za-z][\w.]*)/([\w.$]+)$""")
        for (line in out.lines()) {
            val t = line.trim()
            when {
                t.startsWith("name=") -> name = t.removePrefix("name=").trim()
                t.startsWith("packageName=") -> {
                    val pkg = t.removePrefix("packageName=").trim()
                    val act = name
                    name = null
                    if (pkg.isNotEmpty() && !act.isNullOrEmpty()) add(found, pkg, act)
                }
                else -> comp.find(t)?.let { m -> add(found, m.groupValues[1], m.groupValues[2]) }
            }
        }
        return found.values.toList()
    }

    private fun add(into: MutableMap<String, Launcher>, pkg: String, act: String) {
        val full = if (act.startsWith(".")) pkg + act else act
        if (ignoredHome(pkg, full) || pkg in into) return
        into[pkg] = Launcher(pkg, full)
    }

    /** Android's "the box is still starting" screen and setup wizards answer Home too; they aren't launchers. */
    fun ignoredHome(pkg: String, activity: String): Boolean =
        activity.endsWith("FallbackHome") || pkg == GOOGLE_TV_SETUP || pkg == "com.android.tv.settings" ||
            pkg == "com.android.settings" || pkg.contains("setupwizard", true) || pkg.contains("provision", true)

    fun packages(out: String): Set<String> =
        out.lines().map { it.trim() }.filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toSet()

    /** The package `cmd role get-role-holders` names, or null for empty or error output. */
    fun roleHolder(out: String): String? =
        out.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("Error", true) && !it.startsWith("Exception", true) && !it.contains("Unknown", true) }
            ?.substringBefore(';')?.substringBefore(':')?.trim()?.takeIf { ' ' !in it && '.' in it }

    /** `packageName=` of `resolve-activity`'s answer. Android's chooser ("android" / ResolverActivity) means none is set. */
    fun resolvedPackage(out: String): String? =
        out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("packageName=") }
            ?.removePrefix("packageName=")?.trim()?.takeIf { it.isNotEmpty() && it != "android" }

    /** `-u` lists every package including ones removed for the user, `-e` the enabled ones, `-d` the disabled ones. */
    fun stockState(pkg: String, all: Set<String>, on: Set<String>, off: Set<String>, homes: List<Launcher>): StockState = when {
        pkg in on || homes.any { it.pkg == pkg } -> StockState.ON
        pkg in off -> StockState.OFF
        pkg in all -> StockState.REMOVED
        else -> StockState.ABSENT
    }

    /** Packages in `dumpsys deviceidle whitelist` ("user,com.x,10123" or "system-excidle,com.x,1000"). */
    fun dozeWhitelist(out: String): Set<String> =
        out.lines().mapNotNull { l -> l.split(',').getOrNull(1)?.trim()?.takeIf { it.contains('.') } }.toSet()

    // MARK: Commands

    /** One step of a run, shown with a tick or a cross. [critical] steps stop the run when they fail. */
    /**
     * One step of a run, shown with a tick or a cross. [critical] steps stop the run when they fail. A step with
     * [expect] passes only when its output names that package, and is retried for a few seconds first (Android hands
     * Home over a moment after it's asked). A failed [removesStock] step, or a failed check after one, makes the
     * screen put the stock launcher back.
     */
    data class Step(
        val label: String,
        val command: String,
        val critical: Boolean = false,
        val timeoutMs: Long = 30_000,
        val expect: String? = null,
        val removesStock: Boolean = false,
    )

    fun setHome(component: String) = "cmd package set-home-activity $component"

    /** Shell lines that leave [pkg] the Home app, by both routes Android has (the role is the one that sticks on 10+). */
    fun makeHomeCommand(l: Launcher) =
        "${setHome(l.component)}; cmd role add-role-holder --user 0 android.app.role.HOME ${l.pkg} 0 2>/dev/null; true"

    /** The same "keep running" Notflix's setup page uses: active bucket, both background app-ops, Doze exemption. */
    fun keepRunning(pkg: String) = listOf(
        "am set-standby-bucket $pkg active",
        "cmd appops set $pkg RUN_IN_BACKGROUND allow",
        "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
        "dumpsys deviceidle whitelist +$pkg",
    ).joinToString("; ")

    fun undoKeepRunning(pkg: String) = listOf(
        "am set-standby-bucket $pkg working_set",
        "cmd appops set $pkg RUN_IN_BACKGROUND default",
        "cmd appops set $pkg RUN_ANY_IN_BACKGROUND default",
        "dumpsys deviceidle whitelist -$pkg",
    ).joinToString("; ")

    /** Ahead-of-time compile from the app's own profile. About halves a cold start on a slow box; an update undoes it. */
    fun compile(pkg: String) = "cmd package compile -m speed-profile -f $pkg"

    /** Every stock launcher off: `disable-user`, plus `uninstall --user 0` when [remove] (a Chromecast re-enables a disabled one at reboot). */
    fun removeStockCommand(pkgs: Collection<String>, remove: Boolean) = pkgs.joinToString("; ") { p ->
        if (remove) "pm disable-user --user 0 $p; pm uninstall -k --user 0 $p" else "pm disable-user --user 0 $p"
    }

    /** Brings every stock launcher back (removed or disabled), and Google TV's setup service with it. Harmless if already on. */
    val restoreStock: String = (STOCK.map { "cmd package install-existing --user 0 $it" } +
        STOCK.map { "pm enable $it" } + "pm enable $GOOGLE_TV_SETUP").joinToString("; ") { "$it >/dev/null 2>&1" } + "; true"

    /**
     * The full takeover. Google TV won't hand Home to another app while its own launcher is on, so asking isn't enough
     * there. Before the stock launcher goes, the box must list [own] as a Home app ([canBeHome]), so Android always
     * has it to fall back on. After, Home must open it; if it doesn't, the screen brings the stock launcher back.
     */
    fun takeoverSteps(own: Launcher, stockOnBox: Collection<String>, remove: Boolean): List<Step> = buildList {
        add(Step("Ask Android to make ${own.label} Home", makeHomeCommand(own)))
        add(Step("Let ${own.label} re-apply its Home settings by itself after updates", "pm grant ${own.pkg} android.permission.WRITE_SECURE_SETTINGS"))
        add(Step("Notifications for the bell on Home", "cmd notification allow_listener ${listener(own.pkg)}"))
        add(Step("Keep ${own.label} running in the background", keepRunning(own.pkg)))
        addAll(homeSwap(own, own.label, stockOnBox, remove))
        add(Step("Compile ${own.label} so it starts faster (a minute or two)", compile(own.pkg), timeoutMs = 300_000))
        add(Step("Go Home", "input keyevent KEYCODE_HOME"))
    }

    /** For a launcher other than [OWN]: Home, and the stock launcher off if asked. */
    fun switchSteps(l: Launcher, stockOnBox: Collection<String>, removeStock: Boolean, remove: Boolean): List<Step> = buildList {
        if (removeStock && !l.stock && stockOnBox.isNotEmpty()) {
            add(Step("Ask Android to make ${l.label} Home", makeHomeCommand(l)))
            addAll(homeSwap(l, l.label, stockOnBox, remove))
        } else {
            add(Step("Make ${l.label} the Home app", makeHomeCommand(l), critical = true))
            add(Step("Check Home opens ${l.label}", VERIFY_HOME, critical = true, expect = l.pkg, timeoutMs = 8_000))
        }
        add(Step("Go Home", "input keyevent KEYCODE_HOME"))
    }

    /** Stock launcher out, [l] in, checked. Without stock launchers on the box it's just the check. */
    private fun homeSwap(l: Launcher, name: String, stockOnBox: Collection<String>, remove: Boolean) = buildList {
        if (stockOnBox.isNotEmpty()) {
            add(Step("Check the box lists $name as a Home app", canBeHome, critical = true, expect = l.pkg))
            add(Step(if (remove) "Remove the TV's own launcher" else "Turn off the TV's own launcher", removeStockCommand(stockOnBox, remove), critical = true, removesStock = true))
            add(Step("Make $name the Home app", makeHomeCommand(l)))
        }
        add(Step("Check Home opens $name", VERIFY_HOME, critical = true, expect = l.pkg, timeoutMs = 8_000))
    }

    /** The Home apps the box has, as package/activity lines; [l]'s package must be among them. */
    val canBeHome = "cmd package query-activities --brief $HOME_QUERY"

    /** Whether [canBeHome]'s output lists [pkg]. */
    fun listsHome(out: String, pkg: String) = parseHomes(out).any { it.pkg == pkg }

    /** The first step of putting the box back: stock launchers on. The screen then makes the first one it finds Home. */
    val restoreStep = Step("Bring back the TV's own launcher", restoreStock, critical = true)

    /** Prints the Home holder; the run checks it names the launcher just set. */
    val VERIFY_HOME = "$ROLE_HOLDER 2>/dev/null; echo @@resolve; $RESOLVE_HOME"

    /** Whether [VERIFY_HOME]'s output names [pkg]. */
    fun verifies(out: String, pkg: String): Boolean {
        val role = roleHolder(out.substringBefore("@@resolve"))
        val resolved = resolvedPackage(out.substringAfter("@@resolve", ""))
        return role == pkg || (role == null && resolved == pkg) || resolved == pkg
    }

    /** Whether a step's reply means it failed. `pm` prints "Failure"/"Error", `cmd` prints "Exception"/"Unknown command". */
    fun failed(out: String): Boolean {
        val o = out.trim()
        return o.startsWith("Error", true) || o.contains("Failure [") || o.contains("Exception:") || o.contains("Security exception", true) ||
            o.contains("Unknown command", true)
    }

    // MARK: Tune-up

    enum class Anim(val label: String, val scale: String) { NORMAL("Normal", "1.0"), FAST("Fast", "0.5"), OFF("Off", "0") }

    fun anim(scale: Float?): Anim? = when (scale) {
        null -> null
        0f -> Anim.OFF
        1f -> Anim.NORMAL
        else -> if (scale < 1f) Anim.FAST else Anim.NORMAL
    }

    fun animCommand(a: Anim) = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
        .joinToString("; ") { "settings put global $it ${a.scale}" }

    /** A background extra that can be switched off and back on. Only the ones the box has (and has on) are shown. */
    data class Extra(val pkg: String, val label: String, val note: String, val suggested: Boolean)

    /**
     * Google's background extras that FLauncher-style setups turn off. Kept to ones that don't break anything you'd
     * miss: casting (mediashell), the remote service, Play Store, Play Services and voice search are never listed.
     */
    val EXTRAS = listOf(
        Extra("com.google.android.tvrecommendations", "TV recommendations", "Feeds the stock launcher's suggestion rows. Nothing else uses it.", true),
        Extra("com.google.android.play.games", "Play Games", "Background sign-in and sync for Google's games hub.", true),
        Extra("com.google.android.videos", "Google TV / Play Movies app", "The store app. Your purchases stay on your account.", true),
        Extra("com.google.android.music", "Play Music", "Retired by Google; still runs on older boxes.", true),
        Extra("com.google.android.feedback", "Google Feedback", "Sends crash reports to Google.", true),
        Extra("com.android.printspooler", "Print service", "Printing from a TV box.", true),
        Extra("com.google.android.tv.bugreportsender", "Bug report sender", "Uploads bug reports to Google.", true),
        Extra("com.google.android.apps.tv.dreamx", "Google TV ambient mode", "Google TV's photo screensaver. Turn off if you'd rather the screen just sleeps.", false),
        Extra("com.google.android.backdrop", "Backdrop screensaver", "Android TV's photo screensaver.", false),
        Extra("com.google.android.youtube.tvmusic", "YouTube Music", "Only if you never use it.", false),
        Extra("com.google.android.youtube.tvkids", "YouTube Kids", "Only if nobody uses it.", false),
    )

    fun disableExtras(pkgs: Collection<String>) = pkgs.joinToString("; ") { "pm disable-user --user 0 $it" }
    fun enableExtras(pkgs: Collection<String>) = pkgs.joinToString("; ") { "pm enable $it >/dev/null 2>&1" } + "; true"

    /** Apps worth compiling ahead of time, when the box has them. */
    val COMPILE = OWN + listOf("com.nuvio.tv", "com.nuvio.tv.legacy", "com.brouken.player", "is.xyz.mpv", "org.videolan.vlc")

    /** Closes background apps and frees cached files. Nothing to undo. */
    const val FREE_MEMORY = "am kill-all; pm trim-caches 999G; true"

    /** Android's own idle-time compile of every app, run now. Several minutes on a slow box. */
    const val COMPILE_ALL = "cmd package bg-dexopt-job"

    fun labelFor(pkg: String): String = when (pkg) {
        PRIME -> "Nuvio Prime"
        NOTFLIX -> "Notflix Launcher"
        "com.nuvio.tv.launcher" -> "Nuvio Launcher"
        GOOGLE_TV -> "Google TV Home"
        ANDROID_TV -> "Android TV Home"
        LEANBACK -> "Leanback Launcher"
        "com.spocky.projengmenu" -> "Projectivy Launcher"
        "me.efesser.flauncher", "com.geert.flauncher" -> "FLauncher"
        "com.nvidia.shield.ask" -> "SHIELD Home"
        "com.wolf.firelauncher" -> "Wolf Launcher"
        "com.nuvio.tv" -> "Nuvio"
        else -> {
            val parts = pkg.split('.').filter { it !in setOf("com", "org", "net", "tv", "android", "app", "google", "apps", "me", "dev") }
            (parts.lastOrNull() ?: pkg).replaceFirstChar { it.uppercase() }
        }
    }
}
