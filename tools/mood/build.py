#!/usr/bin/env python3
"""Turns the pages saved by fetch.py into the table the app reads (format: MoodTable.kt).
Usage: build.py CACHE_DIR [--report] [--only-wikidata]   (the last one leaves out known.tsv, to measure what each source adds)"""
import collections, csv, hashlib, pathlib, re, struct, sys, unicodedata

ASSETS = pathlib.Path(__file__).resolve().parents[2] / "android/app/src/main/assets/mood"
LANGUAGES = {l: c for c, ls in {
    "en": "English", "hi": "Hindi|Hindustani|Maithili|Rajasthani|Haryanvi", "ur": "Urdu|Sindhi|Pashto|Balochi", "pa": "Punjabi|Western Punjabi|Eastern Punjabi", "bn": "Bengali|Bangla|Assamese|Odia", "mr": "Marathi|Konkani",
    "gu": "Gujarati", "bho": "Bhojpuri", "ne": "Nepali", "si": "Sinhala", "ta": "Tamil", "te": "Telugu", "ml": "Malayalam", "kn": "Kannada|Tulu", "ko": "Korean", "ja": "Japanese",
    "zh": "Chinese|Mandarin|Standard Chinese|Standard Mandarin|Mandarin Chinese|Cantonese|Yue Chinese|Taiwanese Hokkien|Taiwanese Mandarin|Hokkien|written vernacular Chinese",
    "id": "Indonesian|Malay|Malaysian|Javanese|Sundanese", "tl": "Tagalog|Filipino|Cebuano", "vi": "Vietnamese", "th": "Thai", "es": "Spanish|Catalan|Basque|Galician", "pt": "Portuguese|Brazilian Portuguese", "fr": "French|Occitan|Haitian Creole",
    "it": "Italian|Neapolitan|Sicilian", "de": "German|Swiss German|Austrian German|Bavarian", "nl": "Dutch|Afrikaans|West Frisian|Flemish", "sv": "Swedish", "no": "Norwegian|Bokmål|Nynorsk", "da": "Danish|Faroese", "fi": "Finnish", "is": "Icelandic",
    "ru": "Russian|Belarusian|Kazakh", "uk": "Ukrainian", "pl": "Polish", "cs": "Czech|Slovak", "hu": "Hungarian", "ro": "Romanian", "yu": "Serbian|Croatian|Bosnian|Serbo-Croatian|Slovene|Slovenian|Macedonian|Albanian|Montenegrin",
    "bg": "Bulgarian", "el": "Greek|Modern Greek", "blt": "Estonian|Latvian|Lithuanian", "ar": "Arabic|Egyptian Arabic|Moroccan Arabic|Lebanese Arabic|Algerian Arabic|Tunisian Arabic|Modern Standard Arabic|Darija|Levantine Arabic|Berber|Kabyle", "tr": "Turkish|Azerbaijani",
    "fa": "Persian|Iranian Persian|Dari|Tajik", "he": "Hebrew|Yiddish", "ku": "Kurdish|Kurmanji|Central Kurdish", "ka": "Georgian|Armenian",
    "af": "Yoruba|Igbo|Nigerian Pidgin|Pidgin|Swahili|Zulu|Xhosa|Hausa|Wolof|Lingala|Amharic|Somali|Bambara|Akan|Twi|Shona|Kinyarwanda|Luganda|Sotho|Tswana|Oromo|Tigrinya|Ga|Ewe|Fula",
}.items() for l in ls.split("|")}
COUNTRIES = {n: c for c, ns in {  # the language most music from there is in; India is left out on purpose
    "en": "United States|United Kingdom|Canada|Australia|New Zealand|Ireland|Republic of Ireland|England|Scotland|Wales|Jamaica|Trinidad and Tobago|Barbados|United Kingdom of Great Britain and Ireland|Bermuda|The Bahamas|Guyana",
    "ur": "Pakistan", "bn": "Bangladesh", "ne": "Nepal", "si": "Sri Lanka", "ko": "South Korea|North Korea", "ja": "Japan|Empire of Japan", "zh": "People's Republic of China|China|Taiwan|Hong Kong|Macau|British Hong Kong|Republic of China", "id": "Indonesia|Malaysia|Brunei", "tl": "Philippines",
    "vi": "Vietnam|South Vietnam", "th": "Thailand", "es": "Spain|Mexico|Colombia|Argentina|Chile|Peru|Venezuela|Cuba|Dominican Republic|Puerto Rico|Ecuador|Uruguay|Bolivia|Paraguay|Panama|Guatemala|Honduras|Nicaragua|El Salvador|Costa Rica",
    "pt": "Brazil|Portugal", "fr": "France|Monaco|Haiti", "it": "Italy|Kingdom of Italy|San Marino", "de": "Germany|Austria|Switzerland|West Germany|German Reich|Nazi Germany|German Democratic Republic", "nl": "Netherlands|Kingdom of the Netherlands|Belgium",
    "sv": "Sweden", "no": "Norway", "da": "Denmark|Kingdom of Denmark|Faroe Islands", "fi": "Finland", "is": "Iceland", "ru": "Russia|Soviet Union|Belarus|Kazakhstan|Russian Empire", "uk": "Ukraine", "pl": "Poland|Polish People's Republic|Second Polish Republic",
    "cs": "Czech Republic|Czechia|Slovakia|Czechoslovakia", "hu": "Hungary", "ro": "Romania|Moldova", "yu": "Serbia|Croatia|Bosnia and Herzegovina|Slovenia|North Macedonia|Montenegro|Yugoslavia|Socialist Federal Republic of Yugoslavia|Albania|Kosovo", "bg": "Bulgaria",
    "el": "Greece|Cyprus", "blt": "Estonia|Latvia|Lithuania", "ar": "Egypt|Lebanon|Syria|Iraq|Saudi Arabia|Morocco|Algeria|Tunisia|Kuwait|United Arab Emirates|Jordan|Palestine|State of Palestine|Libya|Sudan|Yemen|Oman|Qatar|Bahrain", "tr": "Turkey|Türkiye|Azerbaijan|Ottoman Empire",
    "fa": "Iran|Afghanistan|Tajikistan|Pahlavi Iran", "he": "Israel", "ka": "Georgia|Armenia",
    "af": "Nigeria|Ghana|South Africa|Kenya|Tanzania|Uganda|Senegal|Mali|Ivory Coast|Côte d'Ivoire|Cameroon|Democratic Republic of the Congo|Republic of the Congo|Ethiopia|Zimbabwe|Rwanda|Benin|Guinea|Somalia|Zambia|Burkina Faso|Togo|Gabon|Niger|Eritrea|Malawi|Botswana|Namibia",
}.items() for n in ns.split("|")}
# Other genres an artist has say more than these, which are listed for almost everyone.
VAGUE = {"pop music": .7, "rock music": .7, "folk music": .7, "electronic music": .7, "experimental music": .5, "alternative": .7, "traditional": .7, "world music": .6, "singer-songwriter": .7, "music of India": .4, "contemporary": .3}

