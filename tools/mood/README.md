# Mood table

Makes `android/app/src/main/assets/mood/artists.bin`: artist to genre family, language and energy. The app searches it on the phone and sends nothing.

Sources
- `known.tsv`: about 4,900 well-known artists, written by hand from general knowledge.
- `fetch.py`: artist facts from [Wikidata](https://www.wikidata.org), licence [CC0](https://creativecommons.org/publicdomain/zero/1.0/), through query.wikidata.org:
  Spotify artist id (P1902), genre (P136), languages (P407, P103, P6886, P1412), countries (P27, P495, P17) and number of Wikipedia pages as fame.
- `genres.tsv` (in the assets folder): genre words to family, energy and language. Also used by the app for genres from an Exportify file.
- `songs.tsv` (in the assets folder): about 6,300 titles that are calmer or livelier than their artist usually is, by hand from general knowledge.
  Used only when no energy was supplied. Some entries will be wrong: they were written from memory and not checked against another source.

**State of the committed table:** Wikidata refused nearly every request while it was made ("1 req / min ... during active wdqs outage"), so only names and ids
starting with 0 arrived, and no genres. The table holds `known.tsv`, plus Spotify ids for the few hundred of those artists whose id starts with 0. Others are found by name.

To complete it, with the cache outside the repo (10 queries; it waits as long as Wikidata asks, and finished pages are kept):

    python3 tools/mood/fetch.py ~/mood-cache
    python3 tools/mood/build.py ~/mood-cache --report

The Wikidata genre step has never run on real answers. Check the report and the numbers from `MoodSorterTest` before committing a new table.
