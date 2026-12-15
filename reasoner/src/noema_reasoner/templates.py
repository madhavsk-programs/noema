"""Text without a model: the fallback NOEMA always has, and the gold answers for training.

Every function takes the same facts the model gets. With `rng` it picks among several
phrasings (variety for the training set); without it, it always uses the first (stable
text in production).
"""

from __future__ import annotations

import random
import re

# ------------------------------------------------------------------ helpers


def _pick(rng: random.Random | None, *options: str) -> str:
    return options[0] if rng is None else rng.choice(options)


def _n(x) -> str:
    if x is None:
        return "?"
    x = float(x)
    return f"{x:.0f}" if abs(x - round(x)) < 0.05 else f"{x:.1f}"


def _and(items: list[str], lang: str) -> str:
    items = [i for i in items if i]
    if not items:
        return ""
    if len(items) == 1:
        return items[0]
    word = {"en": "and", "hi": "और", "ta": "மற்றும்"}[lang]
    return ", ".join(items[:-1]) + f" {word} " + items[-1]


def _g(f_or_sex, male: str, female: str) -> str:
    """Hindi verb/adjective form by the baby's sex (male forms when unknown)."""
    sex = f_or_sex.get("sex") if isinstance(f_or_sex, dict) else f_or_sex
    return female if sex == "female" else male


_UNITS = {"hi": (("min/hour", "मिनट प्रति घंटा"), ("min", "मिनट"), (" in 24 h", " (24 घंटे में)"), (" in 6 h", " (6 घंटे में)"),
                 (" a day", " रोज़"), ("or more", "या ज़्यादा"), ("hours", "घंटे"), (" h", " घंटे"), ("of 10", "/10"),
                 ("due at", "समय"), ("under", "से कम")),
          "ta": (("min/hour", "நிமிடம்/மணி"), ("min", "நிமிடம்"), (" in 24 h", " (24 மணியில்)"), (" in 6 h", " (6 மணியில்)"),
                 (" a day", " தினமும்"), ("or more", "அல்லது அதிகம்"), ("hours", "மணி"), (" h", " மணி"), ("of 10", "/10"),
                 ("due at", "நேரம்"), ("under", "க்கு கீழ்"))}


def _localise(text: str, lang: str) -> str | None:
    """Units into Hindi/Tamil; None if English words would remain (then the line is left out)."""
    for a, b in _UNITS[lang]:
        text = text.replace(a, b)
    leftover = re.sub(r"°C|ml|kg|SOS|NOEMA|\d", "", text)
    return None if re.search(r"[A-Za-z]{2,}", leftover) else text


def _t12(hhmm: str | None) -> str:
    """'14:05' -> '2:05 pm' (English); other languages keep 24-hour time."""
    if not hhmm or ":" not in hhmm:
        return hhmm or ""
    h, m = (int(x) for x in hhmm.split(":")[:2])
    return f"{h % 12 or 12}:{m:02d} {'am' if h < 12 else 'pm'}"


# ------------------------------------------------------------------ alerts

