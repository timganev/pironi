# Harness baseline: Pironi vs Hermes

Moved out of README so the install-and-run page stays a manual. These are dated
measurements; the newest comes first.

## 2026-12-07: Pironi vs Hermes 0.22.5, local Qwen 4 and DeepSeek V4 Flash

Pironi at commit `abce7aa` plus the licensing changes, Hermes
`v0.22.5+1903.ge5ea5fd`. Same prompt as below (`Отговори на български само с:
Здравей`), one excluded warm-up and five measured runs per harness in
alternating order, a fresh workspace per run. All 40 measured runs exited 0 and
answered exactly `Здравей`.

- Local: `qwen4` (Qwen4-35B-A3B W4A16) on vLLM at `127.0.0.1:8087`, Intel Arc
  Pro B70.
- Cloud: `deepseek-v4-flash` through the direct DeepSeek API.
- Pironi: `--approval read-only --personal-context deny --max-turns 2`; tokens
  from its `--trace` file.
- Hermes: a fresh `HERMES_HOME` holding only a `model:` block (no plugins, MCP,
  memory or rules), `--ignore-rules`, tokens from `--usage-file`.

Hermes 0.22 hands a `-z` one-shot to a background gateway process that stays
alive after the command returns. Its client therefore measures 64–69 MiB while
the gateway holds another 264–307 MiB. The runs were taken twice: **cold**
stops that gateway before every Hermes run; **warm** leaves it running.

| Endpoint | Mode | Harness | Wall time, median (range) | Peak RSS | Background gateway | Input tokens | Output tokens, median |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| Qwen 4 local | cold | Pironi | 2.78 s (2.73–2.90) | 112.9 MiB | none | 4,002 | 79 |
| Qwen 4 local | cold | Hermes | 4.85 s (4.78–14.77) | 68.5 MiB | 263.8 MiB | 12,657 | 22 |
| Qwen 4 local | warm | Pironi | 2.84 s (2.72–2.87) | 111.9 MiB | none | 4,002 | 82 |
| Qwen 4 local | warm | Hermes | 2.34 s (2.30–2.74) | 63.8 MiB | 267.4 MiB | 12,657 | 21 |
| DeepSeek V4 Flash | cold | Pironi | 1.88 s (1.48–2.27) | 127.6 MiB | none | 3,982 | 51 |
| DeepSeek V4 Flash | cold | Hermes | 4.42 s (4.12–13.87) | 68.7 MiB | 304.6 MiB | 12,678 | 5 |
| DeepSeek V4 Flash | warm | Pironi | 2.14 s (1.68–2.33) | 127.7 MiB | none | 3,982 | 58 |
| DeepSeek V4 Flash | warm | Hermes | 1.77 s (1.38–1.98) | 63.9 MiB | 307.0 MiB | 12,678 | 5 |

What the numbers say:

- Pironi sends about 69% fewer input tokens on both endpoints.
- From a cold start Pironi finishes first. Against an already running Hermes
  gateway, Hermes is 0.4–0.5 s faster.
- Pironi writes more output tokens: its JSON protocol always carries `thought`,
  `finding` and `remember` fields. On the local model that is most of the
  remaining gap, together with about 0.5 s of JVM start.
- The two harnesses did not use the same reasoning setting: Pironi's DeepSeek
  profile enables thinking, while the minimal Hermes config left it at the
  provider default. Output token counts are therefore not directly comparable.
- On this Qwen 4 vLLM build the prefix cache reused at most 3,264 prompt tokens
  even for an identical request, so every request recomputes its tail. This
  affects both harnesses and is a property of the serving stack, not of either
  harness.

## 2026-08-09: Pironi v0.1.10 vs Hermes 0.20.0, DeepSeek


This baseline was repeated on 2026-08-09 with Pironi `v0.1.10` and Hermes
`0.20.0 (2026.8.3)`, using the same
machine, direct DeepSeek endpoint, and `deepseek-v4-flash`. Each
harness ran five times in alternating order with a fresh workspace and disabled
personal context. The neutral prompt was
`Отговори на български само с: Здравей`; all ten runs returned exactly
`Здравей`. Wall time includes startup, provider latency, validation,
output and shutdown.

| Metric | Pironi | Hermes |
| --- | ---: | ---: |
| Wall time, median (range) | 2.92 s (2.70–3.62) | 5.28 s (4.86–6.05) |
| Peak RSS, median (range) | 133.7 MiB (132.0–138.5) | 168.1 MiB (167.5–168.6) |
| Provider input tokens, median (range) | 4,338 (4,337–4,338) | 20,340 (20,340–23,924) |
| Provider output tokens, median (range) | 68 (53–76) | 28 (21–54) |
| API calls | 1 | 1 |
| Exact requested result | 5/5 | 5/5 |

For this deliberately tiny request, Pironi used about 79% fewer input tokens,
about 20% less peak process memory, and finished about 45% sooner at the
median. This measures harness overhead for one controlled request, not general
agent quality. Hermes intentionally includes a much broader built-in
environment, while Pironi optimizes for a small, selectively loaded harness.
Provider output accounting can include reasoning differently, so input tokens,
wall time and verified task outcomes are the most useful comparison here.

The measured software footprints differ substantially:

| Artifact measured on the benchmark host | Pironi | Hermes |
| --- | ---: | ---: |
| Standalone application | 3.9 MiB shaded JAR | n/a |
| Runnable environment | 97 MiB unpacked Linux portable | 880 MiB checkout excluding `.git` |
| Compressed portable | 34 MiB Linux archive | n/a |
| Source tree without dependency/runtime directories | below 1 MiB | 186 MiB |

The footprints are not feature-equivalent. Hermes additionally provides
gateways, messaging integrations, plugins, browser/desktop features and a much
larger bundled skill environment. Sanitized per-run measurements are committed
in `docs/benchmarks/2026-08-09-pironi-v0.1.10-vs-hermes-v0.20.0.csv`.

### Reproduce the harness comparison

On Linux, `scripts/benchmark-harnesses.sh` performs five alternating runs of
each harness. Every run receives a fresh workspace and Pironi home. The script
records exact command versions, the Pironi Git commit, host metadata, raw
stdout/stderr, `/usr/bin/time` measurements, Pironi JSONL traces, Hermes usage
JSON, and a summary CSV. It never reads or writes an API key itself; configure
both harnesses for the selected provider before running it.

```bash
mvn clean package
BENCH_PROVIDER=deepseek \
BENCH_MODEL=deepseek-v4-flash \
scripts/benchmark-harnesses.sh
```

Results are written below `build/benchmarks`, which is not a release artifact.
Compare median wall time and peak RSS together with provider-reported prompt,
cache-read, output-token, and API-call fields. Alternate ordering reduces the
effect of warm provider caches, but a five-run local sample remains a startup
and request baseline rather than a general model-quality ranking.

