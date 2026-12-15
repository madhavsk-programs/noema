"""Evaluates NOEMA-Reasoner (or Gemini, or the templates) on the held-out cases.

    uv run python -m noema_reasoner.evaluate --url http://localhost:8080/v1 --model noema-reasoner
    uv run python -m noema_reasoner.evaluate --provider template      # the baseline

Per case:
  * guard   - no invented numbers, hedged when confidence is low, right language
  * facts   - share of the gold answer's numbers (counts, times, amounts) the output kept
  * length  - output length / gold length
Prints a table per task and language and writes reasoner/out/eval_report.json.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import statistics
from pathlib import Path

from . import guard, templates
from .client import Writer, WriterConfig

WRITERS = {"alert": templates.alert, "story": templates.story, "answer": templates.answer}


def score(task: str, facts: dict, lang: str, gold: str, out: str) -> dict:
    problems = guard.check(out, facts, lang, facts.get("confidence") if task == "alert" else None)
    g, o = guard.numbers(gold), guard.numbers(out)
    keep = len(g & o) / len(g) if g else 1.0
    return {"guard_ok": not problems, "problems": problems, "facts_kept": round(keep, 3),
            "length_ratio": round(len(out) / max(1, len(gold)), 2)}


async def run(cases: list[dict], provider: str, cfg: WriterConfig, concurrency: int = 4) -> list[dict]:
    writer = Writer(cfg)
    sem = asyncio.Semaphore(concurrency)

    async def one(c: dict) -> dict:
        async with sem:
            if provider == "template":
                out = WRITERS[c["task"]](c["facts"], c["lang"])
                src = "template"
            else:
                msgs = __import__("noema_reasoner.tasks", fromlist=["messages"]).messages(c["task"], c["facts"], c["lang"])
                try:
                    call = writer._reasoner if provider == "reasoner" else writer._gemini
                    out, src = (await call(msgs, cfg.timeout_s)).strip(), provider
                except Exception as e:
                    out, src = "", f"error: {type(e).__name__}"
        return {"task": c["task"], "lang": c["lang"], "source": src, "output": out, "gold": c["gold"],
                **score(c["task"], c["facts"], c["lang"], c["gold"], out)}

    return await asyncio.gather(*(one(c) for c in cases))


def summarise(results: list[dict]) -> dict:
    groups: dict[str, list[dict]] = {}
    for r in results:
        groups.setdefault(f"{r['task']}/{r['lang']}", []).append(r)
        groups.setdefault("all", []).append(r)
    return {k: {"n": len(v), "guard_ok": round(sum(r["guard_ok"] for r in v) / len(v), 3),
                "facts_kept": round(statistics.mean(r["facts_kept"] for r in v), 3),
                "length_ratio": round(statistics.median(r["length_ratio"] for r in v), 2)}
            for k, v in sorted(groups.items())}


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description="Evaluate NOEMA-Reasoner on held-out cases.")
    ap.add_argument("--cases", type=Path, default=Path("reasoner/out/eval_cases.jsonl"))
    ap.add_argument("--provider", choices=["reasoner", "gemini", "template"], default="reasoner")
    ap.add_argument("--url", help="OpenAI-compatible base URL, e.g. http://localhost:8080/v1")
    ap.add_argument("--model", default="noema-reasoner")
    ap.add_argument("--api-key")
    ap.add_argument("--gemini-key")
    ap.add_argument("--limit", type=int)
    ap.add_argument("--out", type=Path, default=Path("reasoner/out/eval_report.json"))
    a = ap.parse_args(argv)
    cases = [json.loads(line) for line in a.cases.open(encoding="utf-8")][: a.limit]
    cfg = WriterConfig(reasoner_url=a.url, reasoner_model=a.model, reasoner_api_key=a.api_key, gemini_api_key=a.gemini_key)
    if a.provider == "reasoner" and not a.url:
        ap.error("--url is needed for --provider reasoner")
    results = asyncio.run(run(cases, a.provider, cfg))
    summary = summarise(results)
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps({"provider": a.provider, "summary": summary, "results": results}, ensure_ascii=False, indent=1),
                     encoding="utf-8")
    print(f"{'group':14s} {'n':>4s} {'guard ok':>9s} {'facts kept':>11s} {'length':>7s}")
    for k, v in summary.items():
        print(f"{k:14s} {v['n']:4d} {v['guard_ok']:9.0%} {v['facts_kept']:11.0%} {v['length_ratio']:7.2f}")
    print(f"Details: {a.out}")


if __name__ == "__main__":
    main()
