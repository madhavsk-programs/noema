"""Dose check: a safety net for a small set of common baby medicines.

Ranges follow standard paediatric references (BNF for Children, the IAP Drug Formulary
and WHO guidance). The check never says a dose is "wrong": it says what it found and asks
the family to confirm with their doctor or pharmacist. Doctors may prescribe outside these
ranges for good reasons (for example high-dose amoxicillin or vitamin D treatment courses).
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

SOURCE = "Common paediatric ranges (BNF for Children, IAP Drug Formulary, WHO). A safety net only; follow your doctor."


@dataclass(frozen=True)
class Ref:
    ingredient: str
    names: tuple[str, ...]  # brands and other names, lower case
    unit: str  # mg or IU
    per_kg_dose: tuple[float, float] | None = None  # mg/kg per dose
    per_kg_day: tuple[float, float] | None = None  # mg/kg per day (total)
    max_per_kg_day: float | None = None
    max_day_by_age: tuple[tuple[float, float], ...] = ()  # (up to age in months, max per day)
    min_hours: float | None = None
    min_age_months: float | None = None
    min_weight_kg: float | None = None
    young_note: tuple[float, str] | None = None  # (under this age in months, message)
    allergy_words: tuple[str, ...] = ()
    usual: str = ""


REFS: tuple[Ref, ...] = (
    Ref("paracetamol", ("paracetamol", "acetaminophen", "calpol", "crocin", "dolo", "p-125", "p 125", "p-250", "tylenol",
                        "pacimol", "febrex"),
        "mg", per_kg_dose=(10, 15), max_per_kg_day=60, min_hours=4,
        young_note=(3, "Under 3 months, give paracetamol only if your doctor said so."),
        allergy_words=("paracetamol", "acetaminophen"), usual="10-15 mg per kg, at least 4 hours apart, up to 4 doses a day"),
    Ref("ibuprofen", ("ibuprofen", "ibugesic", "brufen", "advil", "motrin", "nurofen"),
        "mg", per_kg_dose=(5, 10), max_per_kg_day=30, min_hours=6, min_age_months=3, min_weight_kg=5,
        allergy_words=("ibuprofen", "nsaid"), usual="5-10 mg per kg, 6-8 hours apart; not under 3 months or 5 kg"),
    Ref("amoxicillin", ("amoxicillin", "amoxycillin", "mox", "novamox", "amoxil", "augmentin", "clavam", "moxclav",
                        "co-amoxiclav", "amoxiclav"),
        "mg", per_kg_day=(20, 90),
        allergy_words=("penicillin", "amoxicillin", "amoxycillin", "beta-lactam", "beta lactam"),
        usual="20-90 mg per kg per day, split into 2-3 doses"),
    Ref("cetirizine", ("cetirizine", "cetzine", "zyrtec", "alerid", "okacet"),
        "mg", max_day_by_age=((12, 2.5), (24, 5), (72, 5)), min_age_months=6,
        allergy_words=("cetirizine",), usual="2.5 mg once a day from 6 months (twice a day from 1 year)"),
    Ref("vitamin d3", ("vitamin d", "vitamin d3", "cholecalciferol", "d3", "uprise", "calcirol", "arachitol", "dvion"),
        "IU", max_day_by_age=((6, 1000), (12, 1500), (36, 2500)),
        usual="400 IU a day for babies (treatment courses can be higher if your doctor prescribes them)"),
    Ref("zinc", ("zinc", "zinconia", "zinc sulphate", "zinc sulfate", "z&d"),
        "mg", max_day_by_age=((6, 10), (60, 20)),
        usual="10 mg a day under 6 months, 20 mg from 6 months, for 10-14 days with diarrhoea"),
)


def find_ref(name: str | None, ingredient: str | None = None) -> Ref | None:
    text = f"{ingredient or ''} {name or ''}".lower()
    for ref in REFS:
        if ref.ingredient in text:
            return ref
    words = set(re.findall(r"[a-z0-9&\-]+", text))
    for ref in REFS:
        for n in ref.names:
            if (" " in n and n in text) or n in words:
                return ref
    return None


_STRENGTH = re.compile(
    r"(?P<amt>\d+(?:\.\d+)?)\s*(?P<u>mg|mcg|iu|i\.u\.|units?)\s*(?:/|per|in|each)?\s*(?P<vol>\d+(?:\.\d+)?)?\s*"
    r"(?P<vu>ml|drops?|tab(?:let)?s?|sachets?|spoons?)?", re.I)


@dataclass
class Strength:
    amount: float
    unit: str  # mg | IU
    per: float  # per this many ...
    per_unit: str | None  # ml | drop | tablet | sachet | None (per unit dose)


def parse_strength(text: str | None) -> Strength | None:
    """'120 mg/5 ml' -> 120 mg per 5 ml; '400 IU/ml'; '400 IU per drop'; '250 mg' (tablet)."""
    if not text:
        return None
    mt = _STRENGTH.search(text.replace(",", ""))
    if not mt:
        return None
    amt = float(mt["amt"])
    u = mt["u"].lower()
    if u == "mcg":
        amt, u = amt / 1000, "mg"
    unit = "mg" if u == "mg" else "IU"
    vu = (mt["vu"] or "").lower()
    per_unit = {"ml": "ml"}.get(vu) or ("drop" if vu.startswith("drop") else "tablet" if vu.startswith("tab")
                                      else "sachet" if vu.startswith("sachet") else "spoon" if vu.startswith("spoon")
                                      else None)
    per = float(mt["vol"]) if mt["vol"] else 1.0
    if per_unit == "spoon":  # a medicine spoon is 5 ml
        per_unit, per = "ml", per * 5
    return Strength(amt, unit, per, per_unit)


def dose_in_units(amount: float, unit: str, strength: Strength | None, ref_unit: str) -> float | None:
    """A dose like '2.5 ml' in mg (or IU), using the strength. None when it can't be worked out."""
    unit = unit.lower().rstrip("s")
    if unit in ("mg", "iu") and unit == ref_unit.lower():
        return amount
    if unit == "mcg" and ref_unit == "mg":
        return amount / 1000
    if strength is None or strength.unit != ref_unit:
        return None
    if unit == "ml" and strength.per_unit == "ml":
        return amount * strength.amount / strength.per
    if unit == "drop" and strength.per_unit == "drop":
        return amount * strength.amount / strength.per
    if unit in ("tablet", "tab", "sachet") and strength.per_unit in (None, "tablet", "sachet"):
        return amount * strength.amount / strength.per
    return None


