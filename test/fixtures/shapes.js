"use strict"
/* Small fixtures with invented names and ids. Structure copied key by key from the evidence named in `from`.
 * evidence: "capture" = a real response of this shape was read; "source" = modelled on a maintained client's parser;
 * "reported" = only described in an issue or PR. */
const run = (text, browseId, type) => browseId ? { text, navigationEndpoint: { browseEndpoint: { browseId, browseEndpointContextSupportedConfigs: { browseEndpointContextMusicConfig: { pageType: "MUSIC_PAGE_TYPE_" + type } } } } } : { text }
const dot = { text: " \u2022 " }
const watch = (videoId, t) => ({ watchEndpoint: { videoId, watchEndpointMusicSupportedConfigs: { watchEndpointMusicConfig: { musicVideoType: "MUSIC_VIDEO_TYPE_" + t } } } })
const flex = (...runs) => ({ musicResponsiveListItemFlexColumnRenderer: { text: runs.length ? { runs } : {} } })
const fixed = (t) => ({ musicResponsiveListItemFixedColumnRenderer: { text: { runs: [{ text: t }] } } })
const overlay = (ep) => ({ musicItemThumbnailOverlayRenderer: { content: { musicPlayButtonRenderer: ep ? { playNavigationEndpoint: ep } : {} } } })

const song = (videoId, setVideoId, title, artist, album, time) => ({ musicResponsiveListItemRenderer: {
  overlay: overlay(watch(videoId, "ATV")),
  flexColumns: [flex({ text: title, navigationEndpoint: watch(videoId, "ATV") }), flex(run(artist, "UC" + artist, "ARTIST")), flex(run(album, "MPREb_" + album, "ALBUM"))],
  fixedColumns: [fixed(time)],
  playlistItemData: { playlistSetVideoId: setVideoId, videoId, voteSortValue: 1700000000 } } })
const greyed = { musicResponsiveListItemRenderer: {
  overlay: overlay(null), flexColumns: [flex({ text: "Gone Song" }), flex({ text: "Plain Artist" }), flex({ text: "Plain Album" })], fixedColumns: [fixed("4:13")],
  playlistItemData: { playlistSetVideoId: "SETGREY", videoId: "greyvideo01", voteSortValue: 1486137368 },
  musicItemRendererDisplayPolicy: "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" } }

const tile = (id, title, count, editable) => ({ musicTwoRowItemRenderer: {
  title: { runs: [run(title, "VL" + id, "PLAYLIST")] }, subtitle: { runs: [run("Owner", "UCowner", "USER_CHANNEL"), dot, { text: count }] },
  navigationEndpoint: run("", "VL" + id, "PLAYLIST").navigationEndpoint,
  menu: { menuRenderer: { items: editable ? [{ menuNavigationItemRenderer: { text: { runs: [{ text: "Edit playlist" }] }, navigationEndpoint: { playlistEditorEndpoint: { playlistId: id } } } }] : [] } } } })
const newTile = { musicTwoRowItemRenderer: { title: { runs: [{ text: "New playlist" }] }, navigationEndpoint: { createPlaylistEndpoint: {} } } }
const old = (t) => [{ nextContinuationData: { continuation: t } }]
const contItem = (t) => ({ continuationItemRenderer: { trigger: "CONTINUATION_TRIGGER_ON_ITEM_SHOWN", continuationEndpoint: { continuationCommand: { token: t, request: "CONTINUATION_REQUEST_TYPE_BROWSE" } } } })
const contItemExec = (t) => ({ continuationItemRenderer: { continuationEndpoint: { commandExecutorCommand: { commands: [{ playlistVotingRefreshPopupCommand: {} }, { continuationCommand: { token: t, request: "CONTINUATION_REQUEST_TYPE_BROWSE" } }] } } } })