def name_key(name):
    """The same steps as MoodTable.nameKey in the app."""
    key = "".join(c for c in unicodedata.normalize("NFKD", name) if unicodedata.category(c) != "Mn")
    return "".join(c for c in key if unicodedata.category(c)[0] == "L" or unicodedata.category(c) == "Nd").lower() or name.strip()

def genre_key(name): return re.sub(r"\s+", " ", name.lower().replace("-", " ").replace("_", " ").strip())

def load_genres():
    """The same matching as MoodTable.genre in the app: style, energy, language."""
    rules, tongues, styles = {}, {}, []
    for line in (ASSETS / "genres.tsv").read_text().splitlines():
        if not line or line[0] == "#": continue
        style, energy, lang, words = line.split("\t")
        if style == "LANG": tongues.update((w, lang) for w in words.split("|")); continue
        if style not in styles: styles.append(style)
        for w in words.split("|"): rules.setdefault(genre_key(w), (style, int(energy) / 9, lang if lang != "-" else None))
    longest = max(len(k.split()) for k in rules)
    def match(name):
        words = genre_key(name).split(" ")
        def find(where):
            for n in range(min(len(words), longest), 0, -1):
                for start in range(len(words) - n, -1, -1):
                    hit = where.get(" ".join(words[start:start + n]))
                    if hit: return hit
        hit = find(rules)
        if hit and hit[2]: return hit
        lang = find(tongues)
        return (hit[0], hit[1], lang) if hit and lang else hit or ((None, 0, lang) if lang else None)
    return match, styles