@dataclass
class DoseInput:
    name: str
    ingredient: str | None
    strength: str | None
    doses: list[tuple[float, str]]  # scheduled doses per day: (amount, unit)
    as_needed: bool = False
    as_needed_amount: float | None = None
    as_needed_unit: str | None = None
    max_per_day: int | None = None
    min_hours_between: float | None = None


@dataclass
class Finding:
    level: str  # ok | check | info
    message: str

    def as_dict(self) -> dict:
        return {"level": self.level, "message": self.message}


@dataclass
class CheckResult:
    ingredient: str | None
    findings: list[Finding] = field(default_factory=list)

    def as_list(self) -> list[dict]:
        return [f.as_dict() for f in self.findings]


def _fmt(x: float) -> str:
    return f"{x:.0f}" if abs(x - round(x)) < 0.05 or x >= 100 else f"{x:.1f}"


def check(d: DoseInput, age_months: float, weight_kg: float | None, allergies: list[str],
          other_active: list[tuple[str, str | None]]) -> CheckResult:
    """Check one medicine for this baby. `other_active` = (name, ingredient) of the other current medicines."""
    ref = find_ref(d.name, d.ingredient)
    res = CheckResult(ingredient=ref.ingredient if ref else (d.ingredient or None))
    add = res.findings.append

    # Allergies and duplicates work for any medicine.
    text = f"{d.name} {d.ingredient or ''} {ref.ingredient if ref else ''}".lower()
    words = (ref.allergy_words if ref else ()) + tuple(w for w in [d.ingredient, d.name] if w)
    for a in allergies:
        al = a.lower().strip()
        if al and (al in text or any(al in w.lower() or w.lower() in al for w in words)):
            add(Finding("check", f"Allergy on record: {a}. Check with your doctor before giving {d.name}."))
    for other_name, other_ing in other_active:
        oref = find_ref(other_name, other_ing)
        same = (ref and oref and oref.ingredient == ref.ingredient) or (
            not ref and other_ing and d.ingredient and other_ing.lower() == d.ingredient.lower())
        if same:
            add(Finding("check", f"{other_name} contains the same medicine ({res.ingredient}). "
                                 "Giving both can add up to too much."))

    if ref is None:
        add(Finding("info", "Not in NOEMA's dose reference, so the dose was not checked. Follow the prescription."))
        return res

    if ref.min_age_months is not None and age_months < ref.min_age_months:
        add(Finding("check", f"{ref.ingredient.title()} is not usually given under {ref.min_age_months:g} months. "
                             "Check with your doctor."))
    if ref.young_note and age_months < ref.young_note[0]:
        add(Finding("check", ref.young_note[1]))
    if ref.min_weight_kg and weight_kg and weight_kg < ref.min_weight_kg:
        add(Finding("check", f"{ref.ingredient.title()} is not usually given under {ref.min_weight_kg:g} kg."))

    strength = parse_strength(d.strength)
    per_dose: list[float] = []
    doses = list(d.doses)
    if d.as_needed and d.as_needed_amount:
        n = d.max_per_day or (int(24 // ref.min_hours) if ref.min_hours else 1)
        doses = [(d.as_needed_amount, d.as_needed_unit or "ml")] * max(1, n)
    for amount, unit in doses:
        v = dose_in_units(amount, unit, strength, ref.unit)
        if v is None:
            add(Finding("check", f"Couldn't work out how much {ref.ingredient} is in {_fmt(amount)} {unit}"
                                 + ("" if d.strength else " (strength missing)") + ". Check the label or ask your pharmacist."))
            return res
        per_dose.append(v)
    if not per_dose:
        return res
    total = sum(per_dose)
    biggest = max(per_dose)
    day_txt = f"{_fmt(total)} {ref.unit} a day" + (" (if given the most times allowed)" if d.as_needed else "")

    needs_weight = ref.per_kg_dose or ref.per_kg_day or ref.max_per_kg_day
    if needs_weight and not weight_kg:
        add(Finding("check", f"Add the baby's weight to check this dose. Usual: {ref.usual}."))
    ok = True
    if weight_kg and ref.per_kg_dose:
        lo, hi = ref.per_kg_dose
        mgkg = biggest / weight_kg
        if mgkg > hi * 1.1:
            ok = False
            add(Finding("check", f"{_fmt(biggest)} {ref.unit} per dose is {_fmt(mgkg)} {ref.unit}/kg, above the usual "
                                 f"{lo:g}-{hi:g} {ref.unit}/kg for {_fmt(weight_kg)} kg. Confirm with your doctor."))
        elif mgkg < lo * 0.8:
            ok = False
            add(Finding("info", f"{_fmt(biggest)} {ref.unit} per dose is on the low side ({_fmt(mgkg)} {ref.unit}/kg; usual "
                                f"{lo:g}-{hi:g}). Fine if your doctor chose it."))
    if weight_kg and ref.max_per_kg_day and total / weight_kg > ref.max_per_kg_day * 1.05:
        ok = False
        add(Finding("check", f"{day_txt} is above the usual daily maximum of {ref.max_per_kg_day:g} {ref.unit}/kg "
                             f"({_fmt(ref.max_per_kg_day * weight_kg)} {ref.unit}). Confirm with your doctor."))
    if weight_kg and ref.per_kg_day:
        lo, hi = ref.per_kg_day
        mgkg = total / weight_kg
        if mgkg > hi * 1.1:
            ok = False
            add(Finding("check", f"{day_txt} is {_fmt(mgkg)} {ref.unit}/kg/day, above the usual {lo:g}-{hi:g}. "
                                 "Confirm with your doctor."))
        elif mgkg < lo * 0.8:
            ok = False
            add(Finding("info", f"{day_txt} is {_fmt(mgkg)} {ref.unit}/kg/day, below the usual {lo:g}-{hi:g}. "
                                "Fine if your doctor chose it."))
    if ref.max_day_by_age:
        cap = next((mx for upto, mx in ref.max_day_by_age if age_months < upto), ref.max_day_by_age[-1][1])
        if total > cap * 1.05:
            ok = False
            add(Finding("check", f"{day_txt} is more than the usual {_fmt(cap)} {ref.unit} a day at this age. "
                                 "Confirm with your doctor (treatment courses can be higher)."))
    if d.as_needed and ref.min_hours and d.min_hours_between and d.min_hours_between < ref.min_hours:
        ok = False
        add(Finding("check", f"Doses of {ref.ingredient} are usually at least {ref.min_hours:g} hours apart."))
    if ok and (weight_kg or not needs_weight):
        add(Finding("ok", f"Within the usual range: {ref.usual}."))
    return res