# Category (or its first part) -> (Hindi title, Tamil title). {name} is filled in.
ALERT_TITLES: dict[str, tuple[str, str]] = {
    "safety:zone_enter": ("{name} ख़तरे वाली जगह पर है", "{name} ஆபத்தான பகுதியில் இருக்கிறது"),
    "safety:out_of_cot": ("{name} पालने से बाहर है", "{name} தொட்டிலுக்கு வெளியே இருக்கிறது"),
    "safety:out_of_view": ("{name} कैमरे में नहीं दिख रहा|{name} कैमरे में नहीं दिख रही", "{name} கேமராவில் தெரியவில்லை"),
    "safety:baby_alone": ("{name} अकेला है|{name} अकेली है", "{name} தனியாக இருக்கிறது"),
    "safety:unknown_adult": ("{name} के पास कोई अनजान व्यक्ति", "{name} அருகில் தெரியாத நபர்"),
    "safety:hazard_object": ("{name} के पास ख़तरनाक चीज़", "{name} அருகில் ஆபத்தான பொருள்"),
    "safety:smoke_alarm": ("{name} के कमरे में स्मोक अलार्म", "{name} அறையில் புகை அலாரம்"),
    "safety:dangerous_sound": ("{name} के पास तेज़ आवाज़", "{name} அருகில் பலத்த சத்தம்"),
    "safety:face_covered": ("{name} का चेहरा ढका है", "{name} முகம் மூடப்பட்டுள்ளது"),
    "safety:face_down": ("{name} पेट के बल सो रहा है|{name} पेट के बल सो रही है", "{name} குப்புறப் படுத்து தூங்குகிறது"),
    "safety:no_motion": ("{name} की कोई हलचल नहीं दिखी", "{name} அசைவு தெரியவில்லை"),
    "safety:sos": ("SOS: तुरंत कॉल करें", "SOS: உடனே அழையுங்கள்"),
    "crying": ("{name} रो रहा है|{name} रो रही है", "{name} அழுகிறது"),
    "crying:not_settling": ("{name} चुप नहीं हो रहा|{name} चुप नहीं हो रही", "{name} இன்னும் சமாதானமாகவில்லை"),
    "pain": ("{name} को दर्द जैसे लक्षण", "{name} வலி போன்ற அறிகுறிகள்"),
    "pattern:unusual": ("{name} के लिए आज कुछ अलग है", "{name}-க்கு இன்று வழக்கத்துக்கு மாறானது"),
    "sleep": ("{name} की नींद", "{name} தூக்கம்"),
    "room": ("{name} के कमरे का माहौल", "{name} அறையின் நிலை"),
    "device": ("कमरे वाले फ़ोन में दिक्कत", "அறை போனில் பிரச்சனை"),
    "routine:missed": ("दिनचर्या का काम छूटा", "தினசரி வேலை தவறியது"),
    "medicine:missed": ("{name} की दवा छूटी", "{name} மருந்து தவறியது"),
    "medicine:not_given": ("{name} ने दवा नहीं ली", "{name} மருந்து எடுக்கவில்லை"),
    "medicine:too_soon": ("दवा बहुत जल्दी दी गई", "மருந்து சீக்கிரமே கொடுக்கப்பட்டது"),
    "medicine:too_many": ("दवा की बहुत ज़्यादा खुराक", "மருந்து அளவு அதிகம்"),
    "medicine:double": ("दवा दो बार दी गई हो सकती है", "மருந்து இருமுறை கொடுக்கப்பட்டிருக்கலாம்"),
    "health:fever": ("{name} को बुख़ार", "{name}-க்கு காய்ச்சல்"),
    "health:temperature": ("{name} का तापमान कम है", "{name} உடல் வெப்பநிலை குறைவு"),
    "health:breathing": ("{name} को साँस में दिक्कत", "{name}-க்கு மூச்சுத் திணறல்"),
    "health:rash": ("{name} को बुख़ार के साथ दाने", "{name}-க்கு காய்ச்சலுடன் தடிப்பு"),
    "health:vomiting": ("{name} को उल्टी", "{name}-க்கு வாந்தி"),
    "health:diarrhoea": ("{name} को दस्त", "{name}-க்கு வயிற்றுப்போக்கு"),
    "health:feeding": ("{name} ठीक से दूध नहीं पी रहा|{name} ठीक से दूध नहीं पी रही", "{name} சரியாக பால் குடிக்கவில்லை"),
    "health:dehydration": ("{name} के गीले डायपर कम", "{name} ஈர டயப்பர்கள் குறைவு"),
    "health:stool": ("{name} के मल का रंग", "{name} மலத்தின் நிறம்"),
    "health:growth": ("{name} के वज़न की जाँच", "{name} எடை சோதனை"),
    "health:vaccine": ("टीके बाकी हैं", "தடுப்பூசிகள் நிலுவையில்"),
    "health": ("{name} की सेहत", "{name} உடல்நலம்"),
    "safety": ("{name} की सुरक्षा", "{name} பாதுகாப்பு"),
    "medicine": ("{name} की दवा", "{name} மருந்து"),
}

SIGNAL_WORDS = {  # reason signal -> (Hindi, Tamil)
    "crying": ("रोना", "அழுகை"), "movement": ("हलचल", "அசைவு"), "temperature": ("तापमान", "வெப்பநிலை"),
    "medicine": ("दवा", "மருந்து"), "routine": ("दिनचर्या", "தினசரி"), "zone": ("जगह", "பகுதி"),
    "sleep": ("नींद", "தூக்கம்"), "nap": ("झपकी", "குட்டித் தூக்கம்"), "presence": ("मौजूदगी", "இருப்பு"),
    "wet diapers": ("गीले डायपर", "ஈர டயப்பர்கள்"), "weight": ("वज़न", "எடை"), "vomiting": ("उल्टी", "வாந்தி"),
    "loose motions": ("दस्त", "வயிற்றுப்போக்கு"), "fever for": ("बुख़ार कब से", "காய்ச்சல் எவ்வளவு நாள்"),
    "symptom": ("लक्षण", "அறிகுறி"), "SOS": ("SOS", "SOS"), "camera": ("कैमरा", "கேமரா"),
}

ACTIONS = {  # severity -> what to do, when the engine's action isn't translated
    "emergency": ("अभी {name} के पास जाएँ। ज़रूरत हो तो 112 पर कॉल करें।",
                  "உடனே {name} அருகில் செல்லுங்கள். தேவைப்பட்டால் 112 அழையுங்கள்."),
    "urgent": ("जल्दी से {name} को देखें।", "சீக்கிரம் {name}-ஐப் பாருங்கள்."),
    "watch": ("जब हो सके, एक बार देख लें।", "முடிந்தபோது ஒருமுறை பாருங்கள்."),
    "info": ("बस जानकारी के लिए।", "தகவலுக்காக மட்டும்."),
}

