"""NOEMA-Reasoner: turns NOEMA's structured facts into the words people read and hear.

Three tasks share one model:
  * alert   - an alert from the engine -> a short title and message, in the reader's language
  * story   - one day of facts -> a short, warm daily story
  * answer  - a question + the facts NOEMA retrieved -> a plain answer

`templates` writes every task without a model (the fallback, and the gold answers in the
training set). `client.Writer` calls the fine-tuned model and checks its output with `guard`.
"""

LANGS = ("en", "hi", "ta")
TASKS = ("alert", "story", "answer")
