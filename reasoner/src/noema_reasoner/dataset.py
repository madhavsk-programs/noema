"""Builds the NOEMA-Reasoner fine-tuning set (chat JSONL) and a held-out evaluation set.

Rows are facts shaped exactly like the backend sends them (alerts from the engine's rules,
days like the demo week, questions with the facts Ask NOEMA retrieves), with the template
text as the gold answer, in English, Hindi and Tamil. Numbers follow realistic ranges
(baby sleep, crying, feeds and diapers by age), so the model learns to copy facts, not invent them.

    uv run python -m noema_reasoner.dataset --rows 1200 --out reasoner/out

Upload `train.jsonl` (and `eval.jsonl` as validation) to the fine-tuning platform:
base model Qwen 3.5 0.8B (instruct), LoRA. See reasoner/README.md.
"""

from __future__ import annotations

import argparse
import json
import random
from pathlib import Path

from . import tasks, templates

NAMES = ["Aarav", "Diya", "Vihaan", "Anaya", "Kabir", "Ira", "Arjun", "Myra", "Reyansh", "Saanvi", "Ishaan", "Kiara",
         "Advik", "Aadhya", "Dhruv", "Meera", "Yuvan", "Tara", "Kavin", "Nila", "Ayaan", "Zara", "Vivaan", "Riya"]
LANG_WEIGHTS = (("en", 0.5), ("hi", 0.35), ("ta", 0.15))
ZONES = ["stove", "balcony door", "stairs", "bathroom", "window"]
OBJECTS = ["knife", "pair of scissors", "plastic bag", "coin", "medicine strip", "battery"]
MEDS = ["Calpol", "Vitamin D3 drops", "Mox", "Zinc syrup", "Cetzine", "Ibugesic"]
ROUTINE = ["Bottle", "Bath", "Lunch", "Nap", "Tummy time", "Vitamin D3"]
FOODS = ["khichdi", "mashed banana", "ragi porridge", "dal water", "idli", "curd rice"]


def _lang(rng: random.Random) -> str:
    x = rng.random()
    acc = 0.0
    for lang, w in LANG_WEIGHTS:
        acc += w
        if x < acc:
            return lang
    return "en"


def _hhmm(rng: random.Random, lo: int = 0, hi: int = 23) -> str:
    return f"{rng.randint(lo, hi):02d}:{rng.choice([0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55]):02d}"


# ------------------------------------------------------------------ alerts (mirrors the engine's rules)


