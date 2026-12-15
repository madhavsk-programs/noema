"""The Writer: asks NOEMA-Reasoner (or a fallback model) for text and checks it.

Order for each request:
  1. NOEMA-Reasoner, if `reasoner_url` is set: any OpenAI-compatible chat endpoint
     (the Adaption deployment, Together, vLLM, llama.cpp server or Ollama serving the LoRA).
  2. Gemini, if allowed for this request and a key is set (open questions, translation).
  3. The templates, which never fail.
Model text that fails the guard (invented numbers, false certainty, wrong language) is dropped.
"""

from __future__ import annotations

import json
import logging
from dataclasses import dataclass, field

import httpx

from . import guard, tasks, templates

log = logging.getLogger(__name__)


@dataclass
class WriterConfig:
    reasoner_url: str | None = None  # e.g. http://localhost:8080/v1
    reasoner_model: str = "noema-reasoner"
    reasoner_api_key: str | None = None
    gemini_api_key: str | None = None
    gemini_model: str = "gemini-2.5-flash"
    timeout_s: float = 8.0


@dataclass
class Written:
    text: str
    source: str  # reasoner | gemini | template
    problems: list[str] = field(default_factory=list)  # why a model's text was not used


TEMPLATE = {"alert": templates.alert, "story": templates.story, "answer": templates.answer}


class Writer:
    def __init__(self, cfg: WriterConfig):
        self.cfg = cfg

    @property
    def has_model(self) -> bool:
        return bool(self.cfg.reasoner_url)

    @property
    def has_gemini(self) -> bool:
        return bool(self.cfg.gemini_api_key)

    async def write(self, task: str, facts: dict, lang: str = "en", *, confidence: str | None = None,
                    use_gemini: bool = False, timeout_s: float | None = None) -> Written:
        fallback = TEMPLATE[task](facts, lang)
        problems: list[str] = []
        timeout = timeout_s or self.cfg.timeout_s
        candidates = []
        if self.cfg.reasoner_url:
            candidates.append(("reasoner", self._reasoner))
        if use_gemini and self.cfg.gemini_api_key:
            candidates.append(("gemini", self._gemini))
        for source, call in candidates:
            try:
                text = (await call(tasks.messages(task, facts, lang), timeout)).strip()
            except Exception as e:  # network, timeout, bad response: fall through
                problems.append(f"{source}: {type(e).__name__}")
                log.info("%s failed for %s: %s", source, task, e)
                continue
            bad = guard.check(text, facts, lang, confidence)
            if not bad:
                return Written(text, source, problems)
            problems.extend(f"{source}: {p}" for p in bad)
        return Written(fallback, "template", problems)

    async def translate(self, text: str, lang: str, timeout_s: float | None = None) -> str | None:
        """Plain translation for voice notes and free text (Gemini). None when not available."""
        if not self.cfg.gemini_api_key or not text.strip():
            return None
        msgs = [{"role": "system", "content": "Translate the user's message for a family member looking after a baby. "
                                               f"Output only the translation, in simple spoken {tasks.LANG_NAMES.get(lang, 'English')}."},
                {"role": "user", "content": text}]
        try:
            return (await self._gemini(msgs, timeout_s or self.cfg.timeout_s)).strip() or None
        except Exception as e:
            log.info("translate failed: %s", e)
            return None

    # ---------------------------------------------------------------- providers

    async def _reasoner(self, msgs: list[dict], timeout: float) -> str:
        headers = {"Authorization": f"Bearer {self.cfg.reasoner_api_key}"} if self.cfg.reasoner_api_key else {}
        async with httpx.AsyncClient(timeout=timeout) as c:
            r = await c.post(self.cfg.reasoner_url.rstrip("/") + "/chat/completions", headers=headers, json={
                "model": self.cfg.reasoner_model, "messages": msgs, "temperature": 0.2, "max_tokens": 350})
            r.raise_for_status()
            return r.json()["choices"][0]["message"]["content"]

    async def _gemini(self, msgs: list[dict], timeout: float) -> str:
        system = "\n".join(m["content"] for m in msgs if m["role"] == "system")
        contents = [{"role": "user" if m["role"] == "user" else "model", "parts": [{"text": m["content"]}]}
                    for m in msgs if m["role"] != "system"]
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{self.cfg.gemini_model}:generateContent"
        async with httpx.AsyncClient(timeout=timeout) as c:
            r = await c.post(url, headers={"x-goog-api-key": self.cfg.gemini_api_key}, json={
                "systemInstruction": {"parts": [{"text": system}]}, "contents": contents,
                "generationConfig": {"temperature": 0.2, "maxOutputTokens": 400}})
            r.raise_for_status()
            return r.json()["candidates"][0]["content"]["parts"][0]["text"]


def dumps(facts: dict) -> str:
    return json.dumps(facts, ensure_ascii=False, sort_keys=True)