CONF = {
    "en": {"high": "", "medium": "NOEMA is fairly sure.", "low": "NOEMA is not sure about this, so please take a look."},
    "hi": {"high": "", "medium": "NOEMA को काफ़ी हद तक लगता है।", "low": "NOEMA को पक्का नहीं पता, इसलिए एक बार देख लें।"},
    "ta": {"high": "", "medium": "NOEMA க்கு ஓரளவு உறுதியாகத் தெரிகிறது.", "low": "NOEMA க்கு உறுதியாக தெரியவில்லை, ஒருமுறை பாருங்கள்."},
}


def _title_key(category: str) -> str | None:
    if category in ALERT_TITLES:
        return category
    head = category.split(":")[0]
    return head if head in ALERT_TITLES else None


def alert(f: dict, lang: str = "en", rng: random.Random | None = None) -> str:
    """Facts: name, severity, category, title, message, reasons, confidence, action, time. -> 'title\\nmessage'."""
    name = f.get("name", "Baby")
    conf = f.get("confidence", "high")
    sev = f.get("severity", "watch")
    if lang == "en":
        lead = _pick(rng, "", f"At {_t12(f.get('time'))}: ", "") if f.get("time") else ""
        body = lead + f.get("message", "").strip()
        extra = CONF["en"].get(conf, "")
        if extra and extra.split()[0].lower() not in body.lower():
            body += " " + extra
        action = (f.get("action") or "").strip()
        if action and action not in body:
            body += " " + action
        return f"{f.get('title', '')}\n{body.strip()}"
    i = 0 if lang == "hi" else 1
    key = _title_key(f.get("category", ""))
    title = ALERT_TITLES[key][i] if key else f.get("title", "")
    if "|" in title:
        title = _g(f, *title.split("|", 1))
    title = title.format(name=name)
    parts = []
    for r in f.get("reasons", [])[:3]:
        sig = SIGNAL_WORDS.get(r.get("signal", ""), (None, None))[i]
        obs = _localise(r.get("observed", ""), lang)
        if not sig or obs is None:
            continue
        line = f"{sig}: {obs}"
        usual = _localise(r.get("usual") or "", lang)
        if usual:
            line += " (" + ("आम तौर पर " if lang == "hi" else "வழக்கமாக ") + usual + ")"
        parts.append(line)
    body = "; ".join(parts) + ("।" if lang == "hi" else ".") if parts else ""
    extra = CONF[lang].get(conf, "")
    action = ACTIONS.get(sev, ACTIONS["watch"])[i].format(name=name)
    if conf == "low" and sev in ("watch", "info"):
        action = ""  # the low-confidence line already asks them to take a look
    return f"{title}\n" + " ".join(x for x in (body, extra, action) if x).strip()


# ------------------------------------------------------------------ daily story


def _mood(f: dict) -> str:
    cry, usual = f.get("cry_minutes") or 0, f.get("usual_cry_minutes")
    urgent = any(a.get("severity") in ("urgent", "emergency") for a in f.get("alerts", []))
    if urgent or (usual and cry > usual * 1.5 + 5):
        return "unsettled"
    if usual and cry < usual * 0.7:
        return "calm"
    return "ordinary"


ACTIVITY_WORDS = {"bath": ("a bath", "नहाना", "குளியல்"), "tummy_time": ("tummy time", "पेट के बल खेलना", "வயிற்றில் படுத்து விளையாட்டு"),
                  "outdoor": ("time outside", "बाहर घूमना", "வெளியே உலா"), "play": ("play time", "खेलना", "விளையாட்டு")}


def story(f: dict, lang: str = "en", rng: random.Random | None = None) -> str:
    """Facts: name, weekday, sleep_hours, naps, cry_minutes, usual_cry_minutes, feeds, bottle_ml, solids,
    wet_diapers, dirty_diapers, medicines [{name, given, planned}], max_temp, alerts [{time,title,severity}],
    activities, milestones, caregivers."""
    return {"en": _story_en, "hi": _story_hi, "ta": _story_ta}.get(lang, _story_en)(f, rng)