def _alert_specs(rng: random.Random, n: str) -> list[dict]:
    cry, usual = rng.randint(8, 25), rng.randint(2, 6)
    temp = round(rng.uniform(38.0, 40.4), 1)
    alone = rng.choice([3, 5, 8, 10])
    zone = rng.choice(ZONES)
    obj = rng.choice(OBJECTS)
    med = rng.choice(MEDS)
    due = _hhmm(rng, 7, 21)
    wet = rng.randint(1, 3)
    vom = rng.randint(3, 5)
    pain = round(rng.uniform(5.5, 8.5), 1)
    return [
        dict(severity="urgent", category="safety:zone_enter", title=f"{n} is in the {zone} zone",
             message=f"{n} moved into the {zone} danger zone.", action=f"Check on {n} now.",
             reasons=[dict(signal="zone", observed=f"entered {zone}")]),
        dict(severity="urgent", category="safety:out_of_cot", title=f"{n} is out of the cot",
             message=f"{n} has left the cot area.", action=f"Check on {n} now.", reasons=[dict(signal="presence", observed="left the cot")]),
        dict(severity="urgent", category="safety:baby_alone", title=f"{n} is alone",
             message=f"{n} is awake and no adult has been in the room for {alone} minutes.", action=f"Someone should go to {n}.",
             reasons=[dict(signal="presence", observed=f"no adult for {alone} min")]),
        dict(severity="urgent", category="safety:hazard_object", title=f"Dangerous object near {n}",
             message=f"A {obj} is close to {n}.", action="Move it out of reach.", reasons=[dict(signal="object", observed=obj)]),
        dict(severity="emergency", category="safety:face_covered", title=f"{n}'s face is covered",
             message=f"Something seems to be covering {n}'s face.", action=f"Check on {n} immediately.",
             reasons=[dict(signal="camera", observed="face not visible while asleep")]),
        dict(severity="emergency", category="safety:smoke_alarm", title=f"Smoke alarm in {n}'s room",
             message=f"A smoke alarm is sounding near {n}.", action=f"Go to {n} immediately.",
             reasons=[dict(signal="sound", observed="smoke alarm")]),
        dict(severity="urgent", category="safety:unknown_adult", title=f"Unknown adult near {n}",
             message="An adult who isn't a registered caregiver is in the room.", action="Look at the live view and check who it is.",
             reasons=[dict(signal="presence", observed="unrecognised adult")]),
        dict(severity="watch", category="crying:unattended", title=f"{n} has been crying",
             message=f"{n} has been crying for {cry} minutes with no adult in the room.", action=f"Someone should go to {n}.",
             reasons=[dict(signal="crying", observed=f"{cry} min", usual=f"{usual} min an hour")]),
        dict(severity="watch", category="crying:not_settling", title=f"{n} isn't settling",
             message=f"{n} is still crying {rng.randint(5, 20)} minutes after someone went in.", action="Try feeding, a diaper change or rocking.",
             reasons=[dict(signal="crying", observed="still crying")]),
        dict(severity="urgent", category="pain:signs", title=f"{n} shows pain-like signs",
             message=f"Face, cry and movement together look like discomfort (score {pain} of 10).",
             action="Check for fever, wind, a tight diaper or teething; call your doctor if it continues.",
             reasons=[dict(signal="pain score", observed=f"{pain} of 10", usual="under 3")]),
        dict(severity="watch", category="pattern:unusual", title=f"Unusual for {n}",
             message=f"Crying is {cry} min this hour; for {n} at this time it's usually about {usual}.",
             action=f"Check whether {n} is hungry, tired or unwell.",
             reasons=[dict(signal="crying", observed=f"{cry} min/hour", usual=f"{usual} min/hour")]),
        dict(severity="watch", category="pattern:unsure", title=f"Unsure what's happening with {n}",
             message="The camera view is blocked, so NOEMA can't see clearly.", action="Check the room phone's camera.",
             reasons=[dict(signal="camera", observed="blocked")]),
        dict(severity="watch", category="routine:missed", title=f"{rng.choice(ROUTINE)} not logged yet",
             message=f"The {due} step for {n} hasn't been logged.", action="Ask the caregiver, or log it if it was done.",
             reasons=[dict(signal="routine", observed="not logged", usual=f"due at {due}")]),
        dict(severity="watch", category="medicine:missed", title=f"Missed dose: {med}",
             message=f"The {due} dose of {med} for {n} hasn't been marked as given.",
             action="Ask the caregiver. If it was missed, ask your doctor whether to give it late.",
             reasons=[dict(signal="medicine", observed="not marked as given", usual=f"due at {due}")]),
        dict(severity="urgent", category="medicine:too_soon", title=f"{med} given too soon",
             message=f"{med} was given 1.5 hours after the last dose; it should be at least 4 hours apart.",
             action="Don't give another dose; call your doctor or pharmacist.",
             reasons=[dict(signal="gap", observed="1.5 h", usual="at least 4 h")]),
        dict(severity="watch" if temp < 39 else "urgent", category="health:fever", title=f"Fever: {temp} °C",
             message=f"{n} has a temperature of {temp} °C. Offer feeds and keep {n} lightly dressed.",
             action="Re-check in 1-2 hours. Call your doctor if the baby is very sleepy or won't feed.",
             reasons=[dict(signal="temperature", observed=f"{temp} °C", usual="36.5-37.5 °C")]),
        dict(severity="urgent", category="health:dehydration", title=f"Few wet diapers for {n}",
             message=f"Only {wet} wet diapers logged in the last 24 hours (usually 6 or more).", action="Offer a feed; call your doctor if it continues.",
             reasons=[dict(signal="wet diapers", observed=f"{wet} in 24 h", usual="6 or more a day")]),
        dict(severity="watch", category="health:vomiting", title=f"Vomiting: {n}",
             message=f"{vom} vomits in 6 hours. Offer small, frequent feeds and watch wet diapers.", action="Call your doctor if it continues.",
             reasons=[dict(signal="vomiting", observed=f"{vom} in 6 h")]),
        dict(severity="emergency", category="health:breathing", title=f"Breathing trouble: {n}",
             message=f"Breathing difficulty was logged for {n}.", action="Call 112 if breathing is hard. Otherwise call your doctor now.",
             reasons=[dict(signal="symptom", observed="breathing difficulty")]),
        dict(severity="watch", category="device:battery_low", title="Room phone battery low",
             message=f"The room phone's battery is at {rng.randint(5, 15)}%.", action="Plug in the room phone.",
             reasons=[dict(signal="battery", observed="low")]),
        dict(severity="watch", category="room:too_hot", title=f"{n}'s room is warm",
             message=f"The room has been warm ({rng.randint(29, 33)} °C) while {n} sleeps.", action="Open a window or switch on the fan.",
             reasons=[dict(signal="room", observed="warm")]),
        dict(severity="emergency", category="safety:sos", title="SOS from Sunita",
             message=f"Sunita pressed SOS while looking after {n}. Call them now.", action="Call Sunita. If it's a medical emergency, call 112.",
             reasons=[dict(signal="SOS", observed="pressed by Sunita")]),
    ]


