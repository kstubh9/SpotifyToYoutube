#!/usr/bin/env python3
"""Downloads artist facts from Wikidata (CC0) into a cache folder outside the repo. One query at a time, small pages.
Usage: fetch.py CACHE_DIR"""
import pathlib, sys, time, urllib.error, urllib.parse, urllib.request

QUERIES = {  # %s = first characters of the Spotify artist id
    "artist": "SELECT ?i ?s ?n ?en ?mul ?as WHERE { ?i p:P1902 ?st . ?st ps:P1902 ?s . FILTER(STRSTARTS(?s,'%s')) ?i wikibase:sitelinks ?n . "
              "OPTIONAL { ?st pq:P1810 ?as } OPTIONAL { ?i rdfs:label ?en FILTER(LANG(?en)='en') } OPTIONAL { ?i rdfs:label ?mul FILTER(LANG(?mul)='mul') } }",
    "genre": "SELECT ?i ?v WHERE { ?i wdt:P1902 ?s . FILTER(STRSTARTS(?s,'%s')) ?i wdt:P136 ?v }",
    "lang": "SELECT ?i ?v ?p WHERE { VALUES ?p { wdt:P1412 wdt:P407 wdt:P103 wdt:P6886 } ?i wdt:P1902 ?s . FILTER(STRSTARTS(?s,'%s')) ?i ?p ?v }",
    "country": "SELECT ?i ?v WHERE { ?i wdt:P1902 ?s . FILTER(STRSTARTS(?s,'%s')) ?i wdt:P27|wdt:P495|wdt:P17 ?v }",
}
PAUSE = 65  # Wikidata allowed about one query a minute when this was written
LABELS = "SELECT ?v ?l (COUNT(*) AS ?c) WHERE { ?i wdt:P1902 ?s ; %s ?v . OPTIONAL { ?v rdfs:label ?a FILTER(LANG(?a)='en') } OPTIONAL { ?v rdfs:label ?b FILTER(LANG(?b)='mul') } BIND(COALESCE(?a,?b) AS ?l) } GROUP BY ?v ?l"
PARENTS = "SELECT DISTINCT ?v ?w WHERE { { SELECT DISTINCT ?v WHERE { ?i wdt:P1902 ?s ; wdt:P136 ?v } } ?v wdt:P279 ?w }"

def ask(query, tries=7):
    for n in range(tries):
        try:
            req = urllib.request.Request("https://query.wikidata.org/sparql?" + urllib.parse.urlencode({"query": query}),
                                         headers={"User-Agent": "genre-table-builder/1.0", "Accept": "text/csv"})
            with urllib.request.urlopen(req, timeout=75) as r: text = r.read().decode()
            if "java.util.concurrent" in text or not text.endswith("\n"): raise TimeoutError("cut off")  # errors can arrive with status 200
            return text
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            wait = int((getattr(e, "headers", None) or {}).get("Retry-After") or 0) or 5 * 2 ** n
            print("  retry in", wait, "s:", e, flush=True); time.sleep(wait)
    raise SystemExit("Wikidata does not answer; run again later, finished pages are kept")

def main():
    cache = pathlib.Path(sys.argv[1]); cache.mkdir(parents=True, exist_ok=True)
    jobs = [(f"{name}-{a}", q, a) for name, q in QUERIES.items() for a in "01234567"]
    jobs += [("labels-" + n, LABELS % p, None) for n, p in [("genre", "wdt:P136"), ("lang", "wdt:P1412|wdt:P407|wdt:P103|wdt:P6886"), ("country", "wdt:P27|wdt:P495|wdt:P17")]]
    jobs += [("parents-genre", PARENTS, None)]
    for name, query, prefix in jobs:
        out = cache / (name + ".csv")
        if out.exists(): continue
        text = ask(query % prefix if prefix else query); out.write_text(text)
        print(name, text.count("\n") - 1, flush=True); time.sleep(PAUSE)

if __name__ == "__main__": main()