def _story_en(f: dict, rng) -> str:
    name, mood = f.get("name", "Baby"), _mood(f)
    day = f.get("weekday") or "day"
    s = []
    s.append({
        "calm": _pick(rng, f"{name} had a calm, easy {day}.", f"It was a gentle {day} for {name}.", f"A peaceful {day} for {name}."),
        "ordinary": _pick(rng, f"{name} had a fairly ordinary {day}.", f"A typical {day} for {name}.", f"{name}'s {day} went much as usual."),
        "unsettled": _pick(rng, f"{name} had a more unsettled {day} than usual.", f"It was a harder {day} for {name}.",
                           f"{day} was a bit rough for {name}."),
    }[mood])
    if f.get("sleep_hours") is not None:
        naps = f.get("naps")
        np = f"{naps} nap{'s' if naps != 1 else ''}"
        s.append(_pick(rng, f"{name} slept {_n(f['sleep_hours'])} hours in all" + (f", with {np}." if naps else "."),
                       f"Sleep added up to {_n(f['sleep_hours'])} hours" + (f" across {np} and the night." if naps else ".")))
    cry, usual = f.get("cry_minutes"), f.get("usual_cry_minutes")
    if cry is not None:
        if usual:
            cmp = "about the same as usual" if abs(cry - usual) <= max(5, usual * 0.2) else \
                ("more than the usual" if cry > usual else "less than the usual")
            s.append(f"Crying came to {_n(cry)} minutes, {cmp}" + ("" if cmp.startswith("about") else f" {_n(usual)}") + ".")
        else:
            s.append(f"Crying came to {_n(cry)} minutes.")
    if f.get("feeds"):
        extras = []
        if f.get("bottle_ml"):
            extras.append(f"{_n(f['bottle_ml'])} ml from the bottle")
        if f.get("solids"):
            extras.append(f"{_and(f['solids'], 'en')} at mealtimes")
        feed = f"{f['feeds']} feeds" + (", with " + " and ".join(extras) if extras else "")
        s.append(_pick(rng, f"There were {feed}.", f"{name} had {feed}."))
    if f.get("wet_diapers") is not None:
        s.append(f"{f['wet_diapers']} wet and {f.get('dirty_diapers', 0)} dirty diapers.")
    meds = f.get("medicines") or []
    missed = [m["name"] for m in meds if m.get("given", 0) < m.get("planned", 0)]
    if meds:
        s.append(f"{_and(missed, 'en')} was missed." if missed else
                 _pick(rng, "All medicines were given on time.", "Every medicine dose was given."))
    if f.get("max_temp") is not None:
        t = f["max_temp"]
        s.append(f"The highest temperature was {t:.1f} °C" + (" (a fever)." if t >= 38 else ", which is normal."))
    acts = [ACTIVITY_WORDS.get(a, (a,))[0] for a in f.get("activities", [])]
    if acts:
        s.append(_pick(rng, f"Highlights: {_and(acts, 'en')}.", f"The day included {_and(acts, 'en')}."))
    for m in f.get("milestones", []):
        s.append(f"New today: {m}!")
    alerts = [a for a in f.get("alerts", []) if a.get("severity") != "info"]
    if alerts:
        first = alerts[0]
        s.append(f"NOEMA raised {len(alerts)} alert{'s' if len(alerts) > 1 else ''}, starting with \"{first['title']}\" at {_t12(first['time'])}.")
    else:
        s.append(_pick(rng, "No alerts today.", "Nothing needed an alert today."))
    return " ".join(s)


def _story_hi(f: dict, rng) -> str:
    name, mood = f.get("name", "बच्चा"), _mood(f)
    s = [{"calm": _pick(rng, f"{name} का आज का दिन शांत और आराम से बीता।", f"आज {name} का दिन बहुत सुकून भरा रहा।"),
          "ordinary": _pick(rng, f"{name} का आज का दिन आम दिनों जैसा रहा।", f"आज {name} का दिन रोज़ जैसा ही था।"),
          "unsettled": _pick(rng, f"आज {name} थोड़ा ज़्यादा बेचैन {_g(f, 'रहा', 'रही')}।", f"आज का दिन {name} के लिए थोड़ा मुश्किल रहा।")}[mood]]
    if f.get("sleep_hours") is not None:
        s.append(f"{name} कुल {_n(f['sleep_hours'])} घंटे {_g(f, 'सोया', 'सोई')}" + (f", {f['naps']} {'झपकी' if f['naps'] == 1 else 'झपकियों'} के साथ।" if f.get("naps") else "।"))
    cry, usual = f.get("cry_minutes"), f.get("usual_cry_minutes")
    if cry is not None:
        if usual:
            cmp = "जितना आम तौर पर होता है" if abs(cry - usual) <= max(5, usual * 0.2) else \
                (f"आम तौर पर के {_n(usual)} मिनट से ज़्यादा" if cry > usual else f"आम तौर पर के {_n(usual)} मिनट से कम")
            s.append(f"रोना कुल {_n(cry)} मिनट रहा, {cmp}।")
        else:
            s.append(f"रोना कुल {_n(cry)} मिनट रहा।")
    if f.get("feeds"):
        line = f"{f['feeds']} बार दूध/खाना"
        if f.get("bottle_ml"):
            line += f", बोतल से {_n(f['bottle_ml'])} ml"
        if f.get("solids"):
            line += f", और खाने में {_and(f['solids'], 'hi')}"
        s.append(line + "।")
    if f.get("wet_diapers") is not None:
        s.append(f"{f['wet_diapers']} गीले और {f.get('dirty_diapers', 0)} गंदे डायपर।")
    meds = f.get("medicines") or []
    missed = [m["name"] for m in meds if m.get("given", 0) < m.get("planned", 0)]
    if meds:
        s.append(f"{_and(missed, 'hi')} की खुराक छूट गई।" if missed else "सारी दवाइयाँ समय पर दी गईं।")
    if f.get("max_temp") is not None:
        t = f["max_temp"]
        s.append(f"सबसे ज़्यादा तापमान {t:.1f} °C रहा" + (" (बुख़ार)।" if t >= 38 else ", जो सामान्य है।"))
    acts = [ACTIVITY_WORDS.get(a, (a, a))[1] for a in f.get("activities", [])]
    if acts:
        s.append(f"आज की ख़ास बातें: {_and(acts, 'hi')}।")
    for m in f.get("milestones", []):
        s.append(f"आज नया: {m}!")
    alerts = [a for a in f.get("alerts", []) if a.get("severity") != "info"]
    s.append(f"NOEMA ने {len(alerts)} सूचना दी, पहली {alerts[0]['time']} बजे।" if alerts else "आज कोई चेतावनी नहीं आई।")
    return " ".join(s)


