"""Generate autotag parity fixtures from music-sync's lyrics.py (the reference implementation).

    python3 autotag/tools/gen_parity.py ../music-sync /tmp/parity.json
    gzip -9c /tmp/parity.json > autotag/src/test/resources/parity.json.gz
"""
import json
import random
import sys

sys.path.insert(0, sys.argv[1])
import lyrics as L  # noqa: E402

rnd = random.Random(20261027)

BASE_TITLES = [
    "Bohemian Rhapsody", "Hey Jude", "Love", "Love Story", "Run", "Runaway", "Angie", "Angie Baby",
    "Ночная смена", "Огни над рекой", "Кукла колдуна", "Мой Шоколадный", "Ода", "Nochnaya smena",
    "ハルジオン", "風の歌", "봄날", "보고 싶다", "Café del Mar", "Halo", "Wonderwall", "One More Time",
    "Intro", "Outro", "Interlude", "Don't Stop Me Now", "Dont Stop Me Now", "Mr. Brightside", "Mr Brightside",
    "(I Can't Get No) Satisfaction", "Satisfaction", "Smells Like Teen Spirit", "Ελλάδα", "Straße", "Strasse",
    "Song", "Track", "Jam", "Hallelujah", "Uprising", "99 Luftballons", "Señorita", "Déjà Vu", "Deja Vu",
    "Ain't No Mountain High Enough", "Highway to Hell", "Numb", "Hurt", "Hey Dude", "Live Forever",
    "Sped Up", "Untitled", "Main Theme", "Hello", "Hello Goodbye", "Нас не догонят", "Зима", "Спокойная ночь",
    "Lose Yourself", "Rock & Roll", "Rock and Roll", "Ünïcödé Tëst", "Ⅷ", "½ Life", "Fügen", "Ærø", "Łódź",
    "İstanbul", "Ïnfïnïty", "Ｆｕｌｌｗｉｄｔｈ", "Ølstykke", "Œuvre", "Đorđe", "Saint-Saëns", "Tiësto",
]
TITLE_DECOR = [
    "{}", "{} (Live)", "{} (Live at Wembley)", "{} - Remastered 2011", "{} (Official Video)",
    "{} [Official Music Video]", "{} (feat. Someone)", "{} feat. Someone", "{} (Remix)", "{} - RMX",
    "{} (Karaoke Version)", "{} (Instrumental)", "{} (Acoustic)", "{} (Radio Edit)", "01 - {}", "01. {}",
    "Artist - {}", "{} (Reprise)", "{} (Sped Up)", "{} - Live", "{} (Demo)", "{} 【MV】", "{} （Live）",
    "{} - Single Version", "{} | Official Audio", "{} (ремикс)", "{} - минус", "{} (伴奏)", "{} 2009",
    "{} (Slowed + Reverb)", "{} [8D Audio]", "  {}  ", "{} (with Someone)", "{} (prod. by X)", "{} - Mono",
    "{} (A Cappella)", "{} (Nightcore)", "{} (Orchestral Version)", "{} (Bonus Track)", "{} - The Remix",
]
ARTISTS = [
    "Queen", "The Beatles", "The Rolling Stones", "Зима", "Zima", "Зима (Zima)", "YOASOBI", "BTS",
    "José González", "Jose Gonzalez", "Beyoncé", "Beyonce", "Taylor Swift", "Kanye West", "Oasis",
    "Daft Punk", "Adele", "Artist A feat. Rapper B", "Artist A", "Artist B", "Artist X", "Artist Y", "Muse",
    "Leonard Cohen", "Jeff Buckley", "AC/DC", "AC DC", "AC", "Ke$ha", "Kesha", "P!nk", "Pink", "Pink Lantern",
    "DJ Tiësto", "Tiesto", "Florence + the Machine", "Florence and The Machine", "Simon & Garfunkel",
    "Paul Simon", "Cash, Johnny", "Johnny Cash", "Earth, Wind & Fire", "Tyler, The Creator", "The Kooks",
    "The Hooks", "Eve", "Steve Wonder", "Malcolm X", "Artist A x Artist B", "Unknown Artist", "Various Artists",
    "", "Мой Шоколадный", "Moy Shokoladnyy", "Сплин", "Splin", "Би-2", "Bi-2", "Земфира", "Zemfira", "Nena",
    "Shakira", "Ed Sheeran & Justin Bieber", "Lady Gaga, Bradley Cooper", "Linkin Park", "Rammstein",
    "Ελληνικά", "宇多田ヒカル", "Utada Hikaru", "아이유", "IU", "Artist A & Someone Else", "Artist (feat. Someone)",
    "Artist", "Another", "Band", "Genius English Translations", "Сектор Газа", "ДДТ", "DDT", "Ленинград",
    "Leningrad", "t.A.T.u.", "Тату", "Alla Pugacheva", "Алла Пугачёва", "Ёлка", "Yolka", "Ölwerk",
    "Sigur Rós", "Sigur Ros", "Mötley Crüe", "Motley Crue", "Björk", "Bjork", "Ludacris vs. Usher",
    "A; B", "A / B", "Massive Attack + Tricky", "Jay-Z ft. Alicia Keys", "Jay-Z", "Мумий Тролль и Земфира",
    "Мумий Тролль", "郭富城、黎明", "黎明", "[unknown]", "<Unknown>", "VA", "Неизвестен", "未知", "Smith, Will",
]


