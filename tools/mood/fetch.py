#!/usr/bin/env python3
"""Downloads artist facts from Wikidata (CC0) into a cache folder outside the repo. One query at a time, small pages.
Usage: fetch.py CACHE_DIR"""
import pathlib, sys, time, urllib.error, urllib.parse, urllib.request

PAGES = ["01", "23", "45", "67"]  # first characters of the Spotify artist ids
ARTISTS = """SELECT ?i ?s ?n ?en ?mul ?as WHERE { ?i p:P1902 ?st . ?st ps:P1902 ?s . FILTER(SUBSTR(?s,1,1) IN ('%s','%s')) ?i wikibase:sitelinks ?n .
  OPTIONAL { ?st pq:P1810 ?as } OPTIONAL { ?i rdfs:label ?en FILTER(LANG(?en)='en') } OPTIONAL { ?i rdfs:label ?mul FILTER(LANG(?mul)='mul') } }"""
# genre; language of work, native, first, spoken; citizenship, country of origin, country
PROPERTIES = "wdt:P136 wdt:P407 wdt:P103 wdt:P6886 wdt:P1412 wdt:P27 wdt:P495 wdt:P17"
FACTS = "SELECT ?i ?p ?v WHERE { VALUES ?p { " + PROPERTIES + " } ?i wdt:P1902 ?s . FILTER(SUBSTR(?s,1,1) IN ('%s','%s')) ?i ?p ?v }"
LABELS = """SELECT ?v ?l ?c WHERE { { SELECT ?v (COUNT(*) AS ?c) WHERE { VALUES ?p { """ + PROPERTIES + """ } ?i wdt:P1902 ?s ; ?p ?v } GROUP BY ?v }
  OPTIONAL { ?v rdfs:label ?a FILTER(LANG(?a)='en') } OPTIONAL { ?v rdfs:label ?b FILTER(LANG(?b)='mul') } BIND(COALESCE(?a,?b) AS ?l) }"""
PARENTS = "SELECT DISTINCT ?v ?w WHERE { { SELECT DISTINCT ?v WHERE { ?i wdt:P1902 ?s ; wdt:P136 ?v } } ?v wdt:P279 ?w }"
PAUSE = 65  # Wikidata allowed about one query a minute when this was written

def ask(query, tries=40):
    for n in range(tries):
        try:
            req = urllib.request.Request("https://query.wikidata.org/sparql?" + urllib.parse.urlencode({"query": query}),
                                         headers={"User-Agent": "genre-table-builder/1.0", "Accept": "text/csv"})
            with urllib.request.urlopen(req, timeout=75) as r: text = r.read().decode()
            if "java.util.concurrent" in text or not text.endswith("\n"): raise TimeoutError("cut off")  # errors can arrive with status 200
            return text
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            wait = int((getattr(e, "headers", None) or {}).get("Retry-After") or 0) or min(900, 5 * 2 ** n)
            print(time.strftime("%H:%M"), "retry in", wait, "s:", e, e.read()[:300] if isinstance(e, urllib.error.HTTPError) else "", flush=True); time.sleep(wait)
    raise SystemExit("Wikidata does not answer; run again later, finished pages are kept")

def main():
    cache = pathlib.Path(sys.argv[1]); cache.mkdir(parents=True, exist_ok=True)
    jobs = [("labels", LABELS), ("parents", PARENTS)] + [(f"{name}-{p}", q % tuple(p)) for p in PAGES for name, q in (("artists", ARTISTS), ("facts", FACTS))]
    for name, query in jobs:
        out = cache / (name + ".csv")
        if out.exists(): continue
        text = ask(query); out.write_text(text)
        print(name, text.count("\n") - 1, flush=True); time.sleep(PAUSE)

if __name__ == "__main__": main()