def _story_ta(f: dict, rng) -> str:
    name, mood = f.get("name", "குழந்தை"), _mood(f)
    s = [{"calm": f"{name}-க்கு இன்று அமைதியான நாள்.", "ordinary": f"{name}-க்கு இன்று வழக்கமான நாள்.",
          "unsettled": f"{name}-க்கு இன்று கொஞ்சம் சிரமமான நாள்."}[mood]]
    if f.get("sleep_hours") is not None:
        s.append(f"மொத்தம் {_n(f['sleep_hours'])} மணி நேரம் தூங்கியது" + (f", {f['naps']} குட்டித் தூக்கங்களுடன்." if f.get("naps") else "."))
    cry, usual = f.get("cry_minutes"), f.get("usual_cry_minutes")
    if cry is not None:
        extra = ""
        if usual:
            extra = " (வழக்கம் போல)" if abs(cry - usual) <= max(5, usual * 0.2) else \
                (f" (வழக்கமான {_n(usual)} நிமிடத்தை விட அதிகம்)" if cry > usual else f" (வழக்கமான {_n(usual)} நிமிடத்தை விட குறைவு)")
        s.append(f"அழுகை மொத்தம் {_n(cry)} நிமிடம்{extra}.")
    if f.get("feeds"):
        line = f"{f['feeds']} முறை உணவு"
        if f.get("bottle_ml"):
            line += f", பாட்டிலில் {_n(f['bottle_ml'])} ml"
        s.append(line + ".")
    if f.get("wet_diapers") is not None:
        s.append(f"{f['wet_diapers']} ஈர டயப்பர்கள், {f.get('dirty_diapers', 0)} அழுக்கு டயப்பர்கள்.")
    meds = f.get("medicines") or []
    missed = [m["name"] for m in meds if m.get("given", 0) < m.get("planned", 0)]
    if meds:
        s.append(f"{_and(missed, 'ta')} தவறியது." if missed else "எல்லா மருந்துகளும் நேரத்தில் கொடுக்கப்பட்டன.")
    if f.get("max_temp") is not None:
        t = f["max_temp"]
        s.append(f"அதிகபட்ச வெப்பநிலை {t:.1f} °C" + (" (காய்ச்சல்)." if t >= 38 else ", இது சாதாரணம்."))
    acts = [ACTIVITY_WORDS.get(a, (a, a, a))[2] for a in f.get("activities", [])]
    if acts:
        s.append(f"இன்றைய சிறப்புகள்: {_and(acts, 'ta')}.")
    for m in f.get("milestones", []):
        s.append(f"இன்று புதிது: {m}!")
    alerts = [a for a in f.get("alerts", []) if a.get("severity") != "info"]
    s.append(f"NOEMA {len(alerts)} எச்சரிக்கை அனுப்பியது, முதலாவது {alerts[0]['time']} மணிக்கு." if alerts else "இன்று எச்சரிக்கை எதுவும் இல்லை.")
    return " ".join(s)


# ------------------------------------------------------------------ answers (Ask NOEMA)

INTENTS = ("status_now", "last_feed", "sleep_today", "last_night", "crying", "diapers", "medicine", "next_nap",
           "temperature", "alerts", "who_with", "unknown")


def answer(f: dict, lang: str = "en", rng: random.Random | None = None) -> str:
    """Facts: question, intent, name, now, data (depends on intent)."""
    intent = f.get("intent", "unknown")
    d = f.get("data") or {}
    name = f.get("name", "Baby")
    fn = _ANSWERS.get(intent, _ANSWERS["unknown"])
    return fn(name, {**d, "sex": f.get("sex")}, lang, rng)


def _L(lang, en, hi, ta):
    return {"en": en, "hi": hi, "ta": ta}.get(lang, en)


