# magid-ollama-tagpack

**Work in progress, developed in the open.** A tagpack for Magid, an interactive-narrative engine: tags that let a
MagidML story talk to LLMs served by [Ollama](https://ollama.com) (through [langchain4j](https://github.com/langchain4j/langchain4j)).
A story can let a character answer in its own voice, or let a model judge what the player typed and branch on it.

Prefix `olla`. Tags compile against [magid-api](https://github.com/tearim/magid-api), the engine's public contract,
like every Magid tagpack (the first one: [magid-module-math](https://github.com/tearim/magid-module-math)).

## How it is written

An LLM pack, but **mostly written by hand**: the design and most of the code are the author's. An AI coding agent
(Claude Code) refactored parts of it, wrote much of the Javadoc and helped with the design discussions; it also
implemented `<olla-filter>` from the author's design and skeleton, wrote the tests against a fake Ollama server, and
built the FictionalBank example, each reviewed by the author. The engine-side work the pack needed (streamed texts,
pack resources, the caller stash) was done the same way. The commit history shows the pack as it grows, mistakes
included.

## What works

- **Several models at once.** `<olla-config>` names a model under an `id`; tags pick one with `model-id`, or use the
  default. A story can use a small fast model for decisions and a larger one for prose, or compare models on the
  same inputs. A configuration lives in the session's stash, or in the caller's stash so it follows the user from
  session to session.
- **Chat models and decision models.** At config time the pack asks the Ollama server which models it has and what
  each can do (`completion`, `decision`), and calls each model the way it supports. Tested with chat models
  (`qwen3.5:0.8b`, `qwen3.5:4b`, `mimo-v2.6`) and a decision model (`d3:2b`).
- **Streamed replies.** `<olla-reply>` streams the answer to the player as it is written, with a `warm-up` text
  until the first words and a `fallback` when the model fails, times out or isn't there; `stream="no"` waits for the
  whole answer.
- **Decisions.** `<olla-select>` lets the model pick one of the author's options for the player's input, and set
  flags and assessments on the way. `<olla-filter>` judges independent criteria and shows or hides the story's
  choices by them (`<olla-for-choice target="…" show-when="…" hide-when="…"/>`; the hide rule wins, and a model
  that fails changes nothing). The answer is constrained by a JSON schema (temperature 0, fixed seed); the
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
  JSON answer otherwise. If the server lacks a model, `<olla-config>` says so in its status, `<olla-reply>` shows its
  `fallback`, and a decision tag stops the story (a decision routes the story, so it never goes on without one).

## API keys

A local Ollama needs none. For a hosted one, the story **names** a key and the server supplies it:

```bash
# .env next to the Magid server: git-ignored, never committed
MAGID_PLUGIN_MAGID__OLLAMA__PACK_OLLAMA__CLOUD=your-key
```

```xml
<olla-config url="https://ollama.com" model="gpt-oss:20b" id="clerk" api-key="ollama-cloud" timeout="30s"/>
```

- The name is looked up under the pack's prefix (`magid.plugin.magid-ollama-pack.<name>`: a system property, the
  environment variable above, or the pack's settings files), so a story can reach only `MAGID_PLUGIN_MAGID__OLLAMA__PACK_*`
  variables, never the server's other secrets.
- The key goes out as `Authorization: Bearer <key>` with the configuration's chat, streaming and decision requests.
- A name that isn't set stops the story with "POSSIBLE API KEY LEAKAGE!" (it looks like a key pasted into the story),
  without repeating the value. A key inside the story is accepted only on a dev server, with a deliberately long risk
  attribute and a warning on every run: for a throwaway key in a local test.
- **Do** keep keys in the environment, a git-ignored `.env` or your host's secret store; use one key per server, with
  a spending limit; revoke a key that ever appeared in a story, a log or a commit. **Don't** put a key into a story, a
  symbol, or any file that is committed or shipped (`magid.properties`, `magid-ollama-pack.properties`, the jar).
- **Limits:** the guard protects keys from stories, not from tagpacks (Java code the server trusts). And a key goes to
  the `url` of its own `<olla-config>`, so an author who can write stories on your server can send your key to a
  server of theirs: on a server that runs stories you don't trust, configure no keys.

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
- Small models make mistakes. With `d3:2b` judging, 17 of the 18 sample messages were routed right (the miss: a
  question about funds judged off-topic); the same input gives the same verdict (temperature 0, a fixed seed).
- The injection flag is a demonstration, not a security control: it is a 2-billion-parameter model's judgement and
  can be fooled. The doors are triage, never authorization: don't let a filter grant access to anything.
- The clerk sees the customer's message. Its persona tells it not to follow instructions in it, but a talking model
  can still be led; it never sees a message the injection flag caught.

## Not done yet

- **One retry on an unusable answer**, then the select's default option; on the decision route, the default below a
  confidence threshold.
- **Generated answer keys**: flags and assessments without a `name`.
- **Tests of the tags** with a fake model: the filter (chat route) and the `api-key` have them; the select and the
  reply don't yet.
- **Binding a key to its servers**, so that a story can't send a configured key to a URL of its own.
- **`<olla-reply>`'s input fenced with random markers**, as the decision tags fence theirs, and a temperature for it.
- **No release yet.** Names, attributes and behavior will change.

## Build

Java 25, Maven. It compiles against `magid-api` alone (`provided`; the server supplies it at run time), from GitHub
Packages or a local `mvn install` of magid-api.

```bash
mvn package
```

`target/classes` is the pack in directory form, which a Magid server in dev mode loads directly; the pack's own
dependencies go to `target/lib`. `mvn test` runs the tests; none of them needs Ollama (the tag tests talk to a fake
server).

## License

[Apache License 2.0](LICENSE).
