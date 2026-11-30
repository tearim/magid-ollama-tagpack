# magid-ollama-tagpack

**Work in progress, developed in the open.** A tagpack for Magid, an interactive-narrative engine: tags that let a
MagidML story talk to LLMs served by [Ollama](https://ollama.com) (through [langchain4j](https://github.com/langchain4j/langchain4j)).
A story can let a character answer in its own voice, or let a model judge what the player typed and branch on it.

Prefix `olla`. Tags compile against [magid-api](https://github.com/tearim/magid-api), the engine's public contract,
like every Magid tagpack (the first one: [magid-module-math](https://github.com/tearim/magid-module-math)).

## How it is written

An LLM pack, but **mostly written by hand**: the design and the code are the author's. An AI coding agent (Claude
Code) refactored parts of it, wrote much of the Javadoc and helped with the design discussions; the engine-side work
the pack needed (streamed texts, pack resources, the caller stash) was done the same way. The commit history shows
the pack as it grows, mistakes included.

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
  flags and assessments on the way. The answer is constrained by a JSON schema (temperature 0, fixed seed); the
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

Tags: `<olla-config>`, `<olla-persona>` (the persona a model speaks as), `<olla-reply>`, `<olla-select>` with
`<olla-rule>`, `<olla-option>`, `<olla-flag>`, `<olla-assess>`, and `<olla-reset-model-info>`.

## Not done yet

- **Local models only.** The pack talks to an Ollama server by URL, with no authentication. API keys from the
  environment, for hosted models, come next.
- **`<olla-select>`:** checking the answer against the schema, one retry, then the default option.
- **More decision tags** are being designed (a free decision, a filter, a text alongside a decision).
- **Tests of the tags** with a fake model; today only the helpers and the stream handler are tested.
- **No release yet.** Names, attributes and behavior will change.

## Build

Java 25, Maven. It compiles against `magid-api` alone (`provided`; the server supplies it at run time), from GitHub
Packages or a local `mvn install` of magid-api.

```bash
mvn package
```

`target/classes` is the pack in directory form, which a Magid server in dev mode loads directly; the pack's own
dependencies go to `target/lib`. You need a running Ollama server with the models your story names.

## License

[Apache License 2.0](LICENSE).
