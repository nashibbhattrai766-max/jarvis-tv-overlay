"""Show Jarvis's TV cards on the real TV without the speaker (silent check). Real search results, made-up timing.
usage (from the Jarvis folder):
    .venv\\Scripts\\python tv\\show_on_tv.py youtube [count] [search words]   e.g. youtube 5 new movie
    .venv\\Scripts\\python tv\\show_on_tv.py movies  [count] [search words]   e.g. movies 4 christopher nolan
    .venv\\Scripts\\python tv\\show_on_tv.py now                               what's playing (play something first)
    .venv\\Scripts\\python tv\\show_on_tv.py continue [count]                  Jellyfin continue watching
    .venv\\Scripts\\python tv\\show_on_tv.py demo                              the app's built-in sample"""
import json
import os
import sys
import types

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
os.chdir(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import skills
import tv_overlay

CFG = json.load(open("config.json", encoding="utf-8"))
skills.A = types.SimpleNamespace(CFG=CFG, log=print)
tv_overlay._cfg = CFG.get("tv_overlay", {})
cards = []
skills._suggest_on_tv = lambda title, sub, items=None, image="", kind="suggest", as_list=False, shape="": cards.append(
    {"kind": kind, "title": title, "sub": sub, "wide": bool(image), **({"image": image} if image else {}),
     **({"items": items} if items else {}), **({"list": True} if as_list else {}), **({"shape": shape} if shape else {})})


def say(lines):
    """lines: [(text, seconds)], the first one carries the card."""
    at = 0.3
    for i, (text, dur) in enumerate(lines):
        ev = {"type": "say", "delay": at, "dur": dur, "text": text}
        if i == 0 and cards:
            ev["card"] = cards[-1]
        tv_overlay._post(ev)
        at += dur + 0.15
    tv_overlay._post({"type": "end", "delay": at})


def args(default_n, default_q):
    rest = sys.argv[2:]
    n = int(rest.pop(0)) if rest and rest[0].isdigit() else default_n
    return n, " ".join(rest) or default_q


what = sys.argv[1] if len(sys.argv) > 1 else ""
if what == "youtube":
    n, q = args(5, "new movie")
    print(skills.t_find_youtube(q, n))
    titles = [i["title"] for i in cards[-1].get("items", [])] or [cards[-1]["title"]]
    say([(f"Here are {len(titles)} on YouTube, love.", 2.2)] + [(f"{t}.", 1.7) for t in titles] + [("Want me to play one?", 1.4)])
elif what == "movies":
    n, q = args(4, "christopher nolan")
    print(skills.t_find_title(q, "", n))
    titles = [i["title"] for i in cards[-1].get("items", [])] or [cards[-1]["title"]]
    say([(f"{len(titles)} picks for you, love.", 2.0)] + [(f"{t}.", 1.7) for t in titles] + [("Fancy one of those?", 1.4)])
elif what == "now":
    print(skills.t_whats_on_tv())
    if cards:
        say([("Here's what's on, love.", 1.8), (f"{cards[-1]['title']}. {cards[-1]['sub']}.", 3.0)])
    else:
        print("(no card: nothing playing, or the TV is off)")
elif what == "continue":
    n, _ = args(5, "")
    print(skills.t_continue_watching(n))
    if cards:
        titles = [i["title"] for i in cards[-1].get("items", [])] or [cards[-1]["title"]]
        say([("Here's what you didn't finish, love.", 2.2)] + [(f"{t}.", 1.7) for t in titles] + [("Which one?", 1.2)])
elif what == "demo":
    tv_overlay._post({"type": "demo"})
else:
    sys.exit(__doc__)
print("sent to the TV")
