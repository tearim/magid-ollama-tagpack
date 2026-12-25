package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.tags.*;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.response.ChoiceAnswer;
import dev.langchain4j.model.decision.response.DecisionAnswer;
import dev.langchain4j.model.decision.response.DecisionResponse;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.util.*;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeType.SWITCH;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * {@code <olla-select>}: a model reads the player's input and picks one of the author's options; the option's value
 * goes into a symbol, and the story acts on it.
 * <pre>{@code
 * <olla-select input="{user.answer}" receiver="$verdict" model-id="judge">
 *     <olla-rule>Decide whether the answer is by a worthy person.</olla-rule>
 *     <olla-option value="worthy"   when="they think of others' happiness"/>
 *     <olla-option value="unworthy" when="they want things only for themselves"/>
 *     <olla-option value="unsure"   when="you can't tell, or they dodge the question" default="yes"/>
 *     <olla-flag   name="likes-food" when="the answer is about food or drink" receiver="$food"/>
 *     <olla-assess name="mood" one-of="calm, greedy, angry" ask="which mood speaks in this answer?" receiver="$mood"/>
 * </olla-select>
 * <if really="$({$verdict} == 'worthy')">
 *     <jump scene="throne-room"/>
 * </if>
 * }</pre>
 * <ul>
 *   <li>{@code receiver} (required): the symbol that gets the chosen option's {@code value};</li>
 *   <li>the other attributes ({@code input}, {@code rule}, {@code model-id}, …) and the children {@code <olla-rule>},
 *   {@code <olla-flag>} and {@code <olla-assess>} are those of every decision tag:
 *   {@link AbstractRuleBasedDecisionTag}.</li>
 * </ul>
 * <p><b>{@code <olla-option>}</b>, at least one (two for a decision model):</p>
 * <ul>
 *   <li>{@code value}: what goes into {@code receiver} when the model picks this option; each value once;</li>
 *   <li>{@code when}: when the option fits, in plain words;</li>
 *   <li>{@code default="yes"} (Magid's yes/no rule): the option the model is told to pick when it is unsure; at
 *   most one.</li>
 * </ul>
 * <p>
 * It runs in an action or {@code <on-entry>} and prints nothing. If the answer can't be used, no symbol is written
 * (neither the receiver nor a flag or an assessment), so give {@code receiver} a value before the tag if the story
 * reads it afterwards. A decision model that fails stops the story.
 * </p>
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author Refactoring: Claude Code (agentic refactoring: its parts passed to the base class's steps; methods instead
 *         of lambda fields)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "select", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "receiver", required = YES, refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "The symbol that gets the value of the option the model picks")
@MagidAttribute(name = "value", on = "option", required = YES,
                description = "What goes into the receiver when the model picks this option")
@MagidAttribute(name = "when", on = "option", required = YES, description = "When the option fits, in plain words")
@MagidAttribute(name = "default", on = "option", type = SWITCH, defaultValue = "no",
                description = "The option the model picks when it is unsure; at most one")
public class SelectTag extends AbstractRuleBasedDecisionTag {

    /** The option marked {@code default}; empty if none. */
    private String defaultOption = "";

    @Override
    protected String qualifiedNameOf(String name) {
        return "prompts/select." + name + ".prompt.txt";
    }

    @Override
    protected String builtInPrompt() {
        return Constants.DEFAULT_SELECT_PROMPT;
    }

    DecisionRequest decisionRequest = null;

    @Override
    public Map<String, String> process(TagElement element, String context) {
        prerequisites(element, context,
                List.of(this::requireReceiver));
        determineModelType();
        validateAndFillFlagsAndAssessments(element, Map.of(
                        prefix() + "rule", this::determineRule,
                        prefix() + "option", this::readOption),
                List.of(this::requireOptionsAndAddCategoryKey,
                        this::requireRule));

        if ( callModelAs.equals(CHAT)) {
            buildChatSchema(List.of(this::addCategoryProperty));
            buildChatMessages(Map.of(
                    "CATEGORIES", categoryText(options),
                    "FALLBACK", defaultOption.isEmpty() ? "" : "If none fits, choose: " + defaultOption + "."));
            buildChatRequest();
            queryChatAndProcessResult(element);
        } else if ( callModelAs.equals(DECISION)) {
            createDecisionRequest();
            decideAndProcessResult(element);
        }

        return Map.of();
    }

    /** The key of the select's own question (the options) in a decision request and its response. */
    private static final String MAIN_QUESTION = "main question";

