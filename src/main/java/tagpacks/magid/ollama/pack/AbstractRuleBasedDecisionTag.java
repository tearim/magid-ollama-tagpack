package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.zarterstein.magid.api.packs.PluginResources;
import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.ScaleQuestion;
import dev.langchain4j.model.decision.request.YesNoQuestion;
import dev.langchain4j.model.decision.response.ChoiceAnswer;
import dev.langchain4j.model.decision.response.DecisionAnswer;
import dev.langchain4j.model.decision.response.ScaleAnswer;
import dev.langchain4j.model.decision.response.YesNoAnswer;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaChatRequestParameters;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.zarterstein.magid.api.tags.AttributeRequired.SOMETIMES;
import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.DECIMAL;
import static com.zarterstein.magid.api.tags.AttributeType.ONE_OF;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * What the pack's decision tags share ({@code <olla-select>}: {@link SelectTag}; {@code <olla-filter>}:
 * {@link FilterTag}): a model judges an input by the author's rule, and its answers go into symbols.
 * <pre>{@code
 * <olla-filter input="{user.answer}" model-id="judge" time-receiver="$ms">
 *     <olla-rule>You triage messages sent to a bank's support desk.</olla-rule>
 *     ...the tag's own children...
 *     <olla-flag   name="urgent" when="they are in a hurry" receiver="$urgent"/>
 *     <olla-assess name="anger"  ask="how angry are they?" min="0" max="10" receiver="$anger"/>
 *     <olla-assess name="topic"  ask="what is it about?" one-of="cards, loans, other" receiver="$topic"/>
 * </olla-filter>
 * }</pre>
 * <p><b>Attributes of every decision tag</b></p>
 * <ul>
 *   <li>{@code input}: the text to judge, usually what the player typed;</li>
 *   <li>{@code rule}: what the model is to decide, in plain words; or an {@code <olla-rule>} child with the same text.
 *   One of the two, not both;</li>
 *   <li>{@code model-id}: the {@code id} of an {@code <olla-cfg>}; without it, the default model. A model that was
 *   never configured, one the server doesn't have, or a server that can't be reached stops the story;</li>
 *   <li>{@code time-receiver}: a symbol that gets the call's time in milliseconds;</li>
 *   <li>{@code debug-info="yes"}: on a dev server, logs the request, the call's time and the model's raw answer;
 *   {@code debug-receiver} names a symbol that gets the time and the raw answer.</li>
 * </ul>
 * <p><b>Children of every decision tag</b></p>
 * <ul>
 *   <li>{@code <olla-flag name="…" when="…" receiver="…"/>}: a yes/no question beside the main one; the symbol gets
 *   {@code true} or {@code false};</li>
 *   <li>{@code <olla-assess name="…" ask="…" receiver="…"/>} with {@code min} and {@code max}
 *   ({@code type="int"}, the default, or {@code "float"}): the symbol gets a number in that range; with
 *   {@code one-of="a, b, c"} instead: one of those values.</li>
 * </ul>
 * <p>
 * Names are unique within a tag. A decision tag runs once, in an action or {@code <on-entry>}, not in a description.
 * The answers are written all or nothing: if one of them can't be used, no symbol is written.
 * </p>
 * <p>
 * <b>For a subclass:</b> the base class reads and checks the model, the rule, the flags and the assessments, builds
 * the prompt, the schema and the request, and asks the model. A subclass passes its own parts to each step: its
 * checks, its children, its schema properties and its prompt slots. A chat model answers into a JSON schema; a model
 * with Ollama's {@code decision} capability gets a decision request instead.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author Refactoring: Claude Code (agentic refactoring: the tag's own parts passed to each step; methods instead of
 *         lambda fields)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidAttribute(name = "input", required = YES, description = "The text the model judges, usually what the player typed")
@MagidAttribute(name = "rule", required = SOMETIMES,
                description = "What the model decides, in plain words; or an <olla-rule> inside the tag, not both")
@MagidAttribute(name = "model-id", refersTo = "model",
                description = "The id of the <olla-cfg> whose model decides; without it, the default model")
@MagidAttribute(name = "time-receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets how long the model took, in milliseconds")
@MagidAttribute(name = "debug-info", type = SWITCH, defaultValue = "no",
                description = "On a dev server: log the request, the time and the model's answer")
@MagidAttribute(name = "debug-receiver", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "With debug-info, on a dev server: a symbol that gets the time and the model's answer")
@MagidAttribute(name = "name", on = "flag", required = YES,
                description = "The flag's name, its own within the tag")
@MagidAttribute(name = "when", on = "flag", required = YES, description = "When the flag is true, in plain words")
@MagidAttribute(name = "receiver", on = "flag", required = YES, refersTo = StoryNames.SYMBOL, use = WRITES,
                evaluated = false, description = "The symbol that gets true or false")
