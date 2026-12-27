"""Trim the downloaded captures into small fixtures. Usage: python3 -I make-fixtures.py <src> <out>
Account names/ids of the people who published the captures are replaced with placeholders."""
import json, re, sys, pathlib
src, out = map(pathlib.Path, sys.argv[1:3])
load = lambda n: json.loads((src / n).read_text())
def save(name, evidence, source, body):
    (out / name).write_text(json.dumps({"_evidence": evidence, "_source": source, "body": body}, indent=1, ensure_ascii=False) + "\n")

# library with folder + liked songs + playlists: real
L = load("christosk92_WaveeMusic__playlists.json")
lib = L["data"]["me"]["libraryV3"]
pick, seen = [], {}
for it in lib["items"]:
    t = it["item"]["__typename"]; seen[t] = seen.get(t, 0) + 1
    if t != "PlaylistResponseWrapper" or seen[t] <= 3 or it.get("depth"): pick.append(it)
lib["items"] = pick; lib["totalCount"] = len(pick)
s = json.dumps(L)
s = s.replace("31unjfmo3oefvlz36ef3eb6kj5tq", "example-user")
L = json.loads(s)
for it in L["data"]["me"]["libraryV3"]["items"]:
    d = it["item"]["data"]; d.pop("attributes", None); d.pop("images", None); d.pop("image", None)
    o = (d.get("ownerV2") or {}).get("data")
    if o:
        o.pop("avatar", None)
        if o["username"] not in ("spotify", "example-user"): o.update(id="other-user", name="Other", uri="spotify:user:other-user", username="other-user")
        elif o["username"] == "example-user": o["name"] = "Example"
save("library-with-folder.json", "REAL (rows trimmed, totalCount edited to match, user ids replaced)", "christosk92/WaveeMusic playlists.json, 2026-06", L)

def slim(it):
    it = json.loads(json.dumps(it)); it.pop("itemV3", None); it.pop("addedBy", None)
    d = it["itemV2"].get("data") or {}
    for k in ("coverArt", "description", "gatedEntityRelations", "releaseDate", "associationsV3", "trackCollections", "previews", "visualIdentity", "associationsV2", "squareCoverImage"): d.pop(k, None)
    a = d.get("albumOfTrack")
    if a: a.pop("coverArt", None)
    return it

def page(name, evidence, source, f, n, limit, offset, total):
    D = load(f); c = D["data"]["playlistV2"]["content"]
    c["items"] = [slim(i) for i in c["items"][:n]]; c["totalCount"] = total; c["pagingInfo"] = {"limit": limit, "offset": offset}
    p = D["data"]["playlistV2"]
    D["data"]["playlistV2"] = {k: p[k] for k in ("__typename", "uri", "name", "description", "format", "revisionId", "content") if k in p}
    save(name, evidence, source, D)
page("playlist-page1.json", "REAL (first 5 of 200 rows, totals edited)", "arif-banai/MusicBot, captured 2026-12-03", "arif-banai_MusicBot__playlist-page1.json", 5, 5, 0, 8)
page("playlist-page2.json", "REAL (first 3 of 103 rows, totals edited)", "arif-banai/MusicBot, captured 2026-12-03", "arif-banai_MusicBot__playlist-page2.json", 3, 5, 5, 8)
page("playlist-odd-items.json", "REAL items spliced together by the source project: normal, COUNTRY_RESTRICTED, local file, restricted episode, episode, removed", "arif-banai/MusicBot, captured 2026-12-03", "arif-banai_MusicBot__playlist-with-local-and-unavailable.json", 8, 8, 0, 8)
page("playlist-v2-post.json", "REAL (first 3 of 25 rows, totals edited), POST pathfinder/v2", "TeamBitChord/BitChord-PC, captured 2026-10-16", "TeamBitChord_BitChord-PC__fetch-playlist.json", 3, 3, 0, 3)

K = load("arif-banai_MusicBot__liked-page.json")
for it in K["data"]["me"]["library"]["tracks"]["items"]:
    (it["track"]["data"].get("albumOfTrack") or {}).pop("coverArt", None)
save("liked-page.json", "INFERRED by the source project from the web player's own response mapper, not a capture. Field names agree with a live account test (Amingamerk/Lumen, 2026-11-26).", "arif-banai/MusicBot, 2026-12-03", K)

for n in ("persisted-query-not-found", "not-found", "generic", "unauthorized", "library-anonymous"):
    save(f"error-{n}.json", "REAL", "arif-banai/MusicBot, captured 2026-12-03", load(f"arif-banai_MusicBot__error-{n}.json"))

R = load("tal_spotify-playlist__rootlist.sample.json"); R.pop("_fixture", None)
i = R["contents"]["items"]; m = R["contents"]["metaItems"]
R["contents"]["items"], R["contents"]["metaItems"] = i[:12], m[:12]; R["length"] = 12
s = json.dumps(R).replace("koalemos", "example-user"); R = json.loads(s)
for x in R["contents"]["metaItems"]:
    x.pop("capabilities", None); x.get("attributes", {}).pop("formatAttributes", None)
save("rootlist.json", "REAL (first 12 of 307 rows, revisions already redacted by the source, user id replaced)", "tal/spotify-playlist, captured 2026-08-04", R)

save("track-metadata.json", "INFERRED values in a REAL shape (field names from redretep/spotifusion wire notes 2026-10-15 and Amingamerk/Lumen live test 2026-11-26)",
     "GET spclient metadata/4/track/{gid}", {"gid": "a734c1d4e4d84c4093c32d5bce9797a3", "name": "Example", "duration": 200000, "external_id": [{"type": "isrc", "id": "USXXX2600001"}]})

B = (src / "arif-banai_MusicBot__webplayer-bundle-sample.js").read_text().splitlines()
keep = [l for l in B if re.search(r'"(fetchPlaylist|fetchLibraryTracks|getAlbum)","query"', l)]
(out / "bundle-slices.txt").write_text("\n".join(["// REAL slices of web-player.fd85c204.js, captured 2026-12-03 by arif-banai/MusicBot; libraryV3 line below is SYNTHETIC in the same form",
  *keep, 'let zz=new aX.l("libraryV3","query","' + "ab" * 32 + '",null);']) + "\n")