    protected void createDecisionRequest() {
        DecisionModel model = Utilities.getDecisionModel(tagContext, modelId);

        DecisionRequest.Builder decisionRequestBuilder = DecisionRequest.builder()
                .input(getAttributeAsString("input"));
        ChoiceQuestion.Builder mainChoice = ChoiceQuestion.builder();
        mainChoice.text( rule );
        if ( options.size() < 2 ) {
            throw new TagException("Select tag must have more than one option, especially when a decision model is set up", element);
        }
        for ( Map.Entry<String, String> entry:  options.entrySet() ) {
            String defaultSuffix = "";
            if ( defaultOption.equals(entry.getKey()) ) {
                defaultSuffix = " <<< This is default value. Choose it if unsure.";
            }
            mainChoice.option(entry.getKey(), entry.getValue() + defaultSuffix);
        }
        decisionRequestBuilder.question(MAIN_QUESTION,  mainChoice.build());
        addFlagAndAssessmentQuestions(decisionRequestBuilder);
        decisionRequest = decisionRequestBuilder.build();
    }

    /**
     * Asks the decision model (the request of {@link #createDecisionRequest}) and writes its answers to the receivers
     * if every one is usable (all or nothing); the call's time goes to {@code time-receiver}.
     *
     * @throws TagException if the model fails or is missing, with the cause
     */
    protected void decideAndProcessResult(TagElement element) {
        DecisionResponse response;
        long begin = System.currentTimeMillis();
        try {
            response = Utilities.getDecisionModel(tagContext, modelId).decide(decisionRequest);
        } catch (RuntimeException e) {
            // the model failed or is missing (a null model): the cause says which
            throw new TagException("`" + element.name() + "`: the decision model failed: " + e.getMessage(), element, e);
        } finally {
            writeTime(element, System.currentTimeMillis() - begin);
        }

        // outside the try: a receiver the story refuses is the story's error, not the model's
        if ( response.answers().size() != 1 + flags.size() + assessments.size() ) {
            invalid("the model answered " + response.answers().size() + " questions of "
                    + (1 + flags.size() + assessments.size()));
            return;
        }
        Map<String, Object> values = new LinkedHashMap<>();              // receiver -> value, written at the end
        for ( Map.Entry<String, DecisionAnswer> key : response.answers().entrySet() ) {
            String name = key.getKey();
            DecisionAnswer answer = key.getValue();
            if ( name.equals(MAIN_QUESTION) && answer instanceof ChoiceAnswer choice ) {
                values.put(element.attribute("receiver"), choice.value());
            } else if ( !readFlagOrAssessmentAnswer(name, answer, values) ) {
                // a refusal (RefusalAnswer), a key the tag didn't ask, or an answer of the wrong kind
                invalid("`" + name + "`: " + answer);
                return;
            }
        }
        values.forEach((symbol, value) -> tagContext.symbols().set(symbol, value));
    }

    /** The symbol the chosen value goes into. */
    private void requireReceiver(TagElement element) {
        if ( !element.hasAttribute("receiver")) {
            throw new MissingTagAttributeException(element, "receiver", "the symbol the model's decision goes into");
        }
    }

    /** Reads an {@code <olla-option>}: its value, when it fits, whether it is the default (at most one). */
    private void readOption(TagElement el) {
        String value = evaluated(el, "value");
        String isDefault = evaluated(el, "default");
        if (tagContext.isEnabled(isDefault.strip())) {
            if ( !defaultOption.isEmpty() ) {
                throw new BadTagAttributeException(el, "default", "only one option may be the default");
            }
            defaultOption = value;
        }
        if ( options.putIfAbsent(value, evaluated(el, "when")) != null ) {
            throw new BadTagAttributeException(el, "value", "two options have the value `" + value + "`");
        }
    }

    /** At least one option; {@code category} is the answer's first key. */
    private void requireOptionsAndAddCategoryKey() {
        if (options.isEmpty()) {
            throw new TagException("`" + element.name() + "` needs at least one <" + prefix() + "option>", element);
        }
        keys.add("category");
    }

    /** {@code category}: one of the options' values. */
    private void addCategoryProperty(JsonObjectSchema.Builder schema) {
        schema.addEnumProperty("category", new ArrayList<>(options.keySet()));
    }

    private String categoryText(Map<String, String> options) {
        StringBuilder sb = new StringBuilder();
        sb.append("CATEGORY NAMES ARE GIVEN AS ``name``.\n");
        for ( Map.Entry<String, String> entry : options.entrySet()) {
            sb.append("CATEGORY: ``").append( entry.getKey()).append("`` WHEN THIS IS MOST LIKELY: ").append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }
}