const playlistPage = ({ id, title, count, owned, items, next, suggestions }) => {
  const header = { musicResponsiveHeaderRenderer: { title: { runs: [{ text: title }] }, secondSubtitle: { runs: owned ? [{ text: count }, dot, { text: "5+ hours" }] : [{ text: "1.2M views" }, dot, { text: count }, dot, { text: "6 hours" }] } } }
  return { responseContext: { serviceTrackingParams: [{ service: "GFEEDBACK", params: [{ key: "logged_in", value: "1" }] }] },
    contents: { twoColumnBrowseResultsRenderer: {
      tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [owned ? { musicEditablePlaylistDetailHeaderRenderer: { header, editHeader: { musicPlaylistEditHeaderRenderer: { privacy: "PRIVATE", playlistId: id } }, playlistId: id } } : header] } } } }],
      secondaryContents: { sectionListRenderer: { contents: [{ musicPlaylistShelfRenderer: Object.assign({ playlistId: id, contents: items }, next ? { continuations: old(next) } : {}) }], ...(suggestions ? { continuations: old(suggestions) } : {}) } } } } }
}
const addEndpoint = (opt) => ({ playlistEditEndpoint: { playlistId: "PLown", actions: [{ action: "ACTION_ADD_VIDEO", addedVideoId: "aaaaaaaaaaa", dedupeOption: opt }] } })
const shelf = (contents) => ({ contents: { tabbedSearchResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ musicShelfRenderer: { title: { runs: [{ text: "Songs" }] }, contents } }] } } } }] } } })
const hit = (videoId, type, runs, extra = {}) => ({ musicResponsiveListItemRenderer: Object.assign({ overlay: overlay(watch(videoId, type)), flexColumns: [flex({ text: "Hit " + videoId, navigationEndpoint: watch(videoId, type) }), flex(...runs)] }, extra) })