def rows(cache, name):
    return csv.DictReader((cache / (name + ".csv")).open(newline="")) if (cache / (name + ".csv")).exists() else []

def pages(cache, name):
    for f in sorted(cache.glob(name + "-*.csv")): yield from csv.DictReader(f.open(newline=""))

def language(genre_langs, spoken, countries, indian_style):
    """Genres say it best (K-pop), then the languages of the artist's work, then the country."""
    codes = {p: [LANGUAGES[l] for l in ls if l in LANGUAGES] for p, ls in spoken.items()}
    home = [COUNTRIES[c] for c in countries if c in COUNTRIES]
    tongues = [c for p in ("P407", "P6886", "P103", "P1412") for c in codes.get(p, [])]
    if genre_langs: return collections.Counter(genre_langs).most_common(1)[0][0]
    if codes.get("P407"): return codes["P407"][0]
    if any(c in ("India", "British Raj", "Dominion of India") for c in countries) or indian_style:
        # Many Indian singers list several languages. Hindi is the usual one for them, except where a mother tongue or a single other language is given.
        others = [t for t in tongues if t not in ("en", "hi", "ur")]
        if "pa" in others and len(set(others)) == 1: return "pa"
        if others and "hi" not in tongues: return others[0]
        south = [t for t in codes.get("P103", []) if t in ("ta", "te", "ml", "kn")]
        if south: return south[0]
        return "hi"
    foreign = [t for t in tongues if t != "en"]
    if home:
        if home[0] in tongues or not tongues or home[0] == "en": return home[0]
        return foreign[0] if foreign else home[0]
    return foreign[0] if foreign and "en" not in tongues else "en" if tongues else None

def load_known():
    known = {}
    for line in (pathlib.Path(__file__).parent / "known.tsv").read_text().splitlines():
        if line.startswith("#"): continue
        style, second, energy, lang, who = line.split("\t")
        for name in who.split("|"): known.setdefault(name_key(name), ([s for s in (style, second) if s != "-"], int(energy) / 9, lang if lang != "-" else None))
    return known

