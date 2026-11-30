# magid-ollama-tagpack

**Work in progress, developed in the open.** A tagpack for [Magid](https://github.com/tearim/magid-api), an
interactive-narrative engine: tags that let a MagidML story talk to a local LLM through [Ollama](https://ollama.com)
(via langchain4j).

Prefix `olla`. Tags so far:

- `<olla-config>`: a model, its server and timeout; checks at config time that the server has the model.
- `<olla-persona>`: the persona a model speaks as.
- `<olla-reply>`: the model's reply, streamed to the player word by word (or not: `stream="no"`), with a `warm-up`
  text and a `fallback` when the model fails.
- `<olla-reset-model-info>`: forget what is known about a model's server.
- `<olla-select>`: the first *decision* tag. The model picks one of the author's options for the player's input, and
  sets flags and numeric assessments along the way; the answer is constrained by a JSON schema. Works end to end;
  validation and a retry are next.

More decision tags are being designed. Expect the code, names and attributes to change.

## Build

Java 25, Maven. It compiles against `magid-api` alone (`provided`; the server supplies it), from GitHub Packages or a
local `mvn install` of [magid-api](https://github.com/tearim/magid-api).

```bash
mvn package
```

`target/classes` is the pack in directory form, which a Magid server in dev mode can load directly; the pack's own
dependencies go to `target/lib`.