module.exports = {
  build: { song, playlistPage, contItem, tile },
  library1: { evidence: "capture (grid, old token, 'New playlist' tile, ignored inline token); playlistEditorEndpoint from ytmusicapi tests/parsers/data.py", from: "omarchy-solfa library-playlists.json; ytmusicapi OWNED_PLAYLIST",
    data: { contents: { singleColumnBrowseResultsRenderer: { tabs: [{ tabRenderer: { content: { sectionListRenderer: { contents: [{ itemSectionRenderer: { contents: [{ gridRenderer: { items: [newTile, tile("LM", "Liked Music", "Auto playlist"), tile("PLown", "Road Trip", "1,245 tracks", true), tile("PLsaved", "Someone's Mix", "49 tracks"), contItem("ignored-inline-token")], continuations: old("lib-2") } }] } }] } } } }] } } } },
  library2: { evidence: "capture", from: "omarchy-solfa library-playlists-cont.json", data: { continuationContents: { gridContinuation: { items: [tile("PLown", "Road Trip", "1,245 tracks", true), tile("PLlast", "Quiet Evening", "7 tracks", true)] } } } },
  playlistOwned: { evidence: "capture", from: "ytmusicapi 2024_03_get_playlist.json + Metrolist unavailable-playlist.json (greyed row)",
    data: playlistPage({ id: "PLown", title: "Road Trip", count: "4 tracks", owned: true, items: [song("aaaaaaaaaaa", "SETA", "First Tune", "Artist One", "Album One", "3:05"), greyed], next: "old-2", suggestions: "SUGGESTIONS-DO-NOT-FOLLOW" }) },
  playlistOld2: { evidence: "capture (list shelf keys); wrapper from source", from: "ytmusicapi continuations.py", data: { continuationContents: { musicPlaylistShelfContinuation: { contents: [song("bbbbbbbbbbb", "SETB", "Second Tune", "Artist Two", "Album Two", "1:02:03")], continuations: old("old-3") } } } },
  playlistOld3: { evidence: "source", from: "ytmusicapi continuations.py", data: { continuationContents: { musicPlaylistShelfContinuation: { contents: [song("ccccccccccc", "SETC", "Third Tune", "Artist Three", "Album Three", "2:00")] } } } },
  playlistNew1: { evidence: "source", from: "ytmusicapi continuations.py get_continuation_token; Metrolist BrowseContinuationPager", data: playlistPage({ id: "PLnew", title: "Newer Shape", count: "3 songs", owned: false, items: [song("aaaaaaaaaaa", "SETA", "First Tune", "Artist One", "Album One", "3:05"), contItem("new-2")] }) },
  playlistNew2: { evidence: "capture (appendContinuationItemsAction); commandExecutor variant from source", from: "Metrolist playlist-header-visitor.json; ytmusicapi continuations.py", data: { onResponseReceivedActions: [{ appendContinuationItemsAction: { continuationItems: [song("bbbbbbbbbbb", "SETB", "Second Tune", "Artist Two", "Album Two", "2:22"), contItemExec("new-3")] } }] } },
  playlistNew3: { evidence: "source", from: "as above", data: { onResponseReceivedActions: [{ appendContinuationItemsAction: { continuationItems: [song("ccccccccccc", "SETC", "Third Tune", "Artist Three", "Album Three", "2:00")] } }] } },
  search: { evidence: "capture for the song row and the linked video row (the latter from an unfiltered search); unlinked-uploader row is modelled on source. No capture of a video-FILTERED answer was found", from: "omarchy-solfa search-songs.json, search-videos-first.json; ytmusicapi search parser",
    data: shelf([
      hit("sssssssssss", "ATV", [run("Artist One", "UCa1", "ARTIST"), { text: " & " }, run("Artist Two", "UCa2", "ARTIST"), dot, run("Album One", "MPREb_x", "ALBUM"), dot, { text: "5:38" }], { badges: [{ musicInlineBadgeRenderer: { icon: { iconType: "MUSIC_EXPLICIT_BADGE" } } }] }),
      hit("vvvvvvvvvvv", "OMV", [run("Artist One", "UCa1", "ARTIST"), dot, { text: "462M views" }, dot, { text: "3:13" }]),
      hit("uuuuuuuuuuu", "UGC", [{ text: "Video" }, dot, { text: "Unlinked Uploader" }, dot, { text: "12K views" }, dot, { text: "4:00" }])]) },
  editOk: { evidence: "capture", from: "omarchy-solfa playlist-edit-added.json; limusic duplicate_add_is_rejected", data: { status: "STATUS_SUCCEEDED", playlistEditResults: [{ playlistEditVideoAddedResultData: { videoId: "aaaaaaaaaaa", setVideoId: "SETA" } }] } },
  editDuplicateToast: { evidence: "capture", from: "omarchy-solfa playlist-edit-duplicate.json", data: { status: "STATUS_FAILED", actions: [{ addToToastAction: { item: { notificationActionRenderer: { responseText: { runs: [{ text: "localized" }] }, actionButton: { buttonRenderer: { command: addEndpoint("DEDUPE_OPTION_SKIP") } } } } } }] } },
  editDuplicateDialog: { evidence: "capture (trimmed, in ytm-rs test, Nov 2026)", from: "ytm-rs a_refused_add_offering_add_anyway_is_about_duplicates", data: { status: "STATUS_FAILED", actions: [{ confirmDialogEndpoint: { content: { confirmDialogRenderer: { cancelButton: { buttonRenderer: { command: addEndpoint("DEDUPE_OPTION_DROP_DUPLICATE") } }, confirmButton: { buttonRenderer: { command: addEndpoint("DEDUPE_OPTION_SKIP") } } } } } }] } },
  createOk: { evidence: "capture (trimmed, in limusic test)", from: "limusic create_playlist_id_parsed", data: { playlistId: "PLnew123", status: "STATUS_SUCCEEDED" } },
  createGated: { evidence: "reported", from: "ytmusicapi PR 963 (2026-07-25)", data: { actions: [{ showEngagementPanelEndpoint: { identifier: { tag: "PAfeature_enablement" } } }] } },
  accountMenu: { evidence: "capture (simpleText, Nov 2026); runs + channelHandle from source", from: "omarchy-solfa account-menu.json; ytmusicapi get_account_info", data: { actions: [{ openPopupAction: { popup: { multiPageMenuRenderer: { header: { activeAccountHeaderRenderer: { accountName: { simpleText: "Alex Example" }, email: { simpleText: "alex@example.com" } } } } } } }] } },
  accountMenuRuns: { evidence: "source", from: "ytmusicapi get_account_info", data: { actions: [{ openPopupAction: { popup: { multiPageMenuRenderer: { header: { activeAccountHeaderRenderer: { accountName: { runs: [{ text: "Alex Example" }] }, channelHandle: { runs: [{ text: "@alexexample" }] } } } } } } }] } },
}