def main():
    cache = pathlib.Path(sys.argv[1]); match, styles = load_genres()
    found = list(rows(cache, "labels")); label = {r["v"]: r["l"] for r in found}; count = {r["v"]: int(r["c"]) for r in found}
    parents = collections.defaultdict(list)
    for r in rows(cache, "parents"): parents[r["v"]].append(r["w"])
    genres = {r["v"] for r in pages(cache, "facts") if r["p"].endswith("/P136")}; rule = {}
    for v in genres:
        rule[v] = match(label.get(v, ""))
        if not rule[v]:  # a rare genre counts as the genre it belongs to
            for w in parents[v]: rule[v] = rule[v] or match(label.get(w, ""))
    if "--report" in sys.argv:
        lost = sorted((-count[v], label.get(v, "")) for v in rule if not rule[v])
        print("genre labels not understood:", sum(-c for c, _ in lost), "of", sum(count[v] for v in genres)); print(lost[:150])

    artists = {}
    for r in pages(cache, "artists"):
        a = artists.setdefault(r["i"], dict(ids=set(), names=set(), links=int(r["n"]), genres=[], spoken=collections.defaultdict(list), countries=[]))
        a["ids"].add(r["s"]); a["names"].update(x for x in (r["en"], r["mul"], r["as"]) if x)
    for r in pages(cache, "facts"):
        a = artists.get(r["i"]); l = label.get(r["v"]); p = r["p"].rsplit("/", 1)[1]
        if not a or not l: continue
        if p == "P136": a["genres"].append((l, rule[r["v"]]))
        elif p in ("P27", "P495", "P17"): a["countries"].append(l)
        else: a["spoken"][p].append(l)

    known = {} if "--only-wikidata" in sys.argv else load_known(); owner = {}
    for q, a in artists.items():
        for k in {name_key(x) for x in a["names"]}:
            if k in known and (k not in owner or a["links"] > artists[owner[k]]["links"]): owner[k] = q
    by_hand = {q: known[k] for k, q in owner.items()}
    langs = ["-"] + sorted(set(LANGUAGES.values())); names_of_styles = ["-"] + styles
    def pack(ranked, lang, energy):
        first, second = ([names_of_styles.index(x) for x in ranked[:2]] + [0, 0])[:2]
        return first << 19 | second << 14 | (langs.index(lang) if lang else 0) << 8 | round(energy * 15) << 4
    ids, names = {}, {}
    stats = collections.Counter()
    for q, a in sorted(artists.items()):
        votes, energy, genre_langs, total = collections.Counter(), 0, [], 0
        for l, hit in a["genres"]:
            if not hit: continue
            if hit[2]: genre_langs.append(hit[2])
            if not hit[0]: continue
            w = VAGUE.get(l, 1); votes[hit[0]] += w; energy += w * hit[1]; total += w
        ranked = [s for s, _ in sorted(votes.items(), key=lambda x: (-x[1], styles.index(x[0])))]
        lang = language(genre_langs, a["spoken"], a["countries"], "FILM" in votes)
        if q in by_hand: ranked, energy, lang = by_hand[q]; total = 1
        a["value"] = (ranked[:2], lang)
        if not ranked and not lang: stats["nothing known"] += 1; continue
        stats["style"] += bool(ranked); stats["language"] += bool(lang); stats["artists"] += 1
        value = pack(ranked, lang, energy / total if total else 0)
        for s in a["ids"]: ids[int.from_bytes(hashlib.md5(s.encode()).digest()[:5], "big")] = value
        for k in {name_key(x) for x in a["names"]}:
            if k: names.setdefault(k, []).append((a["links"], value))
    # A name shared by several artists is used only when one of them is clearly the famous one, or all agree.
    clear = {}
    for k, (ranked, energy, lang) in known.items(): names[k] = [(10 ** 6, pack(ranked, lang, energy))]
    for k, options in names.items():
        options.sort(reverse=True)
        if len(options) == 1 or options[0][0] >= 3 * max(1, options[1][0]) or len({v >> 8 for _, v in options}) == 1:
            clear[int.from_bytes(hashlib.md5(k.encode()).digest()[:5], "big")] = options[0][1]
        else: stats["ambiguous names left out"] += 1
    head = "\t".join(["cratehop-mood-1", ",".join(names_of_styles), ",".join(langs), str(len(ids)), str(len(clear))]) + "\n"
    body = b"".join(struct.pack(">Q", h << 24 | v) for table in (ids, clear) for h, v in sorted(table.items()))
    (ASSETS / "artists.bin").write_bytes(head.encode() + body)
    print(dict(stats), "ids", len(ids), "names", len(clear), "bytes", len(head) + len(body))
    if "--report" in sys.argv:
        top = sorted(artists.values(), key=lambda a: -a["links"])
        for n in (500, 2000, 10000) if top else (): print("top", n, "with a style:", sum(bool(a["value"][0]) for a in top[:n]) / n)
        print("famous without style:", [sorted(a["names"])[0] for a in top[:4000] if not a["value"][0] and a["names"]][:120])

if __name__ == "__main__": main()
