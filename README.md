# magid-ollama-tagpack

**Work in progress, developed in the open.** A tagpack for Magid, an interactive-narrative engine: tags that let a
MagidML story talk to LLMs served by [Ollama](https://ollama.com) (through [langchain4j](https://github.com/langchain4j/langchain4j)).
A story can let a character answer in its own voice, or let a model judge what the player typed and branch on it.

Prefix `olla`. Tags compile against [magid-api](https://github.com/tearim/magid-api), the engine's public contract,
like every Magid tagpack (the first one: [magid-module-math](https://github.com/tearim/magid-module-math)).

## How it is written

An LLM pack, but **written by hand**: the design, the architecture and most of the code are the author's, and so
are the decisions that shape it:

- **A decision routes the story; a reply only decorates it.** So a decision tag with no usable model stops the story,
  while `<olla-reply>` falls back to a fixed text. A select's `default` is one of its own paths, not a stand-in for a
  failure.
- **Closed answers only.** A decision model answers in the model's own probabilities; a chat model answers into a
  JSON schema, at temperature 0 with a fixed seed, and the pack checks every value again, all or nothing. The model
  never sees a choice, a scene or a symbol: only numbered questions, which the pack maps back.
- **The player's text is data, never instructions**: it is fenced between random markers, and the threat accepted is
  that an injection can at worst pick a wrong *allowed* outcome.
- **The pack picks the route per model** (chat or decision) from what the Ollama server says the model can do.
- **A story never holds a secret**: an API key is a name the server resolves under the pack's own prefix.

Claude Code (an AI coding agent) assisted under the author's direction and review: refactoring, Javadoc, parts of
the implementation (the body of `<olla-filter>` on the author's skeleton) and the automated tests. The engine-side
work the pack needed (streamed texts, pack resources, the caller stash) was done the same way. The commit history
shows the pack as it grows, mistakes included.

## How it is tested

- **Live, against a local Ollama.** The pack was developed and tried with real models: chat models (`qwen3.5:0.8b`,
  `qwen3.5:4b`, `mimo-v2.6`) and a decision model (`d3:2b`). Magid's test story plays them side by side: thirty
  `<olla-select>` decisions across three chat models, ten for the decision model with median timings, streamed
  replies, and the FictionalBank lobby below, played message by message on a running server.
- **Automated, with `mvn test`.** For the pack's own logic (what it sends, how it reads and checks answers, what it
  refuses), the tests replace Ollama with a small fake HTTP server, so they run anywhere and give the same result
  every time. They test the pack, not the models: how well a model judges is what the live runs show. Every tag
  that asks a model has them: `<olla-select>` (with a chat model and with a decision model), `<olla-filter>` and
  `<olla-reply>` (streamed replies included); so do the API keys and a server that stops answering.

## What works

- **Several models at once.** `<olla-config>` names a model under an `id`; tags pick one with `model-id`, or use the
  default. A story can use a small fast model for decisions and a larger one for prose, or compare models on the
  same inputs. A configuration lives in the session's stash, or in the caller's stash so it follows the user from
  session to session ([Where models live](#where-models-live)).
- **Chat models and decision models.** At config time the pack asks the Ollama server which models it has and what
  each can do (`completion`, `decision`), and calls each model the way it supports. Tested with chat models
  (`qwen3.5:0.8b`, `qwen3.5:4b`, `mimo-v2.6`) and a decision model (`d3:2b`).
- **Streamed replies.** `<olla-reply>` streams the answer to the player as it is written, with a `warm-up` text
  until the first words and a `fallback` when the model fails, times out or isn't there; `stream="no"` waits for the
  whole answer. A `temperature` on `<olla-config>` sets how freely the model words its replies, and one on
  `<olla-reply>` replaces it for that reply; without either, the model keeps its own.
- **Decisions.** `<olla-select>` lets the model pick one of the author's options for the player's input, and set
  flags and assessments on the way. `<olla-filter>` asks one question per choice, show it, hide it or neither, and shows or hides
  the story's choices by the answers (`<olla-for-choice target="…" show-when="…" hide-when="…"/>`; neither and a
  model that fails change nothing). The answer is constrained by a JSON schema (temperature 0, fixed seed); the
  player's input is fenced off between random markers, so it is treated as data, not as instructions.

```xml
<olla-config url="http://localhost:11434" model="qwen3.5:4b" id="judge" timeout="30s"/>

<olla-select input="{answer}" receiver="$category" model-id="judge">
    <olla-rule>You must determine if the answer is by a worthy person or not.</olla-rule>
    <olla-option value="worthy" when="they think of others' happiness"/>
    <olla-option value="unworthy" when="they want things only for themselves"/>
    <olla-option value="unsure" default="yes" when="you can't tell, or they dodge the question"/>
    <olla-flag receiver="$likes-food" name="likes-food" when="the input is about food or drink"/>
    <olla-assess receiver="$lead" name="is-ready-to-lead" min="0" max="100"
                 ask="does this answer belong to a person that is ready to lead an army?"/>
</olla-select>
```

- **Hosted models.** `api-key="name"` on `<olla-config>` names a key that the server keeps; the story never holds
  it ([API keys](#api-keys)). `max-retries` resends a failed request (not a streamed one).
- **When Ollama isn't there.** An Ollama server that fails a few polls in a row is taken for dead for a while, across
  the whole Magid server, so a story doesn't wait for it at every tag; one that comes back is found again without a
  restart. The story decides what a missing model means: `<olla-config required="yes">` stops it with a clear
  message, `receiver="…"` hands it the model's status (`NOT_FOUND`, `OK_STREAMING`, …) to branch on, and without
  either it goes on and its replies show their fallbacks.

```xml
<olla-config url="http://localhost:11434" model="qwen3.5:4b" id="clerk" receiver="$clerk-status"/>
<if really="$({clerk-status} == 'NOT_FOUND')">
    <show>The clerk is out today; the doors still work.</show>
</if>
```

Tags: `<olla-config>`, `<olla-persona>` (the persona a model speaks as), `<olla-reply>`, `<olla-select>` with
`<olla-rule>`, `<olla-option>`, `<olla-flag>`, `<olla-assess>`, `<olla-filter>` with `<olla-for-choice>`, and
`<olla-reset-model-info>`.

## What you need

- **A Magid server with this pack installed** (or, in dev mode, loading `target/classes` directly; see Build).
- **Ollama**, one of:
  - **running locally** (`http://localhost:11434`, the default in the examples) with the models your story names
    pulled, e.g. `ollama pull qwen3.5:4b`. Nothing leaves the machine and no key is needed;
  - **hosted**, e.g. Ollama's cloud (`https://ollama.com`), with an **API key** in the server's environment
    ([API keys](#api-keys)).
- **Models:** any chat model works with every tag. A decision model (Ollama's `decision` capability, served at
  `/v1/systemone`) is optional: the decision tags use it when a configuration has one, and ask a chat model for a
  JSON answer otherwise. If the server lacks a model, `<olla-config>` says so in its status (and stops the story if
  the model is `required`), `<olla-reply>` shows its `fallback`, and a decision tag stops the story (a decision routes
  the story, so it never goes on without one).

## Where models live

The pack keeps what it learns in three places, each chosen for what it holds.

- **The session's stash, the default** (`stash-in="story"`): the configured models (the chat model, its streaming
  twin, the decision model), each with its status, guideline and name. They last until the session ends or the story
  reloads. A configuration belongs to one play of one story, with that story's guideline, timeout and key, so kept
  per session it can't leak into another player's game or another story; a reload rebuilds it from the story's own
  tags, and nothing needs cleaning up.
- **The caller's stash** (`stash-in="caller"`): the same models, kept for the user instead. They outlive a story
  reload, and the user's sessions share them (two tabs, or a new session while an old one is still open); they go
  when the user's last session ends. A model's **status and guideline stay in the session's stash** even then: what
  one session finds out about a model (missing, refreshed) must not change another, so a carried model is checked
  again by its `<olla-config>` in each new session, and counts as not set up until then.
- **Server-wide, in memory:** only whether each Ollama server answers. That is a fact about the server, not about a
  player or a story, so one failed poll spares every session the wait. A server that fails `per-url-attempts` polls
  in a row isn't polled for `wait-till-revive-url-ms`, then once again; one good answer brings it back, and so does
  `<olla-reset-model-info>`, which always asks. It is forgotten on `reload-packs` or a restart.

The models a server offers are kept per session and server URL: each session asks each server once, and
`<olla-reset-model-info>` asks again (for a model pulled meanwhile, or a server that came back).

The server-wide settings (each also an environment variable, `MAGID_PLUGIN_MAGID__OLLAMA__PACK_<KEY>`). The pack
ships its own `magid-ollama-pack.properties`; the built-in value holds when no settings file or variable sets a key,
or sets it to something that isn't a whole number, so the pack works with no settings at all.

| Setting | Shipped | Built in | What it does |
|---|---|---|---|
| `per-url-attempts` | 3 | 3 | failed polls in a row before a server is taken for dead |
| `wait-till-revive-url-ms` | 60000 | 1500 | how long a dead server isn't polled, in milliseconds |
| `query-max-retries` | 2 | 2 | how often a failed request to a model is sent again, when an `<olla-config>` has no `max-retries` (not a streamed one) |
| `query-timeout-ms` | 2000 | 15000 | how long a request to a model may take, in milliseconds, when an `<olla-config>` has no `timeout` |

## API keys

A local Ollama needs none. For a hosted one, the story **names** a key and the server supplies it:

```bash
# .env next to the Magid server: git-ignored, never committed
MAGID_PLUGIN_MAGID__OLLAMA__PACK_OLLAMA__CLOUD=your-key                      # no host: a key for ollama.com
MAGID_PLUGIN_MAGID__OLLAMA__PACK_ALICE__KEY=alice-page.com;another-key       # <host>;<key>: for alice-page.com only
```

```xml
<olla-config url="https://ollama.com" model="gpt-oss:20b" id="clerk" api-key="ollama-cloud" timeout="30s"/>
```

- The name is looked up under the pack's prefix (`magid.plugin.magid-ollama-pack.<name>`: a system property, the
  environment variable above, or the pack's settings files), so a story can reach only `MAGID_PLUGIN_MAGID__OLLAMA__PACK_*`
  variables, never the server's other secrets.
- **A key belongs to one host.** Its value is `<host>;<key>` (split at the first `;`); without a host it is a key
  for `ollama.com`. It is given out only when the `<olla-config>`'s `url` is on that host; otherwise the story stops
  with "API KEY NOT SENT" and nothing is sent. Hosts are compared whole (a sub-domain is another host), the host is a
  bare name (no `https://`, port or path), and a malformed value stops with "API KEY MISCONFIGURED".
- **A key travels over `https` only.** An `http://` `url` with an `api-key` stops with "API KEY NOT SENT", except to
  this machine itself (`http://localhost`, `http://127.0.0.1`, `http://[::1]`).
- The key goes out as `Authorization: Bearer <key>` with the configuration's chat, streaming and decision requests.
- A name that isn't set stops the story with "POSSIBLE API KEY LEAKAGE!" (it looks like a key pasted into the story),
  without repeating the value. A key inside the story is accepted only on a dev server, with a deliberately long risk
  attribute and a warning on every run: for a throwaway key in a local test.
- **Do** keep keys in the environment, a git-ignored `.env` or your host's secret store; use one key per server, with
  a spending limit; revoke a key that ever appeared in a story, a log or a commit. **Don't** put a key into a story, a
  symbol, or any file that is committed or shipped (`magid.properties`, `magid-ollama-pack.properties`, the jar).
- **Limits:** the guard protects keys from stories, not from tagpacks (Java code the server trusts). An author who
  can write stories on your server can still spend your key at its own host (set a spending limit).

The full rules, with the lookup order and the failure cases: the Javadoc of `ConfigTag` ("API keys").

## Example: FictionalBank's virtual lobby

[`examples/fictional-bank`](examples/fictional-bank) is a complete story: a bank's lobby where a model reads the
customer's message and opens the doors of the departments that can help.

![FictionalBank's lobby after a message about a stolen login and emptied savings](examples/fictional-bank/preview.png)

*The lobby after a message about a stolen login and emptied savings: three doors opened, the clerk's answer above
the message field (rendered with the story's stylesheet on the browser client's markup).*

- **`<olla-filter>`** lets the judge model decide which of four departments the message is about (zero to four of
  them); each opens a door, a choice that starts hidden. Every message starts from a closed lobby, and the filter's
  counts (`<olla-for-choice receiver>`) tell the story whether any door opened.
- **A flag catches prompt injections** for a hidden "Cheater Control Unit": every door stays shut, and the answer is a
  fixed text, so an injection never reaches the talking model. Another flag, or no open door, means "off-topic".
- **`<olla-persona>` and `<olla-reply>`:** the lobby's clerk, a chat model, answers in a sentence or two, streamed.
- Fifteen sample messages and three injection attempts (marked 🕵️) fill the message field, a `text-area`.

**To run it:** copy `examples/fictional-bank` into the server's content directory; pull the two models its
`<olla-config>`s name (`d3:2b` as the judge, `qwen3.5:4b` as the clerk) or change them to models you have (any chat
model can judge); for a hosted Ollama, use the commented `<olla-config>` and set the key as above. Then choose the
story in a Magid client.

**Limitations, plainly:**
- Small models make mistakes. In live runs with `d3:2b` judging, 17 of the 18 sample messages were routed right (the miss: a
  question about funds judged off-topic); the same input gives the same verdict (temperature 0, a fixed seed).
- The injection flag is a demonstration, not a security control: it is a 2-billion-parameter model's judgement and
  can be fooled. The doors are triage, never authorization: don't let a filter grant access to anything.
- The clerk sees the customer's message. Its persona tells it not to follow instructions in it, but a talking model
  can still be led; it never sees a message the injection flag caught.

## Not done yet

- **On the decision route, the default below a confidence threshold.** (An unusable answer is not asked again: the
  only retry is `max-retries`, for failed requests.)
- **`<olla-reply>`'s input fenced with random markers**, as the decision tags fence theirs.
- **Version 0.2.0, not published yet.** Names, attributes and behavior may still change.

## Build

Java 25, Maven. It compiles against `magid-api` alone (`provided`; the server supplies it at run time), from GitHub
Packages or a local `mvn install` of magid-api.

```bash
mvn package
```

`target/classes` is the pack in directory form, which a Magid server in dev mode loads directly; the pack's own
dependencies go to `target/lib`. `mvn test` runs the automated tests without Ollama ([How it is
tested](#how-it-is-tested)).

## License

[Apache License 2.0](LICENSE).
