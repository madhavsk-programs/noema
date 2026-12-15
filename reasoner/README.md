# NOEMA-Reasoner

Turns NOEMA's structured facts into the words people read and hear: alert wording, the daily
story and answers to "Ask NOEMA", in English, Hindi and Tamil. It is a LoRA fine-tune of
**Qwen 3.5 0.8B (instruct)**. The backend uses it through `noema_reasoner.client.Writer`.

| File | What |
|---|---|
| `tasks.py` | The prompt format (system prompt + `Task / Language / Facts`), identical in training and serving |
| `templates.py` | Writes every task without a model: the fallback, and the gold answers for training |
| `guard.py` | Checks model text before anyone sees it: no invented numbers, hedged when confidence is low, right language |
| `client.py` | `Writer`: NOEMA-Reasoner → Gemini (open questions, translation) → templates |
| `dataset.py` | Builds the training set (chat JSONL) and held-out cases |
| `evaluate.py` | Scores a model (or the templates) on the held-out cases |

## 1. Build the dataset

```
uv run python -m noema_reasoner.dataset --rows 1200
```

This writes `reasoner/out/` (git-ignored):

- `train.jsonl`: 1,080 rows
- `eval.jsonl`: 120 rows
- `eval_cases.jsonl`: the held-out facts and gold answers

Each line looks like `{"messages": [system, user, assistant]}`. The mix is:

- **By task:** about 40% alerts (22 alert types, mirroring the engine), 25% daily stories and 35% answers (12 question types, asked in English, Hindi, Hinglish and Tamil).
- **By language:** 50% English, 35% Hindi and 15% Tamil.

Every gold answer passes the guard (see `reasoner/tests`).

## 2. Fine-tune (LoRA)

On Adaption, or on any platform that takes chat-format JSONL (Together AI, for example):

- Base model: Qwen 3.5 0.8B instruct
- Method: LoRA, rank 16, alpha 32, dropout 0.05, all attention and MLP projections
- Data: `train.jsonl`, with `eval.jsonl` as validation
- Training: 3 epochs, learning rate 2e-4, cosine schedule, max length 1,024 tokens
- Keep the system prompt exactly as it is in the data.

## 3. Serve it

Any OpenAI-compatible chat endpoint works:

- the platform's own deployment
- vLLM: `vllm serve <base> --enable-lora --lora-modules noema-reasoner=<adapter>`
- llama.cpp `llama-server`, with a merged GGUF
- Ollama

Then set these in `.env`:

```
NOEMA_REASONER_URL=http://localhost:8000/v1
NOEMA_REASONER_MODEL=noema-reasoner
NOEMA_REASONER_API_KEY=...        # if the endpoint needs one
```

## 4. Evaluate

```
uv run python -m noema_reasoner.evaluate --provider template                      # baseline: 100% guard, 100% facts kept
uv run python -m noema_reasoner.evaluate --url http://localhost:8000/v1 --model noema-reasoner
```

The output is a table per task and language with three measures:

- the share that passes the guard
- the share of the gold answer's numbers the model kept
- median length compared with the gold answer

Full results go to `reasoner/out/eval_report.json`.

## How the backend uses it

- **Alert pushes:** grouped by each person's language.
  - Non-emergency alerts wait up to 2.5 s for the Reasoner, then use the template.
  - Emergencies never wait.
  - Texts are cached per alert and language.
- **Daily story and Ask NOEMA:** generated from the database facts, then checked by the guard. If the check fails, the template is used.
- **Open questions** (no known intent) may use Gemini if `NOEMA_GEMINI_API_KEY` is set. The guard still applies.