@MagidAttribute(name = "name", on = "assess", required = YES,
                description = "The assessment's name, its own within the tag")
@MagidAttribute(name = "ask", on = "assess", required = YES, description = "The question the model answers")
@MagidAttribute(name = "receiver", on = "assess", required = YES, refersTo = StoryNames.SYMBOL, use = WRITES,
                evaluated = false, description = "The symbol that gets the answer")
@MagidAttribute(name = "one-of", on = "assess", required = SOMETIMES, separator = ",",
                description = "The answers allowed, at least two; without it, min and max")
@MagidAttribute(name = "min", on = "assess", required = SOMETIMES, type = DECIMAL,
                description = "Without one-of: the lowest number the answer may be")
@MagidAttribute(name = "max", on = "assess", required = SOMETIMES, type = DECIMAL,
                description = "Without one-of: the highest number the answer may be, above min")
@MagidAttribute(name = "type", on = "assess", type = ONE_OF, values = {"int", "float"}, defaultValue = "int",
                description = "With min and max: a whole number, or any number")
public abstract class AbstractRuleBasedDecisionTag extends MagidTag {

    protected static final Logger logger = Logger.getLogger(AbstractRuleBasedDecisionTag.class.getName());

    // ─── what the steps of process() hand on to each other (a new instance per use: TagProcessorFactory) ──

    /** The model's id ({@code model-id}; empty for the default model) and its name on the server. */
    protected String modelId;
    protected String modelName;

    /** The author's rule: the {@code rule} attribute or the {@code <olla-rule>} child. */
    protected String rule = "";
    /** Each option's value and when it fits, in the author's order. Select's own; here until updateSymbols moves. */
    protected final Map<String, String> options = new LinkedHashMap<>();
    /** Each flag's name and when it is true; each flag's name and receiver. */
    protected final Map<String, String> flags = new LinkedHashMap<>();
    protected final Map<String, String> flagSymbolTargets = new HashMap<>();
    /** Each assessment's name and its line in the prompt; what it allows; its part of the schema. */
    protected final Map<String, String> assessments = new LinkedHashMap<>();
    protected final Map<String, Assessment> assessmentSpecs = new LinkedHashMap<>();
    protected final Map<String, JsonSchemaElement> assessmentSchemas = new LinkedHashMap<>();
    /** The answer's keys, in order: {@code category}, the flags, the assessments. */
    protected final List<String> keys = new ArrayList<>();

    public static final String DECISION = "decision";
    public static final String CHAT = "chat";
    public static final String FAIL_THIS_TAG = "fail";

    protected String callModelAs;

    /** The model and the request for it. */
    protected OllamaChatModel ollamaChatModel;
    protected ChatRequest request;

