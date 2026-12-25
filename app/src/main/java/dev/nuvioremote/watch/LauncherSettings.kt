package dev.nuvioremote.watch

import org.json.JSONArray
import org.json.JSONObject

/**
 * Nuvio Launcher's settings on the phone, through its own Setup Sync: the copy of the setup it keeps for the Nuvio
 * account, which every TV signed in reads and combines with its own, setting by setting. The phone shows only the
 * plain choices listed here (never playlists, logins, VPN, favorites or anything with a PIN), and a save changes just
 * the settings that were edited; everything else in the copy goes back exactly as it came.
 *
 * The copy only holds what a TV has saved at least once, so a setting it lacks is shown with the launcher's default.
 * No Android dependencies (tested in LauncherSettingsTest).
 */
object LauncherSettings {
    val PACKAGES = listOf("com.nuvio.tv.launcher", "com.nuvio.tv.launcher.test")

    private const val LAUNCHER = "tv_setting_v1_launcher/"
    private const val STORE = "tv_setting_v1_datastore_"

    private class Def(val key: String, val group: String, val label: String, val type: String, val default: Any?, val options: List<Pair<Any, String>>?)

    private val defs: Map<String, Def> = buildList {
        /** One switch a line: `key default Label`, where the default is on, off, or ? (shown only once a TV has saved it). */
        fun switches(group: String, lines: String, prefix: String = "") = lines.trimIndent().lines().forEach { line ->
            val (key, on, label) = line.split(' ', limit = 3)
            add(Def(prefix + key, group, label, "b", when (on) { "on" -> true; "off" -> false; else -> null }, null))
        }
        fun number(group: String, key: String, label: String, default: Int, vararg options: Pair<Int, String>) = add(Def(key, group, label, "i", default, options.toList()))
        fun text(group: String, key: String, label: String, default: String, vararg options: Pair<String, String>) = add(Def(key, group, label, "str", default, options.toList()))
        fun hours(vararg n: Int) = n.map { it to if (it % 24 == 0 && it > 24) "${it / 24} days" else if (it == 1) "1 hour" else "$it hours" }.toTypedArray()
        fun minutes(vararg n: Int) = n.map { it to when { it == 0 -> "None"; it == 1 -> "1 minute"; it >= 60 -> if (it == 60) "1 hour" else "${it / 60} hours"; else -> "$it minutes" } }.toTypedArray()

        val home = "Home"
        val tiles = LAUNCHER + "launcher_app_tile_shape/"
        val shapes = arrayOf("circle" to "Circle", "rounded_square" to "Rounded square", "square" to "Square", "pill" to "Pill", "banner" to "Banner")
        text(home, tiles + "shape", "App Tiles on Home", "circle", *shapes)
        text(home, tiles + "menu_shape", "App Tiles on the Apps Page", "pill", *shapes)
        text(home, tiles + "row_size_v2", "App Tile Size", "balanced", "compact" to "Compact", "dense" to "Dense", "standard" to "Standard", "balanced" to "Balanced", "comfort" to "Comfort", "large" to "Large")
        text(home, tiles + "name_mode", "App Names", "focused", "focused" to "On the highlighted app", "always" to "Always", "off" to "Off")
        text(home, LAUNCHER + "launcher_apps_row_backdrop/mode", "Background Behind the Apps Row", "glow", "glow" to "Glow", "artwork" to "App artwork")
        text(home, LAUNCHER + "launcher_clock/mode", "Clock on Home", "AUTO", "AUTO" to "Same as the TV", "H12" to "12-hour", "H24" to "24-hour")
        text(home, LAUNCHER + "launcher_weather/units", "Weather", "auto", "auto" to "By location", "f" to "°F", "c" to "°C")
        number(home, LAUNCHER + "launcher_profile_idle/minutes", "Back to Who's Watching After", 15, 0 to "Off", *minutes(5, 10, 15, 30, 60, 120))
        switches(home, """
            launcher_apps_row/shown_on_home on Apps Row
            launcher_now_playing/card_on_home on Now Playing Card
            launcher_now_playing/playing_app_in_menu on Playing App in the Side Menu
            launcher_now_playing/playing_dots on Moving Dots on the Playing App
            launcher_home_sports/card_on_home on Sports Scores Card
        """, LAUNCHER)

        switches("Side Menu", """
            show_in_sidebar on Live TV
            sports_in_sidebar ? Sports
            on_demand_in_sidebar on On Demand
            recordings_in_sidebar on Recordings
            calendar_in_menu off Calendar
            side_menu_line on Line Beside the Menu
            side_menu_fit on Fit the Menu to the Screen
        """)

        val live = "Live TV"
        switches(live, """
            start_on_live_tv off Open Live TV When the App Starts
            simple_live_tv off Simple Live TV
            fullscreen_on_select off OK Opens Full Screen
            auto_play_last off Start the Last Channel in Full Screen
            resume_in_preview on Play the Last Channel in the Preview
            remember_group on Remember the Last Group
            reverse_zap off Reverse Channel Up / Down
            channel_surf off Channel Surfing (Browse Before Switching)
            overlay_mode on Overlay Mode
            overlay_keep_open off Keep Lists Open When Changing Channel
            overlay_show_details on Schedule and Details Beside the List
            recent_in_panel on Recent Channels in the Panel
            auto_reconnect on Reconnect by Itself
            auto_backup_channel on Switch to a Backup Channel
            match_resolution off Resolution Matching
            captions_by_default off Captions On by Default
            timeshift_enabled on Pause and Rewind Live TV
            rewind_always off Rewind Anytime
            catchup_cache on Faster Catch-Up Skipping
            catchup_prefer_hls on Prefer HLS for Catch-Up
            show_quality_badges on Quality Badges
            show_frame_rate on Frame Rate Badge
            show_playlist_in_info on Playlist Name in the Info Banner
            clock_background on Background Behind the On-Screen Clock
        """)
        number(live, "banner_seconds", "Info Banner Stays For", 5, 3 to "3 seconds", 5 to "5 seconds", 8 to "8 seconds", 10 to "10 seconds", 15 to "15 seconds")
        number(live, "timeshift_minutes", "Rewind Up To", 10, *minutes(10, 15, 30, 60, 120))
        number(live, "clock_opacity", "On-Screen Clock Strength", 70, 30 to "30%", 50 to "50%", 70 to "70%", 100 to "100%")

        val guide = "Guide"
        switches(guide, """
            show_channel_names on Channel Names
            two_line_channel_names off Two-Line Channel Names
            show_channel_numbers on Channel Numbers
            show_channel_logos on Channel Logos
            mark_playing_channel on Outline the Playing Channel
            sequential_numbers off Number Channels 1, 2, 3 in Each Group
            show_preview on Video Preview
            show_program_details on Show Details
            show_program_times off Show Times
            show_episode_numbers on Episode Numbers
            show_posters on Posters
            show_now_line on The "Now" Line
            compact_rows off Compact Rows
            small_header off Smaller Info Panel and Preview
            solid_highlight off Solid Highlight
            clock_24h ? 24-Hour Times
            browse_by_channel_name off Land on Channel Names (Like a Cable Box)
            show_favorites_group on Favorites Group
            show_recent_group on Recent Group
            show_all_group on All Channels Group
            show_group_counts on Channel Counts on Groups
            groups_on_hold_left off Hold Left for Groups
            group_playlist_headings on Group by Playlist
            group_duplicate_channels off Group Duplicate Channels
            hide_stray_entries on Hide Stray Entries
            clean_group_names off Clean Up Group Names
            show_import_progress on Show Update Progress
        """)
        number(guide, "playlist_refresh_hours", "Refresh Playlists Every", 24, *hours(3, 6, 12, 24, 48, 72, 168))
        number(guide, "epg_refresh_hours", "Refresh the Guide Every", 12, *hours(3, 6, 12, 24, 48, 72, 168))
        number(guide, "epg_past_hours", "Keep Past Listings For", 24, *hours(6, 12, 24, 48, 72, 168, 336))
        number(guide, "epg_future_days", "Load Listings Ahead", 3, *listOf(1, 2, 3, 5, 7, 10, 14).map { it to if (it == 1) "1 day" else "$it days" }.toTypedArray())

        switches("Search", """
            show_in_search on Live TV in Search
            search_preview on Preview Channels Behind Search
            guide_search_live on From the Guide: Live TV
            guide_search_catalog off From the Guide: Movies and Series
            guide_search_ondemand off From the Guide: On Demand
            vod_search_live off From On Demand: Live TV
            vod_search_catalog off From On Demand: Movies and Series
            vod_search_ondemand on From On Demand: On Demand
        """)
        switches("On Demand", """
            on_demand_enabled on On Demand
            on_demand_in_streams on Offer It in the Streams List
            on_demand_auto_play off Let Auto-Play Pick It
            on_demand_play_direct off Play Straight from My Provider
            on_demand_addon_posters on Use Posters from My Addons
            vod_merge_duplicates on Merge Duplicates
            vod_hide_non_english off Leave Out Other Languages
            clean_vod_group_names off Clean Up Category Names
        """)
        switches("Live TV Rows on Home", """
            home_row_above_cw off Above Continue Watching
            home_row_opens_guide off OK Opens the Guide
            home_row_show_next off Show What's Next
            home_row_compact off Compact Cards
            home_row_hide_placeholders on Hide Channels with No Listings
            home_row_playlist_names on Playlist Names
        """)
        switches("Calendar", """
            calendar_upcoming_row on Upcoming Row
            calendar_new_episode_cards on New Episode Cards
            calendar_sports on Sports
            calendar_hide_spoilers on Hide Spoilers
            calendar_hide_watched off Hide Watched
            calendar_skip_news_talk on Skip News and Talk Shows
        """)
        val rec = "Recordings"
        number(rec, "record_pre_minutes", "Start Early By", 2, *minutes(0, 1, 2, 5, 10, 15))
        number(rec, "record_post_minutes", "Keep Going After", 5, *minutes(0, 2, 5, 10, 15, 30))
        number(rec, "recording_keep_days", "Keep Recordings For", 0, 0 to "Forever", *listOf(3, 5, 7, 10, 14, 30).map { it to "$it days" }.toTypedArray())
        switches(rec, """
            show_commercial_skip off Skip Commercials Button
            auto_skip_commercials off Skip Commercials by Itself
        """)

        val tube = "YouTube"
        val yt = LAUNCHER + "youtube_settings/"
        number(tube, yt + "preferred_height", "Best Quality", 0, 0 to "Auto", 2160 to "4K", 1440 to "1440p", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p")
        number(tube, yt + "poster_columns", "Videos Across", 5, 3 to "3", 4 to "4", 5 to "5")
        switches(tube, """
            youtube_settings/autoplay_next on Play the Next Video
            youtube_settings/hide_shorts off Hide Shorts
            youtube_settings/hide_watched off Hide Watched
            youtube_settings/hide_upcoming on Hide Upcoming
            youtube_settings/sponsorblock_enabled on Skip Sponsors
            youtube_settings/sponsorblock_ask off Ask Before Skipping
            youtube_settings/sponsorblock_notice on Say When Something Is Skipped
            youtube_settings/dearrow_titles on Better Titles (DeArrow)
            youtube_settings/dearrow_thumbnails on Better Thumbnails (DeArrow)
            youtube_settings/auto_subtitles on Automatic Subtitles
            youtube_settings/video_previews on Video Previews
            youtube_settings/video_preview_sound on Sound on Previews
            youtube_settings/show_clock on Clock
            youtube_settings/remember_last_tab on Remember the Last Tab
            youtube_settings/continue_watching_home off Continue Watching on Home
            onetube_background/keep_playing off Keep Playing in the Background
        """, LAUNCHER)

        val music = "Music"
        val m = LAUNCHER + "nuvio_music_settings/"
        val quality = arrayOf("HIGH" to "High", "MEDIUM" to "Medium", "LOW" to "Low")
        text(music, m + "audio_quality", "Quality", "HIGH", *quality)
        text(music, m + "download_quality", "Download Quality", "HIGH", *quality)
        number(music, m + "fade_seconds", "Fade Between Songs", 0, 0 to "Off", 1 to "1 second", 2 to "2 seconds", 3 to "3 seconds", 4 to "4 seconds")
        switches(music, """
            nuvio_music_settings/autoplay on Autoplay
            nuvio_music_settings/skip_silence off Skip Silence
            nuvio_music_settings/keep_playing_while_browsing on Keep Playing While Browsing
            nuvio_music_settings/prefer_addon_sources on Prefer Addon Sources
            nuvio_music_settings/hide_explicit off Hide Explicit Songs
            nuvio_music_settings/wifi_only_downloads on Download on Wi-Fi Only
        """, LAUNCHER)

        // Nuvio's own switches: shown once a TV has saved them, since their defaults can change with Nuvio.
        fun nuvio(group: String, owner: String, lines: String) = switches(group, lines, "$STORE$owner.")
        nuvio("Player", "p1_player_settings", """
            auto_switch_internal_player_on_error ? Try the Other Player on an Error
            use_libass ? Styled Subtitles (libass)
            persist_audio_amplification ? Remember the Volume Boost
            remember_audio_delay_per_device ? Remember the Audio Delay
            exo_chapters_enabled ? Chapters
            chapter_title_enabled ? Chapter Titles
        """)
        nuvio("Player", "global_device_player", """
            transparent_letterbox ? See-Through Black Bars
            player_stats_hud_enabled ? Playback Stats
        """)
        nuvio("Torrents", "global_torrent", """
            p2p_enabled ? Torrent Streams (P2P)
            enable_upload ? Upload While Watching
            hide_torrent_stats ? Hide Torrent Stats
        """)
        nuvio("App", "global_profile_preferences", """
            remember_last_profile_enabled ? Remember the Last Profile
            confirm_exit_enabled ? Ask Before Closing
            startup_splash_enabled ? Startup Animation
        """)
        nuvio("App", "global_updates", """
            update_banner_enabled ? Update Banner
        """)
    }.associateBy { it.key }

    private val groups = defs.values.map { it.group }.distinct()

    /** The setting [key] is, and which profile's own copy: "…_p2" for Live TV, "launcher_apps_row_p2/…" for the launcher. */
    private fun find(key: String): Pair<Def, Int>? {
        defs[key]?.let { return it to 1 }
        if (key.startsWith(STORE)) {
            val m = Regex("""^tv_setting_v1_datastore_p(\d+)_(.+)$""").find(key) ?: return null
            return defs["${STORE}p1_${m.groupValues[2]}"]?.let { it to m.groupValues[1].toInt() }
        }
        val m = (if (key.startsWith(LAUNCHER)) Regex("""^(.+)_p(\d+)(/.+)$""") else Regex("""^(.+)_p(\d+)()$""")).find(key) ?: return null
        return defs[m.groupValues[1] + m.groupValues[3]]?.let { it to m.groupValues[2].toInt() }
    }

    /** A saved entry's value, when it's the kind [d] should be. */
    private fun valueOf(d: Def, entry: JSONObject?): Any? {
        if (entry == null || entry.optString("t") != d.type) return null
        return when (d.type) {
            "b" -> entry.opt("v") as? Boolean
            "i" -> (entry.opt("v") as? Number)?.toInt()
            else -> entry.opt("v") as? String
        }
    }

    private fun setting(key: String, d: Def, profile: Int, value: Any) = TvSettings.Setting(
        key, d.group + if (profile > 1) " (Profile $profile)" else "", d.label,
        if (d.options != null) TvSettings.Type.CHOICE else TvSettings.Type.BOOL, value,
        // A value from a newer launcher stays pickable instead of looking like nothing is chosen.
        d.options?.let { o -> if (o.any { it.first == value }) o else o + (value to TvSettings.words(value.toString())) }.orEmpty(),
    )

    /** What the phone shows for the saved copy [data]. */
    fun read(data: JSONObject): List<TvSettings.Setting> {
        val out = defs.values.mapNotNull { d ->
            // Something saved in a form this app doesn't know is left alone, not shown as its default.
            val v = if (data.has(d.key)) valueOf(d, data.optJSONObject(d.key)) else d.default
            v?.let { setting(d.key, d, 1, it) }
        }
        val others = data.keys().asSequence().filter { it !in defs }.mapNotNull { k ->
            val (d, profile) = find(k) ?: return@mapNotNull null
            valueOf(d, data.optJSONObject(k))?.let { Triple(profile, defs.values.indexOf(d), setting(k, d, profile, it)) }
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
        return out.sortedBy { groups.indexOf(it.group) } + others
    }

    /** Whether [value] is one the launcher takes for this setting. */
    fun allows(key: String, value: Any): Boolean {
        val (d, _) = find(key) ?: return false
        return if (d.options == null) value is Boolean else d.options.any { it.first == value }
    }

    /**
     * Puts [edits] into the saved copy, in place, touching nothing else. A setting whose saved form has changed since,
     * or a value the launcher doesn't take, is skipped. How many were set.
     */
    fun patch(data: JSONObject, edits: Map<String, Any>): Int = edits.count { (key, value) ->
        val (d, _) = find(key) ?: return@count false
        if (!allows(key, value) || (data.has(key) && valueOf(d, data.optJSONObject(key)) == null)) return@count false
        data.put(key, JSONObject().put("t", d.type).put("v", value))
        true
    }

    /** The copy holds a real setup: a TV has saved its playlists or settings there. */
    fun hasSetup(data: JSONObject): Boolean = data.keys().asSequence().any { k -> data.optJSONObject(k)?.let { it.opt("v") != null && it.opt("v") !is JSONArray } == true }

    /** Setup Sync moved to a new home in Nuvio Launcher 1.2.5: an older one never sees what's saved there. */
    fun tooOld(version: String): Boolean {
        val n = Regex("""^\D*(\d+)\.(\d+)(?:\.(\d+))?""").find(version)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: 0 } ?: return false
        return compareValuesBy(n, listOf(1, 2, 5), { it[0] }, { it[1] }, { it[2] }) < 0
    }

    fun versionCommand(pkg: String) = "dumpsys package $pkg | grep -m1 versionName"
    fun version(out: String): String = Regex("""versionName=(\S+)""").find(out)?.groupValues?.get(1).orEmpty()
}