def alert_rows(rng: random.Random, count: int) -> list[tuple[str, dict, str]]:
    out = []
    while len(out) < count:
        n = rng.choice(NAMES)
        for spec in _alert_specs(rng, n):
            if len(out) >= count:
                break
            if rng.random() < 0.5:
                continue
            conf = rng.choices(["high", "medium", "low"], [0.5, 0.35, 0.15])[0]
            if spec["severity"] == "emergency":
                conf = "high" if rng.random() < 0.8 else "medium"
            facts = {"name": n, "sex": rng.choice(["male", "female"]), "age_months": rng.randint(1, 30), "time": _hhmm(rng), "confidence": conf, **spec}
            out.append(("alert", facts, _lang(rng)))
    return out


# ------------------------------------------------------------------ daily stories


def story_facts(rng: random.Random) -> dict:
    age = rng.randint(1, 30)
    usual = rng.randint(15, 70) if age < 6 else rng.randint(8, 40)
    cry = max(0, int(rng.gauss(usual, usual * 0.45)))
    f = {
        "name": rng.choice(NAMES), "sex": rng.choice(["male", "female"]), "age_months": age,
        "weekday": rng.choice(["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]),
        "sleep_hours": round(rng.uniform(13, 16.5) if age < 4 else rng.uniform(11, 14.5), 1),
        "naps": rng.randint(3, 5) if age < 6 else rng.randint(1, 3),
        "cry_minutes": cry, "usual_cry_minutes": usual if rng.random() < 0.85 else None,
        "feeds": rng.randint(7, 11) if age < 6 else rng.randint(4, 7),
        "bottle_ml": rng.choice([0, 0, rng.randint(300, 900)]) if age < 12 else rng.choice([0, rng.randint(150, 400)]),
        "solids": rng.sample(FOODS, rng.randint(1, 2)) if age >= 6 and rng.random() < 0.8 else [],
        "wet_diapers": rng.randint(4, 9), "dirty_diapers": rng.randint(0, 4),
        "medicines": [], "max_temp": None, "alerts": [], "activities": [], "milestones": [],
    }
    if rng.random() < 0.5:
        m = rng.choice(MEDS)
        planned = rng.randint(1, 3)
        f["medicines"] = [{"name": m, "planned": planned, "given": planned if rng.random() < 0.8 else planned - 1}]
    if rng.random() < 0.35:
        f["max_temp"] = round(rng.uniform(36.6, 39.4), 1)
    for _ in range(rng.choice([0, 0, 1, 1, 2, 3])):
        spec = rng.choice(_alert_specs(rng, f["name"]))
        f["alerts"].append({"time": _hhmm(rng, 6, 22), "title": spec["title"], "severity": spec["severity"]})
    f["alerts"].sort(key=lambda a: a["time"])
    f["activities"] = rng.sample(["bath", "tummy_time", "outdoor", "play"], rng.randint(0, 3))
    if rng.random() < 0.12:
        f["milestones"] = [rng.choice(["Rolls from tummy to back", "Sits without support", "Waves bye-bye", "Takes a few steps"])]
    return {k: v for k, v in f.items() if v not in (None, [], 0) or k in ("cry_minutes", "dirty_diapers")}


# ------------------------------------------------------------------ questions

QUESTIONS = {
    "status_now": ["How is {n} right now?", "Is {n} asleep?", "What is {n} doing?", "{n} abhi kya kar raha hai?",
                   "{n} अभी क्या कर रहा है?", "{n} இப்போது என்ன செய்கிறது?"],
    "last_feed": ["When did {n} last eat?", "When was the last feed?", "Last bottle kab diya?", "{n} ने आख़िरी बार कब दूध पिया?",
                  "{n} கடைசியாக எப்போது சாப்பிட்டது?"],
    "sleep_today": ["How much has {n} slept today?", "Total sleep today?", "आज {n} कितना सोया?", "இன்று {n} எவ்வளவு தூங்கியது?"],
    "last_night": ["How did {n} sleep last night?", "Kal raat neend kaisi thi?", "कल रात {n} कैसे सोया?", "நேற்றிரவு {n} எப்படி தூங்கியது?"],
    "crying": ["Has {n} cried a lot today?", "Is the crying more than usual?", "आज {n} कितना रोया?", "இன்று {n} எவ்வளவு அழுதது?"],
    "diapers": ["How many diapers today?", "When was the diaper changed?", "आज कितने डायपर बदले?", "இன்று எத்தனை டயப்பர்கள்?"],
    "medicine": ["Did {n} get the medicine?", "Was Calpol given?", "दवा दी गई?", "மருந்து கொடுக்கப்பட்டதா?"],
    "next_nap": ["When will {n} nap next?", "Next nap kab hai?", "अगली झपकी कब?", "அடுத்த குட்டித் தூக்கம் எப்போது?"],
    "temperature": ["Does {n} have a fever?", "What was the last temperature?", "बुख़ार है क्या?", "காய்ச்சல் இருக்கிறதா?"],
    "alerts": ["Any alerts today?", "Did anything happen today?", "आज कोई चेतावनी आई?", "இன்று ஏதேனும் எச்சரிக்கை?"],
    "who_with": ["Is someone with {n}?", "Is the nanny with {n}?", "क्या कोई {n} के साथ है?", "{n} உடன் யாராவது இருக்கிறார்களா?"],
    "unknown": ["Will it rain today?", "What vaccine brand is best?", "Should I change formula?", "{n} ke liye kaunsa toy le?"],
}


def _ago(minutes: int) -> str:
    return f"{minutes // 60} h {minutes % 60} min" if minutes >= 60 else f"{minutes} min"


def answer_facts(rng: random.Random, intent: str) -> dict:
    n = rng.choice(NAMES)
    now_h = rng.randint(8, 22)
    d: dict = {}
    if intent == "status_now":
        d = rng.choice([{}, {"state": rng.choice(["asleep", "awake", "crying"]), "room": rng.choice(["Nursery", "Living room", None]),
                             "since": _hhmm(rng, max(0, now_h - 3), now_h), "adult_present": rng.choice([True, False, None])}])
        d = {k: v for k, v in d.items() if v is not None}
    elif intent == "last_feed":
        d = rng.choice([{}, {"time": _hhmm(rng, max(0, now_h - 4), now_h), "method": rng.choice(["bottle", "breast", "solids"]),
                             "amount_ml": rng.choice([None, 90, 120, 150, 180]), "ago": _ago(rng.randint(10, 230)),
                             "feeds_today": rng.randint(1, 8)}])
        d = {k: v for k, v in d.items() if v is not None}
    elif intent == "sleep_today":
        d = {"sleep_hours": round(rng.uniform(1, 6), 1), "naps": rng.randint(0, 4), "asleep_now": rng.choice([True, False])}
    elif intent == "last_night":
        d = {"night_sleep_hours": round(rng.uniform(7, 11.5), 1), "wakings": rng.randint(0, 4)}
    elif intent == "crying":
        d = {"cry_minutes_today": rng.randint(0, 80), "usual_minutes": rng.choice([None, rng.randint(5, 50)])}
        d = {k: v for k, v in d.items() if v is not None}
    elif intent == "diapers":
        d = {"wet": rng.randint(0, 8), "dirty": rng.randint(0, 3), "last_time": _hhmm(rng, max(0, now_h - 3), now_h)}
    elif intent == "medicine":
        d = {"doses": [{"name": rng.choice(MEDS), "time": _hhmm(rng, 7, 21),
                        "status": rng.choice(["given", "missed", "due", "upcoming", "refused"])} for _ in range(rng.randint(0, 3))]}
    elif intent == "next_nap":
        d = rng.choice([{}, {"time": _hhmm(rng, now_h, min(23, now_h + 3)), "wake_window_min": rng.choice([90, 120, 150, 180])}])
    elif intent == "temperature":
        d = rng.choice([{}, {"last_c": round(rng.uniform(36.4, 39.6), 1), "time": _hhmm(rng, max(0, now_h - 6), now_h)}])
    elif intent == "alerts":
        d = {"items": [{"time": _hhmm(rng, 6, now_h), "title": rng.choice(_alert_specs(rng, n))["title"], "status": "resolved"}
                       for _ in range(rng.randint(0, 3))]}
    elif intent == "who_with":
        d = rng.choice([{}, {"adult_present": rng.choice([True, False]), "caregiver": rng.choice(["Sunita", "Dadi", None])}])
        d = {k: v for k, v in d.items() if v is not None}
    q = rng.choice(QUESTIONS[intent]).format(n=n)
    return {"question": q, "intent": intent, "name": n, "sex": rng.choice(["male", "female"]), "now": f"{now_h:02d}:{rng.randint(0, 59):02d}", "data": d}


# ------------------------------------------------------------------ build

WRITERS = {"alert": templates.alert, "story": templates.story, "answer": templates.answer}


def build(rows: int = 1200, seed: int = 7, eval_share: float = 0.1) -> tuple[list[dict], list[dict]]:
    rng = random.Random(seed)
    n_alert, n_story = int(rows * 0.4), int(rows * 0.25)
    items = alert_rows(rng, n_alert)
    items += [("story", story_facts(rng), _lang(rng)) for _ in range(n_story)]
    intents = list(QUESTIONS)
    items += [("answer", answer_facts(rng, intents[i % len(intents)]), _lang(rng)) for i in range(rows - len(items))]
    rng.shuffle(items)
    out = []
    for task, facts, lang in items:
        gold = WRITERS[task](facts, lang, rng)
        out.append({"task": task, "lang": lang, "facts": facts, "gold": gold})
    cut = int(len(out) * (1 - eval_share))
    return out[:cut], out[cut:]


def write(train: list[dict], held: list[dict], out_dir: Path) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    for name, rows in (("train", train), ("eval", held)):
        with (out_dir / f"{name}.jsonl").open("w", encoding="utf-8") as f:
            for r in rows:
                f.write(json.dumps({"messages": tasks.messages(r["task"], r["facts"], r["lang"], r["gold"])}, ensure_ascii=False) + "\n")
    with (out_dir / "eval_cases.jsonl").open("w", encoding="utf-8") as f:
        for r in held:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="Build the NOEMA-Reasoner training set.")
    ap.add_argument("--rows", type=int, default=1200)
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--out", type=Path, default=Path("reasoner/out"))
    a = ap.parse_args(argv)
    train, held = build(a.rows, a.seed)
    write(train, held, a.out)
    by = {}
    for r in train + held:
        by[(r["task"], r["lang"])] = by.get((r["task"], r["lang"]), 0) + 1
    print(f"{len(train)} training rows, {len(held)} evaluation rows -> {a.out}")
    for k in sorted(by):
        print(f"  {k[0]:7s} {k[1]}: {by[k]}")


if __name__ == "__main__":
    main()