    protected static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)          // {"category":"a","category":"b"} is invalid
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)        // {"…"} followed by junk is invalid
            .build();

    /** A slot in a prompt template: {@code %%NAME%%}. */
    protected static final Pattern SLOT = Pattern.compile("%%([A-Z_]+)%%");
    protected static final SecureRandom RANDOM = new SecureRandom();
    /** The prompt file of the user turn, which only wraps the input. */
    protected static final String INPUT_PROMPT_KEY = "prompts/user-input.txt";
    /** A decision is a few tokens: Ollama's {@code num_predict}. */
    protected static final int MAX_ANSWER_TOKENS = 256;
    protected static final String DEFAULT_INPUT_PROMPT = """
            <<<INPUT %%NONCE%%
            %%INPUT%%
            INPUT %%NONCE%%>>>""";

    protected String systemMessage;
    protected String userMessage;
    /** The answer's shape ({@link #buildChatSchema}), sent as Ollama's {@code format}. */
    protected JsonObjectSchema.Builder querySchema;

    /**
     * What an {@code <olla-assess>} asks for, and where its answer goes.
     *
     * @param receiver the symbol the answer goes into
     * @param type     {@code int}, {@code float} or {@code one-of}
     * @param min      the smallest number allowed ({@code int}, {@code float})
     * @param max      the largest number allowed ({@code int}, {@code float})
     * @param values   the values allowed ({@code one-of})
     */
    protected record Assessment(String receiver, String type, double min, double max, List<String> values) {}

    /** @return the key of a prompt file of this tag, e.g. {@code prompts/select.<name>.prompt.txt} */
    protected abstract String qualifiedNameOf(String name);

    /** @return the system prompt used when the pack has no prompt file for this tag */
    protected abstract String builtInPrompt();

    /** A model's name as a key part: {@code :} → {@code __}, {@code /} → {@code --}. */
    protected static String keyPartOf(String modelName) {
        return modelName.replace(":", "__").replace("/", "--");
    }

    protected String evaluated(TagElement el, String attrName) {
        String result = el.attribute(attrName);
        return tagContext.evaluator().evaluate(result);
    }


    /**
     * Where the tag stands and which model it asks: in an action, past the tag's own checks, a usable model.
     * Sets {@link #modelId}, {@link #modelName}.
     * <p>
     * A decision tag fails without a usable model, where {@code <olla-reply>} shows its fallback: a reply is a
     * decoration, but a decision routes the story, and an author who expects one must not get a branch nobody chose.
     * A usable model that misses (a timeout, an unusable answer) is another matter: the tag's {@code fallback}.
     * </p>
     *
     * @param tagChecks the tag's own checks of its element (e.g. select's {@code receiver}), run before the model's
     * @throws TagException in a narration block, for a failed check of the tag's, without a configured model, or if
     *                      the model is missing on its server or can't be used ({@code NOT_FOUND},
     *                      {@code GENERIC_ERROR})
     */
    protected void prerequisites(TagElement element, String context, List<Consumer<TagElement>> tagChecks) {

        // A guard, not the author's usual error: the executor runs only TEXT_GENERATOR tags in a narration block, so a
        // decision tag there is skipped (with the engine's warning) before process() is called. This holds if that
        // ever changes.
        if ( tagContext.hasProcessingType(context, SemanticType.NARRATION_BLOCK)){
            throw new TagException("`" + element.name() + "` decides once, so it belongs in an action or "
                    + "<on-entry>, not in a <" + context + ">", element);
        }
        for (Consumer<TagElement> check : tagChecks) {
            check.accept(element);
        }

        modelId = getAttributeAsString("model-id");
        rule = getAttributeAsString("rule");
        Constants.ModelStatus status = Utilities.requireModelStatus(tagContext, element, modelId);
        switch (status) {
            case NOT_FOUND, GENERIC_ERROR: {
                // unlike <olla-reply>: without a usable model there is no decision, and no fallback stands in for one
                throw new TagException("`" + element.name() + "` can't decide: model `"
                        + (modelId.isEmpty() ? "(the default)" : modelId) + "` is " + status
                        + (status == Constants.ModelStatus.NOT_FOUND ? " on its server" : ", it can't be used")
                        + "; a decision routes the story, so it doesn't go on without one", element);
            }
        }
        modelName = Utilities.getModelName(tagContext,  modelId);
    }

    protected void determineModelType() {
        try {
            Constants.ModelStatus status = Constants.ModelStatus.valueOf(Utilities.getModelAttribute(tagContext, modelId, Constants.STATUS_ATTR));
            callModelAs = switch (status) {
                case OK, OK_STREAMING -> CHAT;
                case DECISION_ONLY, OK_STREAMING_AND_DECISION -> DECISION;
                default -> FAIL_THIS_TAG;
            };
        } catch (Exception e) {
            throw new TagException("Generic error in " + element.name(), element);
        }

    }

    protected String getPromptText(String ofModelName) {
        PluginResources resources = tagContext.pluginResources();
        if (ofModelName != null && !ofModelName.isEmpty()) {
            // the exact model, e.g. select.qwen2.5__3b.prompt.txt
            String exact = qualifiedNameOf(keyPartOf(ofModelName));
            if (PluginResources.isValidKey(exact) && resources.exists(exact)) {
                return resources.text(exact).orElseThrow();
            }
            // any tag of it, e.g. select.qwen2.5.prompt.txt
            if (ofModelName.contains(":")) {
                String family = qualifiedNameOf(keyPartOf(ofModelName.substring(0, ofModelName.indexOf(":"))));
                if (PluginResources.isValidKey(family) && resources.exists(family)) {
                    return resources.text(family).orElseThrow();
                }
            }
        }
        return resources.text(qualifiedNameOf("default")).orElse(builtInPrompt());
    }

    /**
     * The prefix the story uses for the pack, e.g. {@code olla-}, read from the bound element: so not before
     * {@code bind} (a field initialised with it fails while the tag is constructed).
     */
    protected String prefix() {
        String name = element.name();
        return name.substring(0, name.length() - element.localName().length());
    }

    /** 8 hex characters, new for every call. */
    protected static String newNonce() {
        byte[] bytes = new byte[4];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * Fills a template's slots in one pass, so a value that contains {@code %%RULE%%} stays text.
     *
     * @throws TagException for a slot the map doesn't have
     */
    protected String fill(String template, Map<String, String> slots) {
        Matcher m = SLOT.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String value = slots.get(m.group(1));
            if (value == null) {
                throw new TagException("`" + element.name() + "`: the prompt template has an unknown slot `%%"
                        + m.group(1) + "%%`", element);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    protected void throwOnMissingAttrs(TagElement el, List<String> neededAttrs) {
        StringBuilder problems = new StringBuilder();
        for ( String neededAttr : neededAttrs ) {
            if ( !el.hasAttribute(neededAttr) ) {
                problems.append("-`").append(neededAttr).append("` attribute is missing\n");
            }
        }
        if (!problems.isEmpty()) {
            throw new  TagException("There was a problem with `" + el.name()+ "` tag: " + problems, el);
        }

    }

    /**
     * Reads the model's answer and, if every value in it is valid, writes them to their receivers: the category to the
     * tag's {@code receiver}, each flag and assessment to its own. All or nothing: an
     * invalid answer writes nothing.
     *
     * @param raw         the model's answer, a JSON object; {@code null} if there was none
     * @param receiver    the symbol for the category
     * @param categories  the options' values
     * @param flags       each flag's name and receiver
     * @param assessments each assessment's name and what it allows
     * @return whether the answer was valid and written
     */
    protected boolean updateSymbols(String raw, String receiver, Set<String> categories, Map<String, String> flags,
                                  Map<String, Assessment> assessments) {
        JsonNode answer = parsedAnswer(raw, 1 + flags.size() + assessments.size());
        if (answer == null) return false;

        Map<String, Object> values = new LinkedHashMap<>();             // receiver -> value, written at the end
        JsonNode category = answer.get("category");
        if (category == null || !category.isTextual() || !categories.contains(category.asText())) {
            return invalid("`category` is not one of " + categories);
        }
        values.put(receiver, category.asText());

        if (!readFlagsAndAssessments(answer, flags, assessments, values)) return false;
        values.forEach((symbol, value) -> tagContext.symbols().set(symbol, value));
        return true;
    }

    /**
     * The model's answer as a JSON object with as many keys as the tag asked for; {@code null} (and the reason logged)
     * if it isn't one.
     *
     * @param raw  the model's answer; {@code null} if there was none
     * @param keys how many keys the answer must have: the tag's own, the flags' and the assessments'
     */
    protected JsonNode parsedAnswer(String raw, int keys) {
        JsonNode answer;
        try {
            answer = JSON.readTree(raw == null ? "" : raw);
        } catch (JsonProcessingException e) {
            invalid("not JSON: " + e.getOriginalMessage());              // cut off or not JSON
            return null;
        }
        if (answer == null || !answer.isObject()) {
            invalid("not a JSON object");
            return null;
        }
        if (answer.size() != keys) {
            invalid("wrong number of keys");
            return null;
        }
        return answer;
    }

    /**
     * Checks the flags' and the assessments' values in a chat answer and puts each into {@code values} under its
     * receiver; writes nothing.
     *
     * @param answer      the answer ({@link #parsedAnswer})
     * @param flags       each flag's name and receiver
     * @param assessments each assessment's name and what it allows
     * @param values      receiver → value, filled here
     * @return whether every value was valid (if not, the reason is logged)
     */
    protected boolean readFlagsAndAssessments(JsonNode answer, Map<String, String> flags,
                                              Map<String, Assessment> assessments, Map<String, Object> values) {
        for (Map.Entry<String, String> flag : flags.entrySet()) {
            JsonNode value = answer.get(flag.getKey());
            if (value == null || !value.isBoolean()) return invalid("flag `" + flag.getKey() + "` is not true/false");
            values.put(flag.getValue(), value.booleanValue());
        }

        for (Map.Entry<String, Assessment> entry : assessments.entrySet()) {
            String name = entry.getKey();
            Assessment spec = entry.getValue();
            JsonNode value = answer.get(name);
            if (value == null) return invalid("assessment `" + name + "` is missing");
            switch (spec.type()) {
                case "one-of" -> {
                    if (!value.isTextual() || !spec.values().contains(value.asText())) {
                        return invalid("assessment `" + name + "` is not one of " + spec.values());
                    }
                    values.put(spec.receiver(), value.asText());
                }
                case "int" -> {
                    if (!value.isIntegralNumber() || value.asLong() < spec.min() || value.asLong() > spec.max()) {
                        return invalid("assessment `" + name + "` is not a whole number from " + (long) spec.min()
                                + " to " + (long) spec.max());
                    }
                    values.put(spec.receiver(), value.asLong());
                }
                default -> {                                                 // float
                    if (!value.isNumber() || value.asDouble() < spec.min() || value.asDouble() > spec.max()) {
                        return invalid("assessment `" + name + "` is not a number from " + spec.min()
                                + " to " + spec.max());
                    }
                    values.put(spec.receiver(), value.asDouble());
                }
            }
        }
        return true;
    }

    /**
     * Adds the flags (yes/no questions) and the assessments to a decision request: a range is a scale whose levels
     * are numbers from min to max ({@link #scaleLevels}); one-of has no order, so it is a choice, not a scale.
     */
    protected void addFlagAndAssessmentQuestions(DecisionRequest.Builder request) {
        for ( Map.Entry<String, String> entry:  assessments.entrySet() ) {
            Assessment spec = assessmentSpecs.get(entry.getKey());
            if ( spec.type().equals("one-of") ) {
                request.question(entry.getKey(), ChoiceQuestion.from(entry.getValue(), spec.values()));
            } else {
                request.question(entry.getKey(), ScaleQuestion.from(entry.getValue(), scaleLevels(spec)));
            }
        }
        // the flags: yes when the criterion holds
        for ( Map.Entry<String, String> entry:  flags.entrySet() ) {
            request.question(entry.getKey(), YesNoQuestion.from(entry.getValue()));
        }
    }

    /**
     * Reads a decision model's answer to a flag or an assessment ({@link #addFlagAndAssessmentQuestions}) into
     * {@code values} under its receiver; writes nothing.
     *
     * @return {@code false} if {@code name} is no flag or assessment, or the answer is of the wrong kind
     */
    protected boolean readFlagOrAssessmentAnswer(String name, DecisionAnswer answer, Map<String, Object> values) {
        Assessment spec = assessmentSpecs.get(name);
        if ( flags.containsKey(name) && answer instanceof YesNoAnswer yesNo ) {
            values.put(flagSymbolTargets.get(name), yesNo.isYes(YES_THRESHOLD));
        } else if ( spec != null && spec.type().equals("one-of") && answer instanceof ChoiceAnswer choice ) {
            values.put(spec.receiver(), choice.value());
        } else if ( spec != null && !spec.type().equals("one-of") && answer instanceof ScaleAnswer scale ) {
            values.put(spec.receiver(), scaleValue(spec, scale.mean()));
        } else {
            return false;
        }
        return true;
    }

    /** Logs why an answer is invalid. @return {@code false}, for {@code return invalid(…)} */
    protected boolean invalid(String why) {
        logger.warning("`" + element.name() + "`: invalid answer, nothing written: " + why);
        return false;
    }

    /**
     * A flag's or an assessment's name, checked: not empty, not {@code category}, and not used by another flag or
     * assessment of this tag (the names are the answer's keys).
     */
    protected String checkedName(TagElement el, Map<String, String> flags, Map<String, String> assessments) {
        String name = evaluated(el, "name").strip();
        if (name.isEmpty() || name.equals("category") || flags.containsKey(name) || assessments.containsKey(name)) {
            throw new BadTagAttributeException(el, "name",
                    "a name of its own: not empty, not `category`, not another flag's or assessment's");
        }
        return name;
    }

    /** An attribute as a number: a whole number for {@code int}. */
    protected double numberOf(TagElement el, String attr, String type) {
        String text = evaluated(el, attr).strip();
        try {
            return type.equals("int") ? Long.parseLong(text) : Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new BadTagAttributeException(el, attr, type.equals("int") ? "a whole number" : "a number");
        }
    }

    /**
     * Whether to give debug info: {@code debug-info} is on (Magid's yes/no rule, {@link TagContext#isEnabled(String)}) and
     * this is a dev server ({@link TagContext#isDevMode()}). The debug text (how long the model took, its answer as it
     * came, and a failure) is logged, and put into {@code debug-receiver} if the tag has one.
     *
     * @return {@code true} if debug info is on
     */
    protected boolean isDebugOn(TagElement element) {
        if (!tagContext.isEnabled(evaluated(element, "debug-info").strip())) return false;
        if (!tagContext.isDevMode()) {
            logger.info("`" + element.name() + "`: `debug-info` and `debug-receiver` work on a dev server only; ignored");
            return false;
        }
        return true;
    }
    protected String flagsText(Map<String, String> options) {
        StringBuilder sb = new StringBuilder();
        sb.append("FLAG NAMES ARE GIVEN AS ``flagname``.\n");
        for ( Map.Entry<String, String> entry : options.entrySet()) {
            sb.append("``").append( entry.getKey()).append("`` SET THIS TO 'TRUE' WHEN YOU THINK THIS APPLIES TO THE MESSAGE BY THE AUTHOR'S RULE PROVIDED AND: ").append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }

    protected String assessText(Map<String, String> options) {
        StringBuilder sb = new StringBuilder();
        sb.append("ASSESSMENT VAR NAMES ARE GIVEN AS ``varname``.\n");
        for ( Map.Entry<String, String> entry : options.entrySet()) {
            sb.append("``").append( entry.getKey()).append("``: ").append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }

    /**
     * Builds the answer's schema ({@link #querySchema}): the tag's own properties first, then the flags (booleans)
     * and the assessments; every key in {@link #keys} is required, no other key allowed.
     *
     * @param tagProperties the tag's own properties (e.g. select's {@code category}), added in this order
     */
    protected void buildChatSchema(List<Consumer<JsonObjectSchema.Builder>> tagProperties) {
        querySchema = JsonObjectSchema.builder();
        for (Consumer<JsonObjectSchema.Builder> property : tagProperties) {
            property.accept(querySchema);
        }
        flags.forEach(querySchema::addBooleanProperty);
        assessmentSchemas.forEach(querySchema::addProperty);
        querySchema.required(keys).additionalProperties(false);
    }

    /**
     * Builds the two messages: the system turn from the tag's prompt file ({@link #getPromptText}) with its slots
     * filled, and the user turn with the input between the nonce's markers. Sets {@link #systemMessage},
     * {@link #userMessage}.
     *
     * @param tagSlots the tag's own slots (e.g. select's {@code CATEGORIES}, {@code FALLBACK}); the common ones are
     *                 {@code NONCE}, {@code RULE}, {@code FLAGS}, {@code ASSESSMENTS} and {@code KEYS}
     * @throws TagException if a slot of the tag's has a common slot's name, or the template has an unknown slot
     */
    protected void buildChatMessages(Map<String, String> tagSlots) {
        String nonce = newNonce();
        Map<String, String> slots = new HashMap<>(Map.of(
                "NONCE", nonce,
                "RULE", rule,
                "FLAGS", flags.isEmpty() ? "(none)" : flagsText(flags),
                "ASSESSMENTS", assessments.isEmpty() ? "(none)" : assessText(assessments),
                "KEYS", String.join(", ", keys)));
        tagSlots.forEach((slot, value) -> {
            if (slots.putIfAbsent(slot, value) != null) {
                throw new TagException("`" + element.name() + "`: the slot `%%" + slot + "%%` is a common one", element);
            }
        });
        systemMessage = fill(getPromptText(modelName), slots);
        // the player's text goes into the user turn only, between the nonce's markers
        userMessage = fill(tagContext.pluginResources().text(INPUT_PROMPT_KEY).orElse(DEFAULT_INPUT_PROMPT),
                Map.of("NONCE", nonce, "INPUT", getAttributeAsString("input")));
    }

    /**
     * Finds the model and builds the request: the two messages, the schema, a cold and short decoding
     *. Sets {@link #ollamaChatModel}, {@link #request}. Asks nothing.
     *
     * @throws TagException if the model isn't where {@code <olla-cfg>} keeps it ({@link Utilities#noModelConfigured})
     */
    protected void buildChatRequest() {
        ollamaChatModel = Utilities.getModel(tagContext, modelId);
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new SystemMessage(systemMessage));
        messages.add(new UserMessage(userMessage));

        request = ChatRequest.builder()
                .messages(messages)
                .parameters(OllamaChatRequestParameters.builder()
                        .temperature(0.0)
                        .seed(0)
                        .maxOutputTokens(MAX_ANSWER_TOKENS)
                        // a thinking model spends the whole budget thinking, and `content` stays empty
                        .think(false)
                        .responseFormat(ResponseFormat.builder()
                                .type(ResponseFormatType.JSON)
                                .jsonSchema(JsonSchema.builder().name("decision").rootElement(querySchema.build()).build())
                                .build())
                        .build())
                .build();
        if ( ollamaChatModel == null ) {
            throw Utilities.noModelConfigured(element, modelId);
        }
    }
    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return false;
    }


    protected void determineRule(TagElement el) {
        if ( !rule.isEmpty()) {
            throw new TagException("Two (or more) rules found for` " + element.name() + "`: it should be either an `rule` attribute or <"  + prefix() + "rule> child tag. One rule per one LLM API call, please.", element);
        }
        String elementRule = el.text().strip();
        elementRule = tagContext.evaluator().evaluate(elementRule);
        if ( elementRule.isEmpty()) {
            throw new TagException("Empty rule found for `" + element.name() + "`.", element);
        }
        rule = elementRule;
    }


    /** Reads the rule child: its text is the rule. */
    protected void readRuleChild(TagElement el) {
        rule = el.text();
    }

    protected void requireRule() {
        if ( rule.isEmpty() ) {
            throw new TagException("No rule found for `" + element.name() + "`: it should be either a `rule` attribute or <" + prefix() + "rule> child tag.", element);
        }
    }

    /** Reads an {@code <olla-flag>}: its name, when it is true, its receiver. */
    protected void readFlag(TagElement el) {
        throwOnMissingAttrs(el, List.of("name", "when", "receiver"));
        String name = checkedName(el, flags, assessments);
        flags.put(name, evaluated(el, "when"));
        flagSymbolTargets.put(name, el.attribute("receiver"));
    }

    /** Reads an {@code <olla-assess>}: its name, its question, what it allows (prompt line, schema), its receiver. */
    protected void readAssessment(TagElement el) {
        throwOnMissingAttrs(el, List.of("name", "receiver", "ask"));
        String name = checkedName(el, flags, assessments);
        String ask = evaluated(el, "ask");
        if ( el.hasAttribute("one-of")) {
            String oneOf = evaluated(el, "one-of");
            List<String> values = Arrays.stream(oneOf.split(",")).map(String::strip)
                    .filter(v -> !v.isEmpty()).toList();
            if ( values.size() < 2) {
                throw new BadTagAttributeException(el, "one-of", "a comma-separated list of values");
            }
            assessments.put(name, ask + " (exactly one of: " + String.join(", ", values) + ")");
            assessmentSchemas.put(name, JsonEnumSchema.builder().enumValues(values).build());
            assessmentSpecs.put(name, new Assessment(el.attribute("receiver"), "one-of", 0, 0, values));
        } else {
            throwOnMissingAttrs(el, List.of("min", "max"));
            String type = el.hasAttribute("type") ? evaluated(el, "type").strip().toLowerCase() : "int";
            if (!type.equals("int") && !type.equals("float")) {
                throw new BadTagAttributeException(el, "type", "`int` or `float`");
            }
            double min = numberOf(el, "min", type);
            double max = numberOf(el, "max", type);
            if (min > max) {
                throw new BadTagAttributeException(el, "max", "`max` is smaller than `min`");
            } else {
                if ( min == max ) {
                    throw new BadTagAttributeException(el, "max", "`max` is equal to `min`");
                }
            }
            String range = "from " + evaluated(el, "min") + " to " + evaluated(el, "max");
            assessments.put(name, ask + " (" + (type.equals("int") ? "a whole number " : "a number ") + range + ")");
            // langchain4j's number schemas have no minimum/maximum: the range goes into the description
            // and is checked in updateSymbols
            assessmentSchemas.put(name, type.equals("float")
                    ? JsonNumberSchema.builder().description(range).build()
                    : JsonIntegerSchema.builder().description(range).build());
            assessmentSpecs.put(name, new Assessment(el.attribute("receiver"), type, min, max, List.of()));
        }
    }

    /**
     * How many levels a ranged assessment's scale has on a decision model ({@link #scaleLevels}). A decision model
     * answers a scale with a probability per level and their mean (0 … levels−1), not with a number of the range.
     * To tune with {@code content/ollama-test}: more levels, a finer answer, but more for a small model to tell apart.
     */
    protected static final int SCALE_LEVELS = 5;

    /**
     * The levels of a ranged assessment ({@code int}, {@code float}) as a decision model's scale: {@link #SCALE_LEVELS}
     * numbers spread evenly from {@code min} to {@code max}, lowest first; for {@code int} rounded half up, and a level
     * that rounds to the one before it is left out ({@code min="1" max="3"}: 1, 2, 3). The arithmetic is decimal
     * ({@link BigDecimal}), so the model reads {@code 0.15}, not {@code 0.15000000000000002}: {@code min} and
     * {@code max} enter as their shortest decimal form ({@link BigDecimal#valueOf(double)}), the steps are divided
     * with 16 significant digits ({@link MathContext#DECIMAL64}), and trailing zeros go ({@code 0.50} → {@code 0.5},
     * {@code 0.0} → {@code 0}). The answer is read back with this same list: its mean, an index between two levels,
     * is between their numbers.
     *
     * @param spec a ranged assessment ({@code min} below {@code max}: {@link #readAssessment})
     * @return the levels, as their numbers' text
     */
    protected static List<String> scaleLevels(Assessment spec) {
        BigDecimal min = BigDecimal.valueOf(spec.min());
        BigDecimal step = BigDecimal.valueOf(spec.max()).subtract(min)
                .divide(BigDecimal.valueOf(SCALE_LEVELS - 1), MathContext.DECIMAL64);
        List<String> levels = new ArrayList<>();
        for (int i = 0; i < SCALE_LEVELS; i++) {
            BigDecimal value = min.add(step.multiply(BigDecimal.valueOf(i)));
            if (spec.type().equals("int")) value = value.setScale(0, RoundingMode.HALF_UP);
            String level = value.stripTrailingZeros().toPlainString();
            if (!levels.contains(level)) levels.add(level);
        }
        return levels;
    }

    /**
     * A decision model's answer to a ranged assessment ({@link #scaleLevels}) as a number of the range: the mean, an
     * index between two levels (0 … levels−1), is put between those levels' numbers; so an uneven list ({@code int}
     * 1..2: levels 1, 2) maps right too. Kept within {@code min}…{@code max}.
     *
     * @param spec a ranged assessment
     * @param mean the scale answer's mean
     * @return a whole number ({@code Long}) for {@code int}, else a {@code Double}
     */
    protected static Number scaleValue(Assessment spec, double mean) {
        List<String> levels = scaleLevels(spec);
        double index = Math.max(0, Math.min(levels.size() - 1, mean));
        int below = (int) Math.floor(index);
        int above = Math.min(below + 1, levels.size() - 1);
        double low = Double.parseDouble(levels.get(below));
        double high = Double.parseDouble(levels.get(above));
        double value = Math.max(spec.min(), Math.min(spec.max(), low + (high - low) * (index - below)));
        return spec.type().equals("int") ? (Number) Math.round(value) : (Number) value;
    }

    /**
     * When a decision model's yes/no answer counts as yes: its probability of yes, at least this. Fixed in the pack,
     * never an author's attribute (as the decoding settings).
     */
    protected static final double YES_THRESHOLD = 0.5;

    /** Adds the flags' and the assessments' keys, after the tag's own. */
    protected void addFlagAndAssessmentKeys() {
        keys.addAll(flags.keySet());
        keys.addAll(assessments.keySet());
    }

    /**
     * Reads the children and checks them, building what the prompt and the schema need: the flags and the
     * assessments (read here for every tag) with their receivers and schemas, the tag's own children, and
     * {@link #keys}: the tag's keys first, then the flags' and the assessments'.
     *
     * @param tagChildren the tag's own children by their full name (e.g. {@code olla-option}), and how to read each
     * @param tagChecks   run after the children are read, before the flags' and assessments' keys are added: the
     *                    tag's checks of its children, and its own keys
     * @throws TagException for a child the tag doesn't take, a missing or bad attribute of a child, or a failed
     *                      check of the tag's
     */
    protected void validateAndFillFlagsAndAssessments(TagElement element, Map<String, Consumer<TagElement>> tagChildren,
                                                      List<Runnable> tagChecks) {
        Map<String, Consumer<TagElement>> readers = new HashMap<>(tagChildren);
        readers.put(prefix() + "flag", this::readFlag);
        readers.put(prefix() + "assess", this::readAssessment);
        for ( TagNode child : element.children() ) {
            if ( child instanceof TagElement el ) {
                Consumer<TagElement> reader = readers.get(el.name());
                if ( reader == null ) {
                    // a typo (<olla-optoin>) or a tag that has no place here would be dropped without a word
                    throw new TagException("`" + element.name() + "` doesn't take a <" + el.name() + ">; its children are "
                            + String.join(", ", new TreeSet<>(readers.keySet())), el);
                }
                reader.accept(el);
            }
        }
        for ( Runnable check : tagChecks ) {
            check.run();
        }
        addFlagAndAssessmentKeys();
    }

    /**
     * Asks the model (the request of {@link #buildChatRequest}), and writes its answer to the receivers if it is valid ({@link #updateSymbols}). With
     * {@code debug-info} on a dev server, the time and the raw answer are logged and put into {@code debug-receiver},
     * whatever failed after the answer came.
     */
    /**
     * Puts how long the model took into {@code time-receiver}, if the tag has one: milliseconds, a whole number, the
     * call alone (not the parsing), written whether the answer was usable or not; so a story can time its models
     * ({@code content/ollama-test}). Not debug info: it works on any server.
     *
     * @param element the tag's element
     * @param ms      how long the call to the model took
     */
    protected void writeTime(TagElement element, long ms) {
        if (element.hasAttribute("time-receiver")) {
            tagContext.symbols().set(element.attribute("time-receiver"), ms);
        }
    }

    protected void queryChatAndProcessResult(TagElement element) {
        boolean debug = isDebugOn(element);
        long milliTimeBegin = System.currentTimeMillis();
        long milliTimeEnd = -1;
        String raw = null;
        Exception failure = null;
        try {
            if ( debug ) {
                logger.info(request.toString());
            }
            ChatResponse response = ollamaChatModel.chat(request);
            milliTimeEnd = System.currentTimeMillis();
            raw = response.aiMessage().text();
            updateSymbols(raw, element.attribute("receiver"), options.keySet(), flagSymbolTargets, assessmentSpecs);
        } catch (Exception e) {
            logger.warning("`" + element.name() + "`: the model failed: " + e);
            failure = e;
        } finally {
            writeTime(element, (milliTimeEnd < 0 ? System.currentTimeMillis() : milliTimeEnd) - milliTimeBegin);
            // whatever happened after the answer came, the debug text has it
            if (debug) {
                long ms = (milliTimeEnd < 0 ? System.currentTimeMillis() : milliTimeEnd) - milliTimeBegin;
                String debugText = ms + " ms: " + (raw != null ? raw : "(no answer)")
                        + (failure != null ? " (failed: " + failure + ")" : "");
                logger.info("`" + element.name() + "`: " + debugText);
                if (element.hasAttribute("debug-receiver")) {
                    tagContext.symbols().set(element.attribute("debug-receiver"), debugText);
                }
            }
        }
    }


}