def mutate(s):
    if not s:
        return s
    ops = [
        lambda x: x.lower(), lambda x: x.upper(), lambda x: x.replace(" ", ""),
        lambda x: x.replace("'", ""), lambda x: x + "!", lambda x: "The " + x,
        lambda x: x[:-1] if len(x) > 3 else x,
        lambda x: x[:len(x) // 2] + x[len(x) // 2 + 1:] if len(x) > 4 else x,
        lambda x: x.replace("a", "o", 1), lambda x: x.replace(" ", "  "),
        lambda x: x.replace("e", "é"), lambda x: x.replace("o", "0"),
    ]
    return rnd.choice(ops)(s)


titles = []
for t in BASE_TITLES:
    for d in TITLE_DECOR:
        titles.append(d.format(t))
titles = sorted(set(titles))
rnd.shuffle(titles)
titles_small = titles[:900]
artists = ARTISTS + [mutate(a) for a in ARTISTS] + [mutate(mutate(a)) for a in ARTISTS]

out = {}
strings = sorted(set(titles_small[:500] + artists))
out["strings"] = [{"s": s, "fold": L.fold(s), "compact": L.compact(s), "unknown": L.is_unknown_artist(s)}
                  for s in strings]
out["titles"] = []
for t in titles_small:
    core, desc = L.split_title(t)
    out["titles"].append({"t": t, "core": core, "desc": desc, "search": L.search_title(t),
                          "markers": sorted(L.version_markers(t))})

pairs = []
for _ in range(2500):
    pairs.append((rnd.choice(titles_small), rnd.choice(titles_small)))
for t in BASE_TITLES:
    for _ in range(6):
        pairs.append((t, mutate(rnd.choice(TITLE_DECOR).format(t))))
out["title_pairs"] = [{"a": a, "b": b, "sim": L.similarity(a, b), "tsim": L.title_similarity(a, b)}
                      for a, b in pairs]

apairs = [(a, b) for a in ARTISTS for b in ARTISTS if rnd.random() < 0.12]
for a in ARTISTS:
    for _ in range(4):
        apairs.append((a, mutate(a)))
out["artist_pairs"] = [{"a": a, "b": b, "sim": L.similarity(a, b), "asim": L.artist_similarity(a, b)}
                       for a, b in apairs]
out["artists"] = []
for a in artists:
    full, parts = L._artist_parts(a)
    out["artists"].append({"a": a, "full": full, "parts": parts, "aliases": L._artist_aliases(a),
                           "natural": L.natural_order_name(a)})

queries = []
for _ in range(400):
    arts = [rnd.choice(artists) for _ in range(rnd.randint(0, 2))] + ([None] if rnd.random() < 0.1 else [])
    ts = [rnd.choice(titles_small) for _ in range(rnd.randint(1, 2))]
    if rnd.random() < 0.2:
        ts.insert(0, "%s - %s" % (rnd.choice(ARTISTS), rnd.choice(BASE_TITLES)))
    album = rnd.choice(["", "", "Greatest Hits", "A Night at the Opera", "Ночная смена", " LP "])
    dur = rnd.choice([None, 0, 215.0, 284.5, 60.0, 610.25])
    q = L.make_query(arts, ts, album, dur)
    queries.append({"artists": arts, "titles": ts, "album": album, "duration": dur,
                    "q_artists": q.artists, "q_titles": q.titles, "q_album": q.album, "q_duration": q.duration,
                    "pairs": [list(p) for p in q.pairs]})
out["queries"] = queries


def lrc(lines, step=10.0, start=12.0, fmt="[%02d:%05.2f]"):
    return "\n".join(fmt % (int((start + i * step) // 60), (start + i * step) % 60) + t for i, t in enumerate(lines))


EN = ["I walk alone tonight", "Under city lights", "Nobody knows my name", "Till the morning comes"]
RU = ["Тихий вечер, но улицы ждут", "Ждут шагов твоих", "Звёздная пыль на сапогах", "Мягкое кресло, клетчатый плед"]
JA = ["沈むように溶けてゆくように", "二人だけの空が広がる夜に", "さよならだけだった", "その一言で全てが分かった"]
TEXTS = [
    lrc(EN), lrc(RU), lrc(JA), lrc(EN, step=60), lrc(EN, step=0), lrc(EN[:2]), lrc(EN, fmt="[%d:%02.0f]"),
    "[ar:Someone]\r\n[00:00.00] 作词 : Somebody\n[00:01] Hello\n[00:02.5]World\n[00:03:20][00:09.10]Twice",
    "[00:00.00] 作曲 : X\n[00:00.50]编曲：Y\n" + lrc(EN), "\n".join(EN), "\n".join(RU), "Instrumental",
    "纯音乐，请欣赏", "Lyrics for this song have yet to be released. Please check back", "short",
    "First verse line\n[Instrumental break]\nSecond verse line", "line\n\n\n\nline two is here",
    lrc(EN) + "\n[offset:+100]\nstray line", "[00:12.30]First line\n[00:15.00]Second line\n[00:19.80]Third line\n[03:30.00]Last line",
    "  \n  ", "", "[00:01.00]a\n[00:02.00]\n[00:03.00]b", "[ti:Title]\n[00:01.000]a\n[00:02.123]b\n[00:03.5]c",
    "Warm place, but the streets are waiting\nfor our footprints", "  spaced   \t\nlines  \r\n end  ",
]
out["texts"] = []
for t in TEXTS:
    ns = L.normalize_synced(t)
    out["texts"].append({"t": t, "is_synced": L.is_synced(t), "norm_synced": ns, "to_plain": L.synced_to_plain(t),
                         "norm_plain": L.normalize_plain(t),
                         "check_synced": {str(d): L.check_synced(ns, d) for d in (None, 30, 50, 215)},
                         "check_plain": L.check_plain(t),
                         "mismatch": {ti: L._script_mismatch(ti, t) for ti in ("Ночная смена", "Song", "風の歌", "")}})

cases = []
for _ in range(1500):
    qa = rnd.choice(ARTISTS + [mutate(a) for a in ARTISTS])
    base = rnd.choice(BASE_TITLES)
    qt = rnd.choice(TITLE_DECOR).format(base)
    q = L.make_query([qa], [qt], rnd.choice(["", "Greatest Hits", "LP"]), rnd.choice([None, 215.0, 61.0, 330.0]))
    if not q.pairs:
        continue
    ca = rnd.choice([qa, mutate(qa), rnd.choice(ARTISTS)])
    ct = rnd.choice([qt, rnd.choice(TITLE_DECOR).format(base), mutate(qt), rnd.choice(titles_small)])
    cd = rnd.choice([None, q.duration, (q.duration or 200) + rnd.choice([-1, 3, 6, 25, 60, 200])])
    synced = rnd.choice([None, rnd.choice(TEXTS[:9])])
    plain = rnd.choice([None, rnd.choice(TEXTS[9:])])
    c = L.Candidate("lrclib", ca, ct, rnd.choice(["", "Greatest Hits", "Other"]), cd, synced, plain,
                    rnd.random() < 0.08, artist_alt=rnd.choice(["", "", ca + " & X"]))
    strict = rnd.random() < 0.2
    rec = {"q": {"artists": q.artists, "titles": q.titles, "album": q.album, "duration": q.duration,
                 "pairs": [list(p) for p in q.pairs]},
           "c": {"artist": c.artist, "title": c.title, "album": c.album, "duration": c.duration, "synced": c.synced,
                 "plain": c.plain, "instrumental": c.instrumental, "artist_alt": c.artist_alt},
           "strict": strict}
    ok = L.score_candidate(q, c, strict=strict)
    rec["score_ok"], rec["score"], rec["score_reasons"], rec["delta"] = ok, c.score, list(c.reasons), c.delta
    if ok:
        L.prepare_text(q, c)
    rec["ok"], rec["kind"], rec["text"], rec["reasons"] = c.ok, c.kind, c.text, list(c.reasons)
    cases.append(rec)
out["cases"] = cases

# --- instrumental titles and filename identity (lyrics.py / bot.py) ----------------------
import bot  # noqa: E402

INSTR = ["Song (Instrumental)", "Song [Inst.]", "Song - Instrumental Version", "Song (Instrumental ver.)",
         "Song (feat. X) [Instrumental]", "Song (Original Instrumental Mix)", "Песня (инструментал)", "曲 (インスト)",
         "Song (Karaoke Version)", "Song (Off Vocal)", "Song (Live at the Smithsonian Inst.)", "Instrumental",
         "Instrumental Love", "Song", "Song (Instrumental) [2011 Remaster]", "Song - Inst", "Song (inst. 2009)"]
out["instrumental_titles"] = [{"t": t, "v": L.is_instrumental_title(t)} for t in INSTR + titles_small[:300]]

FILENAMES = ["VXLPRT - Quiet Collateral - 04 Classic Velvet Robbery.flac", "VXLPRT - Migraine - 03 Remedy.mp3",
             "04 - Artist - Title.flac", "04 - Title.mp3", "04. Title.mp3", "Title.flac", "Artist - Title.m4a",
             "1 - Pigs [2011 - Remaster].flac", "A1 - Waiting Around.flac", "06. Glass Road - Remy Holloway.mp3",
             "Liberty _Harbor Fields Festival_.flac", "2_5312033152468788766.flac", "Artist_Song_(site.com).mp3",
             "Pink Lantern - Quietly Fading.flac", "Зима - Ночная смена.flac", "12 - 34.flac", "a - b - c - d.flac",
             "Iron Harbor - Mercury - 07 Paper & Silver.flac", "", ".flac", "x.", "Song (Live) - Band.flac"]
out["filenames"] = []
for n in FILENAMES:
    fn = bot.filename_identity(n)
    out["filenames"].append({"n": n, "artist": fn.get("artist"), "title": fn.get("title")})
ident = []
for i in range(600):
    if i % 2:
        aa = rnd.choice(ARTISTS)
        n = rnd.choice(["%s - %s.flac", "%s - Some Album - 04 %s.mp3", "07 - %s - %s.m4a"]) % (
            rnd.choice([aa, mutate(aa)]), rnd.choice(BASE_TITLES))
        a = rnd.choice(artists)
    else:
        n = rnd.choice(FILENAMES + ["%s - %s.flac" % (rnd.choice(ARTISTS), rnd.choice(BASE_TITLES)) for _ in range(5)])
        a, aa = rnd.choice(artists), rnd.choice(artists + [""])
    fixed = bot.corrected_identity({"artist": a, "albumartist": aa}, bot.filename_identity(n))
    ident.append({"n": n, "artist": a, "albumartist": aa, "fixed": [fixed["artist"], fixed["title"]] if fixed else None})
# Real library files: another song's tags, and an album artist that credits the tagged artist too
for n, a, aa in [("VXLPRT - Quiet Collateral - 04 Classic Velvet Robbery.flac", "Tera feat. NOVA", "VXLPRT"),
                 ("Remy Holloway - Wear Yourself Out.flac", "Calvin Brooks and The Pilots",
                  "Remy Holloway with Calvin Brooks & The Pilots")]:
    fixed = bot.corrected_identity({"artist": a, "albumartist": aa}, bot.filename_identity(n))
    ident.append({"n": n, "artist": a, "albumartist": aa, "fixed": [fixed["artist"], fixed["title"]] if fixed else None})
out["identity"] = ident

# --- original release selection (bot.get_true_original_album_mb) ---------------------------
RG_TYPES = [[], [], ["Live"], ["Compilation"], ["Soundtrack"], ["Compilation", "Soundtrack"], ["Remix"], ["Demo"]]
ALBUMS = ["First Album", "Second Album", "Greatest Hits", "The Best Of", "Live at the Club", "Tour de Force",
          "Basement Tapes", "Night Engines", "Mercury: Iron Harbor Live", "Mercury: Iron Harbor Live, Part One",
          "Radio Promo", "Fever", "Session One", "1986-04-26 Lisbon", "Song"]


def mb_release(album, date, status, ptype, types):
    return {"status": status, "release-group": {"id": "rg-" + album, "title": album, "primary-type": ptype,
                                                "secondary-types": list(types), "first-release-date": date}}


def scenario():
    recs = []
    for i in range(rnd.randint(1, 4)):
        rels = [mb_release(rnd.choice(ALBUMS), rnd.choice(["1975", "1980-10-17", "1983", "1984-03", "1990", "", "2005"]),
                           rnd.choice(["Official"] * 6 + ["Bootleg", "Promotion", None]),
                           rnd.choice(["Album", "Album", "Album", "EP", "Single", "Other"]),
                           rnd.choice([[]] * 5 + RG_TYPES))
                for _ in range(rnd.randint(1, 4))]
        recs.append({"id": "r%d" % i, "score": rnd.choice([100, 100, 100, 90, 60]),
                     "title": rnd.choice(["Song", "Song", "Song", "Song (Live)", "Other Song", "Songbird"]),
                     "length": rnd.choice([200000, 201000, 200000, 230000, 260000, None]),
                     "disambiguation": rnd.choice(["", "", "", "", "live, 1986-04-26: Lisbon"]), "releases": rels})
    return recs


class _Resp:
    def __init__(self, payload):
        self.payload, self.status_code = payload, (200 if payload is not None else 404)

    def json(self):
        return self.payload


releases = []
for _ in range(1500):
    recs = scenario()
    trackid = rnd.choice([None, None, recs[0]["id"]])
    title = rnd.choice(["Song", "Song", "Song", "Song", "Song (Live)", "Song - Live at Wembley"])
    album = rnd.choice([None] * 8 + ALBUMS + ["Second Album (2011 Remaster)", "Not On MusicBrainz", "Live in Concert"])
    duration = rnd.choice([None, 200.0, 200.0, 230.0, 260.0])
    by_id = {r["id"]: r for r in recs}

    class _Session:
        def get(self, url, params=None, headers=None, timeout=None):
            rid = url.rsplit("/", 1)[-1]
            if rid:
                return _Resp(by_id.get(rid))
            return _Resp({"recordings": recs})

    bot.http = lambda: _Session()
    got = bot.get_true_original_album_mb("Band", title, trackid, duration, album=album)
    releases.append({"recordings": recs, "trackid": trackid, "title": title, "album": album, "duration": duration,
                     "result": None if got is None else {"album": got["album"], "year": got["year"], "rg": got["rg_id"],
                                                         "soundtrack": got["is_soundtrack"]}})
out["releases"] = releases

json.dump(out, open(sys.argv[2], "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
print({k: len(v) for k, v in out.items()})