def _a_status(name, d, lang, rng):
    state = d.get("state")
    if state is None:
        return _L(lang, "There's no recent reading from the room phone, so I can't tell right now.",
                  "कमरे वाले फ़ोन से अभी कोई जानकारी नहीं है, इसलिए अभी नहीं बता सकता।",
                  "அறை போனிலிருந்து சமீபத்திய தகவல் இல்லை, அதனால் இப்போது சொல்ல முடியவில்லை.")
    room = d.get("room")
    en = {"asleep": f"{name} is asleep", "awake": f"{name} is awake", "crying": f"{name} is crying right now",
          "unseen": f"The camera can't see {name} right now"}.get(state, f"{name} is {state}")
    hi = {"asleep": f"{name} {_g(d, 'सो रहा है', 'सो रही है')}", "awake": f"{name} {_g(d, 'जगा हुआ है', 'जगी हुई है')}",
          "crying": f"{name} अभी {_g(d, 'रो रहा है', 'रो रही है')}", "unseen": f"कैमरा अभी {name} को नहीं देख पा रहा"}.get(state, state)
    ta = {"asleep": f"{name} தூங்குகிறது", "awake": f"{name} விழித்திருக்கிறது", "crying": f"{name} இப்போது அழுகிறது",
          "unseen": f"கேமரா இப்போது {name}-ஐப் பார்க்க முடியவில்லை"}.get(state, state)
    if room and state == "unseen":
        en, hi, ta = f"The {room} camera can't see {name} right now", f"{room} का कैमरा अभी {name} को नहीं देख पा रहा", ta + f" ({room})"
    elif room:
        en, hi, ta = en + f" in the {room}", hi + f" ({room})", ta + f" ({room})"
    if d.get("since"):
        en += f", since {_t12(d['since'])}"
        hi += f", {d['since']} से"
        ta += f", {d['since']} முதல்"
    adult = d.get("adult_present")
    if adult is not None:
        en += ". " + ("An adult is with them." if adult else "No adult is in the room.")
        hi += "। " + ("कोई बड़ा साथ है।" if adult else "कमरे में कोई बड़ा नहीं है।")
        ta += ". " + ("ஒரு பெரியவர் உடன் இருக்கிறார்." if adult else "அறையில் பெரியவர் யாரும் இல்லை.")
    return _L(lang, en + ("" if en.endswith(".") else "."), hi + ("" if hi.endswith("।") else "।"), ta + ("" if ta.endswith(".") else "."))


def _a_last_feed(name, d, lang, rng):
    if not d.get("time"):
        return _L(lang, "No feed has been logged today yet.", "आज अभी तक कोई फ़ीड दर्ज नहीं हुई।", "இன்று இதுவரை உணவு பதிவு இல்லை.")
    amt = f" ({_n(d['amount_ml'])} ml)" if d.get("amount_ml") else ""
    method = {"bottle": ("bottle", "बोतल", "பாட்டில்"), "breast": ("breastfeed", "स्तनपान", "தாய்ப்பால்"),
              "solids": ("solids", "खाना", "திட உணவு")}.get(d.get("method"), (d.get("method") or "feed",) * 3)
    ago_en = f", {d['ago']} ago" if d.get("ago") else ""
    return _L(lang,
              _pick(rng, f"The last feed was a {method[0]}{amt} at {_t12(d['time'])}{ago_en}.",
                    f"{name} last fed at {_t12(d['time'])}{ago_en}: {method[0]}{amt}.")
              + (f" That's {d['feeds_today']} feeds today." if d.get("feeds_today") else ""),
              f"आख़िरी फ़ीड {d['time']} बजे हुई: {method[1]}{amt}।" + (f" आज कुल {d['feeds_today']} बार।" if d.get("feeds_today") else ""),
              f"கடைசி உணவு {d['time']} மணிக்கு: {method[2]}{amt}." + (f" இன்று மொத்தம் {d['feeds_today']} முறை." if d.get("feeds_today") else ""))


def _a_sleep(name, d, lang, rng):
    h, naps = d.get("sleep_hours"), d.get("naps")
    if h is None:
        return _L(lang, "I don't have sleep readings for today yet.", "आज की नींद की जानकारी अभी नहीं है।", "இன்றைய தூக்கத் தகவல் இன்னும் இல்லை.")
    now = d.get("asleep_now")
    return _L(lang,
              f"{name} has slept {_n(h)} hours today" + (f" over {naps} nap{'s' if naps != 1 else ''}" if naps else "") + "."
              + (" Asleep right now." if now else " Awake right now." if now is False else ""),
              f"{name} आज {_n(h)} घंटे {_g(d, 'सोया', 'सोई')}" + (f", {naps} झपकियों में" if naps else "") + "।"
              + (f" अभी {_g(d, 'सो रहा है', 'सो रही है')}।" if now else ""),
              f"{name} இன்று {_n(h)} மணி நேரம் தூங்கியது" + (f", {naps} முறை" if naps else "") + "." + (" இப்போது தூங்குகிறது." if now else ""))


def _a_night(name, d, lang, rng):
    h = d.get("night_sleep_hours")
    if h is None:
        return _L(lang, "I don't have last night's sleep readings.", "कल रात की नींद की जानकारी नहीं है।", "நேற்றிரவு தூக்கத் தகவல் இல்லை.")
    w = d.get("wakings")
    return _L(lang, f"{name} slept {_n(h)} hours last night" + (f" and woke {w} times." if w else " without waking." if w == 0 else "."),
              f"{name} कल रात {_n(h)} घंटे {_g(d, 'सोया', 'सोई')}" + (f" और {w} बार {_g(d, 'जागा', 'जागी')}।" if w else "।"),
              f"{name} நேற்றிரவு {_n(h)} மணி நேரம் தூங்கியது" + (f", {w} முறை விழித்தது." if w else "."))


