# 🔩 Pironi

**A coding agent for the work laptop you are not allowed to install anything on.**

Unzip a folder and run it. No installer, no admin rights, no Python, no Node:
Java 25 is bundled. Point it at a model your company already allows: a cloud
API such as DeepSeek, an internal OpenAI-compatible endpoint, or a local model
in Ollama.

Pironi keeps its prompts small. On a metered API that is money; on a local
model it is speed and room in the context window.

> **No warranty, no liability.** Pironi is free software under the Apache
> License 2.0 and is provided "as is", without warranty of any kind. It is an
> AI agent and it makes mistakes: it can misread a task, run the wrong command,
> change or delete the wrong files, or send your data to the model you chose.
> **You use it at your own risk. The author accepts no responsibility for any
> damage, data loss or cost it causes.** Keep backups, review what it does, and
> start with `--approval read-only` or `ask`.

## Why it exists

Many work laptops are locked down. A model runtime such as Ollama may be
approved, or a cloud API may be allowed, but installing a Python agent with its
dependencies is not. Pironi was written for exactly that machine:

- **Windows laptop, no admin rights, no GPU:** the portable ZIP plus a cloud API
  key. This was its first user.
- **Apple Silicon Mac with an approved Ollama:** the portable archive plus a
  local model, which the Mac's shared memory can hold. Nothing leaves the
  machine and no tokens are paid for.

## Why it uses few tokens

A request is the system prompt, the conversation and the tool output, sent
again on every turn. Pironi keeps each of those small:

- **At most one skill is loaded,** and only when a request matches at least
  two of its trigger words. Skill bodies are not loaded otherwise.
- **`CLAUDE.md` can be cut short:** only the text before
  `<!-- pironi-runtime-context-end -->` is sent; the rest stays for people.
- **Tool output does not carry over** from one task to the next, and the
  interactive memory keeps at most four question-and-answer pairs.
- **Long runs are compressed** once they reach half the context window.
- **Dead ends are closed:** an approach that keeps returning nothing new is
  refused instead of being retried.
- **Unneeded tools can be removed** from the prompt with `--deny-tools`.
- **The stable part of the prompt comes first** and the tool list is sorted, so
  a server's prefix cache can reuse it.

Measured on 2026-12-07 with the same one-line task, Pironi sent **3,982 input
tokens** per request where Hermes 0.22.5 sent **12,678** (DeepSeek V4 Flash),
and 4,002 against 12,657 on a local Qwen 4 model: about 69% fewer. That is one
tiny task, not a general quality comparison. The method, the speed and memory
numbers and the caveats are in
[harness-baseline.md](https://github.com/timganev/pironi/blob/main/docs/harness-baseline.md).

## Quick start

Download the archive for your machine from the
[releases page](https://github.com/timganev/pironi/releases/latest) and
extract it. Each archive has a `.sha256` checksum beside it.

**Windows with a cloud API** (PowerShell, in the extracted folder):

```powershell
$env:DEEPSEEK_API_KEY = "your-key"
.\pironi.bat --provider deepseek --model deepseek-v4-flash --approval ask
```

**macOS or Linux with Ollama:**

```bash
ollama pull MODEL
./pironi --provider ollama --model MODEL --approval ask
```

**Any other OpenAI-compatible server**, such as a company endpoint, vLLM or
llama.cpp. Pironi always reads a key from an environment variable; a local
server that does not check keys accepts any value:

```bash
export LLM_KEY=your-key-or-anything
./pironi --provider openai-compatible --base-url http://HOST:PORT/v1 \
  --api-key-env LLM_KEY --model MODEL --approval ask
```

Pironi works in the directory you start it from, or in your home directory
when started from its own folder; `--workspace PATH` picks another. At the `›` prompt type a task, or `/` for the command menu.

Pironi is early software. Try it on a copy of a project first.

## Safety

- **Nothing changes unless you allow it.** The default is
  `--approval read-only`. `ask` asks before every change; `auto` lets file
  changes through without asking.
- **Writes stay inside the workspace,** are written atomically, and each gets a
  checkpoint that `rollback_checkpoint` can undo.
- **Shell commands that can write are confirmed** in an interactive session,
  even under `auto`. Commands that only read, such as `grep` or `git log`, run
  without a prompt.
- **Credential stores** (`~/.ssh`, `~/.aws`, the keychain, Windows DPAPI and
  similar) need an explicit yes every time, in every mode.
- **Checked, not trusted.** When the agent changes code, Pironi runs the
  project's tests (`mvn -q test`, `npm test` or `pytest`, detected from the
  project) and gives a failure back to the agent instead of reporting success.

## Privacy

- **Without `--record-session` a run keeps no transcript, no trace and no
  saved findings, but it is not traceless.** Pironi still writes to
  `~/.pironi`:
  - `last-session.properties`: the provider, model, endpoint, workspace path
    and settings of the last start, with the time it was written;
  - `images/`: a copy of every image you paste or attach, kept until you
    delete it;
  - `skills/*/.used`: when each skill was last applied;
  - `theme.properties`, `config.properties`, and the `USER.md` lines you add
    with `/remember`.

  In the workspace, `.pironi/checkpoints/` holds copies of files from before
  the agent changed them. They are removed when Pironi exits normally, or on
  the next start after a crash. Delete `~/.pironi` to remove everything.
- **API keys are read from environment variables** and never written to
  config files or traces.
- **Your personal files** (`~/.pironi/SOUL.md` and `USER.md`) are sent to the
  selected model by default, cloud providers included. Use
  `--personal-context auto` to send them only to a local Ollama model, or
  `deny` to never send them. A project's `CLAUDE.md` is always sent.

## Skills

A skill is a Markdown file of instructions that Pironi adds to the prompt when
a request matches it. Skills live in `~/.pironi/skills/NAME/SKILL.md`.
This release ships seven:

| Skill | What it is for |
| --- | --- |
| `windows-outlook` | where Outlook keeps mail and calendar on Windows, how to reach it, and which answers lie |
| `windows-teams` | the Teams client's own store, read directly with `read_leveldb` and no shell |
| `email-triage` | reading a pile of correspondence for what needs a decision |
| `action-items` | pulling decisions, commitments and owners out of a transcript without inventing any |
| `weekly-reset` | the weekly review: what moved, what stalled, and what is still waiting on someone |
| `team-lead` | Planner/Teams CSV reconciliation, status reports, calendar drafts, Office files |
| `weather-forecast` | forecasts without an API key, and working out which place was meant |

## Build from source

Needs JDK 25 and Maven 3.9+.

```bash
mvn clean verify
java -jar target/pironi-0.1.0-SNAPSHOT.jar --help
```

## More

- [User guide](https://github.com/timganev/pironi/blob/main/docs/usage.md):
  every platform in detail, all commands and options, approvals, sessions,
  skills, the tool set and the status line.
- [Design notes](https://github.com/timganev/pironi/blob/main/docs/design-notes.md):
  why things work the way they do.
- [Benchmark](https://github.com/timganev/pironi/blob/main/docs/harness-baseline.md):
  token, time and memory measurements against Hermes.

Licensed under the [Apache License 2.0](https://github.com/timganev/pironi/blob/main/LICENSE).
**Pironi is provided "as is", without warranty of any kind, and the author
accepts no liability for its use.**