def _a_crying(name, d, lang, rng):
    c, u = d.get("cry_minutes_today"), d.get("usual_minutes")
    if c is None:
        return _L(lang, "I don't have crying readings for today.", "आज रोने की जानकारी नहीं है।", "இன்றைய அழுகைத் தகவல் இல்லை.")
    if u:
        more = c > u * 1.2 + 3
        less = c < u * 0.8 - 3
        return _L(lang, f"{name} has cried for {_n(c)} minutes today; by this time it's usually about {_n(u)}."
                  + (" That's more than usual." if more else " That's less than usual." if less else " That's normal for this time."),
                  f"{name} आज {_n(c)} मिनट {_g(d, 'रोया', 'रोई')}; इस समय तक आम तौर पर लगभग {_n(u)} मिनट।"
                  + (" यह आम से ज़्यादा है।" if more else " यह सामान्य है।" if not less else " यह आम से कम है।"),
                  f"{name} இன்று {_n(c)} நிமிடம் அழுதது; வழக்கமாக இந்த நேரத்தில் சுமார் {_n(u)}."
                  + (" இது வழக்கத்தை விட அதிகம்." if more else " இது சாதாரணம்." if not less else " இது வழக்கத்தை விட குறைவு."))
    return _L(lang, f"{name} has cried for {_n(c)} minutes today.", f"{name} आज {_n(c)} मिनट {_g(d, 'रोया', 'रोई')}।", f"{name} இன்று {_n(c)} நிமிடம் அழுதது.")


def _a_diapers(name, d, lang, rng):
    w, dd = d.get("wet", 0), d.get("dirty", 0)
    last = d.get("last_time")
    return _L(lang, f"{w} wet and {dd} dirty diapers today" + (f"; the last change was at {_t12(last)}." if last else "."),
              f"आज {w} गीले और {dd} गंदे डायपर" + (f"; आख़िरी बार {last} बजे बदला।" if last else "।"),
              f"இன்று {w} ஈர, {dd} அழுக்கு டயப்பர்கள்" + (f"; கடைசியாக {last} மணிக்கு மாற்றப்பட்டது." if last else "."))


def _a_medicine(name, d, lang, rng):
    doses = d.get("doses") or []
    if not doses:
        return _L(lang, f"{name} has no medicines scheduled today.", f"आज {name} की कोई दवा तय नहीं है।", f"இன்று {name}-க்கு மருந்து எதுவும் இல்லை.")
    st = {"given": ("given", "दी गई", "கொடுக்கப்பட்டது"), "missed": ("not given yet (late)", "अभी नहीं दी (देर)", "இன்னும் கொடுக்கவில்லை (தாமதம்)"),
          "due": ("due now", "अभी देनी है", "இப்போது கொடுக்க வேண்டும்"), "upcoming": ("later", "बाद में", "பிறகு"),
          "refused": ("refused", "नहीं ली", "மறுத்தது"), "skipped": ("skipped", "छोड़ी गई", "தவிர்க்கப்பட்டது")}
    i = {"en": 0, "hi": 1, "ta": 2}.get(lang, 0)
    parts = [f"{x['name']} {(_t12(x['time']) if lang == 'en' else x['time'])}: {st.get(x.get('status'), (x.get('status'),) * 3)[i]}" for x in doses]
    return "; ".join(parts) + ("." if lang != "hi" else "।")


def _a_next_nap(name, d, lang, rng):
    t = d.get("time")
    if not t:
        return _L(lang, "I don't know this baby's nap rhythm well enough yet to guess.",
                  "अभी झपकी का अंदाज़ा लगाने लायक जानकारी नहीं है।", "குட்டித் தூக்க நேரத்தை கணிக்க இன்னும் போதுமான தகவல் இல்லை.")
    return _L(lang, f"Going by the last few days, {name} usually gets sleepy around {_t12(t)}.",
              f"पिछले कुछ दिनों के हिसाब से {name} को लगभग {t} बजे नींद आती है।",
              f"கடந்த சில நாட்களின்படி, {name}-க்கு சுமார் {t} மணிக்கு தூக்கம் வரும்.")


def _a_temperature(name, d, lang, rng):
    c = d.get("last_c")
    if c is None:
        return _L(lang, "No temperature has been logged in the last day.", "पिछले दिन कोई तापमान दर्ज नहीं हुआ।", "கடந்த நாளில் வெப்பநிலை பதிவு இல்லை.")
    fever = c >= 38.0
    return _L(lang, f"The last temperature was {c:.1f} °C at {_t12(d.get('time'))}" + (", which is a fever." if fever else ", which is normal."),
              f"आख़िरी तापमान {c:.1f} °C ({d.get('time')} बजे) था" + (", यह बुख़ार है।" if fever else ", जो सामान्य है।"),
              f"கடைசி வெப்பநிலை {c:.1f} °C ({d.get('time')} மணி)" + (", இது காய்ச்சல்." if fever else ", இது சாதாரணம்."))


def _a_alerts(name, d, lang, rng):
    items = d.get("items") or []
    if not items:
        return _L(lang, "No alerts today.", "आज कोई चेतावनी नहीं।", "இன்று எச்சரிக்கை இல்லை.")
    first = items[0]
    return _L(lang, f"{len(items)} alert{'s' if len(items) > 1 else ''} today. The latest: \"{first['title']}\" at {_t12(first['time'])}.",
              f"आज {len(items)} चेतावनी। सबसे नई: \"{first['title']}\" ({first['time']} बजे)।",
              f"இன்று {len(items)} எச்சரிக்கைகள். சமீபத்தியது: \"{first['title']}\" ({first['time']} மணி).")


def _a_who(name, d, lang, rng):
    adult = d.get("adult_present")
    who = d.get("caregiver")
    if adult is None:
        return _L(lang, "I can't see the room right now.", "अभी कमरा नहीं दिख रहा।", "இப்போது அறை தெரியவில்லை.")
    return _L(lang, ("An adult is with " + name + " right now" + (f"; {who} is on duty today." if who else ".")) if adult
              else f"No adult is in the room with {name} right now.",
              (f"अभी {name} के साथ कोई बड़ा है" + (f"; आज {who} ड्यूटी पर हैं।" if who else "।")) if adult
              else f"अभी {name} के साथ कमरे में कोई बड़ा नहीं है।",
              (f"இப்போது {name} உடன் ஒரு பெரியவர் இருக்கிறார்" + (f"; இன்று {who} பணியில்." if who else ".")) if adult
              else f"இப்போது {name} அருகில் பெரியவர் யாரும் இல்லை.")


def _a_unknown(name, d, lang, rng):
    return _L(lang, "I'm not sure. I can answer about sleep, feeds, crying, diapers, medicines, temperature, naps, alerts and who is with the baby.",
              "मुझे पक्का नहीं पता। मैं नींद, दूध, रोना, डायपर, दवा, तापमान, झपकी, चेतावनी और बच्चे के साथ कौन है, इन बारे में बता सकता हूँ।",
              "எனக்கு உறுதியாகத் தெரியவில்லை. தூக்கம், உணவு, அழுகை, டயப்பர், மருந்து, வெப்பநிலை, குட்டித் தூக்கம், எச்சரிக்கைகள், குழந்தையுடன் யார் என்பதைப் பற்றி சொல்ல முடியும்.")


_ANSWERS = {"status_now": _a_status, "last_feed": _a_last_feed, "sleep_today": _a_sleep, "last_night": _a_night,
            "crying": _a_crying, "diapers": _a_diapers, "medicine": _a_medicine, "next_nap": _a_next_nap,
            "temperature": _a_temperature, "alerts": _a_alerts, "who_with": _a_who, "unknown": _a_unknown}


# ------------------------------------------------------------------ push notifications in the reader's language


def notify(kind: str, lang: str, **kw) -> tuple[str, str]:
    """(title, body) for caregiver prompts. Kinds: dose, routine, voice_note."""
    if kind == "dose":
        return {"hi": (f"दवा का समय: {kw['name']}", f"{kw['amount']} दें। दवा के साथ आई सिरिंज या ड्रॉपर से नापें।"),
                "ta": (f"மருந்து நேரம்: {kw['name']}", f"{kw['amount']} கொடுங்கள். மருந்துடன் வந்த சிரிஞ்ச் அல்லது டிராப்பரால் அளவிடுங்கள்."),
                }.get(lang, (f"Medicine time: {kw['name']}", f"Give {kw['amount']}. {kw.get('measure', '')}".strip()))
    if kind == "routine":
        details = kw.get("details")
        return {"hi": (f"समय हो गया: {kw['title']}", kw["title"] + (f": {details}" if details else "")),
                "ta": (f"நேரம் ஆகிவிட்டது: {kw['title']}", kw["title"] + (f": {details}" if details else "")),
                }.get(lang, (f"Time for: {kw['title']}", kw["title"] + (f": {details}" if details else "")))
    if kind == "medicine_update":
        verb = {"en": {"added": "added", "changed": "changed", "approved": "approved", "stopped": "stopped"},
                "hi": {"added": "जोड़ी", "changed": "बदली", "approved": "मंज़ूर की", "stopped": "बंद की"},
                "ta": {"added": "சேர்த்தார்", "changed": "மாற்றினார்", "approved": "ஒப்புதல் அளித்தார்", "stopped": "நிறுத்தினார்"}}
        v = verb.get(lang, verb["en"]).get(kw["change"], kw["change"])
        dose = kw.get("dose") or ""
        return {"hi": (f"दवा अपडेट: {kw['name']}", f"{kw['who']} ने {kw['name']} {v}। {dose}".strip()),
                "ta": (f"மருந்து மாற்றம்: {kw['name']}", f"{kw['who']} {kw['name']} {v}. {dose}".strip()),
                }.get(lang, (f"Medicine update: {kw['name']}", f"{kw['who']} {v} {kw['name']}. {dose}".strip()))
    if kind == "voice_note":
        return {"hi": (f"{kw['sender']} का वॉइस नोट", kw.get("text") or "सुनने के लिए खोलें।"),
                "ta": (f"{kw['sender']} இடமிருந்து குரல் செய்தி", kw.get("text") or "கேட்க திறக்கவும்."),
                }.get(lang, (f"Voice note from {kw['sender']}", kw.get("text") or "Open to listen."))
    raise ValueError(kind)
