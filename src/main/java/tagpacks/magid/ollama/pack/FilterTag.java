package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.som.ChoiceInterface;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidAttribute;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.StoryNames;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.response.ChoiceAnswer;
import dev.langchain4j.model.decision.response.DecisionAnswer;
import dev.langchain4j.model.decision.response.DecisionResponse;
import tagpacks.magid.ollama.pack.utilities.Utilities;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.zarterstein.magid.api.tags.AttributeRequired.SOMETIMES;
import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeUse.WRITES;

/**
 * {@code <olla-filter>}: a model reads the player's input and shows or hides the scene's choices by it.
 * <pre>{@code
 * <olla-filter input="{user.answer}" rule="You triage messages sent to a bank's support desk." model-id="judge">
 *     <olla-for-choice target="login"       show-when="they need help signing in"/>
 *     <olla-for-choice target="wire"        show-when="they want to send money"
 *                                           hide-when="the payee may be a sanctioned person"/>
 *     <olla-for-choice target="vault@cellar" hide-when="they are in a hurry" receiver="$doors"/>
 *     <olla-flag name="urgent" when="they are in a hurry" receiver="$urgent"/>
 * </olla-filter>
 * }</pre>
 * <p>
 * The tag's own attributes ({@code input}, {@code rule}, {@code model-id}, …) and the children {@code <olla-rule>},
 * {@code <olla-flag>} and {@code <olla-assess>} are those of every decision tag:
 * {@link AbstractRuleBasedDecisionTag}. It runs in an action or {@code <on-entry>} and prints nothing.
 * </p>
 * <p><b>{@code <olla-for-choice>}</b>, at least one:</p>
 * <ul>
 *   <li>{@code target}: the key of an existing choice, {@code key@scene} for a choice of another scene;</li>
 *   <li>{@code show-when}, {@code hide-when}: when the model should show or hide the choice, in plain words; one of
 *   them or both;</li>
 *   <li>{@code receiver}: a symbol that gets the filter's counts (below).</li>
 * </ul>
 * <p>
 * For each choice the model gives one answer: {@value #SHOW}, {@value #HIDE} or {@value #NEITHER}. {@value #SHOW}
 * shows the choice, {@value #HIDE} hides it, {@value #NEITHER} leaves it as it is. So start a choice the filter
 * should open with {@code listed="false"}. The choices are judged independently: any number may open or close.
 * </p>
 * <p>
 * If the model fails or its answer can't be used, nothing changes: no choice, no flag, no assessment, no counts.
 * </p>
 * <p>
 * <b>The counts</b> tell the story what the whole filter did: {@code opened,closed,unchanged} for the current scene,
 * {@code ;;}, then the same for the other scenes, e.g. {@code 1,0,1;;0,1,0}. Every {@code receiver} of the filter
 * gets the same string.
 * </p>
 * The model sees only the rule, the input and the {@code show-when}/{@code hide-when} texts, never a choice's key or
 * a scene's name.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author Code: Claude Code (agentic implementation: the choices, their questions, the answer and the decision route)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "filter", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "target", on = "for-choice", required = YES, refersTo = StoryNames.CHOICE_ADDRESS,
                description = "The choice to show or hide: its key, or key@scene for another scene's")
@MagidAttribute(name = "show-when", on = "for-choice", required = SOMETIMES,
                description = "When the model shows the choice, in plain words; this, hide-when or both")
@MagidAttribute(name = "hide-when", on = "for-choice", required = SOMETIMES,
                description = "When the model hides the choice, in plain words; this, show-when or both")
@MagidAttribute(name = "receiver", on = "for-choice", refersTo = StoryNames.SYMBOL, use = WRITES, evaluated = false,
                description = "A symbol that gets how many choices the filter opened, closed and left alone")
public class FilterTag extends AbstractRuleBasedDecisionTag{

    /** The first letter of a question's key ({@code c1}, {@code c2}, …). */
    private static final String QUESTION_KEY_PREFIX = "c";

    /** The answer that shows the choice: its {@code show-when} fits the input. */
    static final String SHOW = "show";
    /** The answer that hides the choice: its {@code hide-when} fits the input. */
    static final String HIDE = "hide";
    /** The answer that leaves the choice as it is. */
    static final String NEITHER = "neither";
    /** When the model should answer {@link #NEITHER}. */
    static final String NEITHER_WHEN = "nothing else fits the input, or you can't tell";

    /**
     * What the model is asked about a choice: one answer out of {@link #SHOW}, {@link #HIDE} and {@link #NEITHER}.
     *
     * @param showWhen when to answer {@link #SHOW}; {@code null} without {@code show-when}: then it is not offered
     * @param hideWhen when to answer {@link #HIDE}; {@code null} without {@code hide-when}: then it is not offered
     */
    record ShowOrHide(String showWhen, String hideWhen) {

        /** The answers the model may give, each with when to give it: {@link #NEITHER} always, and last. */
        Map<String, String> answers() {
            Map<String, String> answers = new LinkedHashMap<>();
            if ( showWhen != null ) answers.put(SHOW, showWhen);
            if ( hideWhen != null ) answers.put(HIDE, hideWhen);
            answers.put(NEITHER, NEITHER_WHEN);
            return answers;
        }

        /** The question for a decision model: the rule its text (a decision request has no instruction of its own). */
        ChoiceQuestion asChoiceQuestion(String rule) {
            return ChoiceQuestion.builder().text(rule).options(answers()).build();
        }
    }

    /**
     * A choice the filter shows or hides.
     *
     * @param sceneId the choice's scene
     * @param trigger the choice's key in its scene
     * @param questionKey the key of its question ({@link #questions})
     * @param receiver the symbol that gets the filter's counts ({@link #countsText}); {@code null} without one
     */
    private record ForChoice(String sceneId, String trigger, String questionKey, String receiver) {}

    /** Each question and its key, so that the same pair of texts is asked once. */
    private final Map<ShowOrHide, String> questionKeys = new HashMap<>();
    /** The questions by their keys ({@code c1…cn}), in the author's order. */
    private final Map<String, ShowOrHide> questions = new LinkedHashMap<>();
    /** The choices, in the author's order. */
    private final List<ForChoice> forChoices = new ArrayList<>();

    private DecisionRequest decisionRequest = null;

    @Override
    protected String qualifiedNameOf(String name) {
        return "prompts/filter." + name + ".prompt.txt";
    }

    @Override
    protected String builtInPrompt() {
        return Constants.DEFAULT_FILTER_PROMPT;
    }


    @Override
    public Map<String, String> process(TagElement element, String context) {
        prerequisites(element, context, List.of());
        determineModelType();
        validateAndFillFlagsAndAssessments(element, Map.of(
                        prefix() + "rule", this::determineRule,
                        prefix() + "for-choice", this::readChoice), // "for-choice" bc if used w/o prefix, will clash with infratags. must contain target and at least one of the following: show-when / hide-when (both might be present)
                List.of(this::requireForChoiceKey,
                        this::requireRule));

        if ( callModelAs.equals(CHAT)) {
            buildChatSchema(List.of(this::addChoiceProperty));
            buildChatMessages(Map.of(
                    "FOR_CHOICES", questionsText()));
            buildChatRequest();
            queryChatAndProcessResult(element);
        } else if ( callModelAs.equals(DECISION)) {
            createDecisionRequest();
            decideAndProcessResult(element);
        }

        return Map.of();
    }

    /**
     * Reads an {@code <olla-for-choice>}: its target, which must name an existing choice, and its question, numbered
     * once ({@link #questions}).
     *
     * @throws BadTagAttributeException without a target, for a target that names no choice, or without
     *                                  {@code show-when} and {@code hide-when}
     */
    private void readChoice(TagElement el) {
        String target = evaluated(el, "target").strip();
        if ( target.isEmpty() ) {
            throw new BadTagAttributeException(el, "target", "the choice to show or hide: its key, or key@scene for another scene's");
        }
        String show = evaluated(el, "show-when").strip();
        String hide = evaluated(el, "hide-when").strip();
        if ( show.isEmpty() && hide.isEmpty() ) {
            throw new BadTagAttributeException(el, "show-when",
                    "`show-when`, `hide-when` or both: when the model should show or hide `" + target + "`");
        }
        int at = target.lastIndexOf('@');
        String trigger = at < 0 ? target : target.substring(0, at);
        String sceneId = at < 0 ? tagContext.som().currentSceneId() : target.substring(at + 1);
        if ( tagContext.som().scene(sceneId).flatMap(scene -> scene.choice(trigger)).isEmpty() ) {
            throw new BadTagAttributeException(el, "target", "a choice that exists: scene `" + sceneId
                    + "` has no choice `" + trigger + "`; the filter never creates one");
        }
        forChoices.add(new ForChoice(sceneId, trigger,
                questionKey(new ShowOrHide(show.isEmpty() ? null : show, hide.isEmpty() ? null : hide)),
                el.hasAttribute("receiver") ? el.attribute("receiver") : null));
    }

    /** The key of a question: the one it already has, or the next {@code c<n>}. */
    private String questionKey(ShowOrHide question) {
        return questionKeys.computeIfAbsent(question, q -> {
            String key = QUESTION_KEY_PREFIX + (questions.size() + 1);
            questions.put(key, q);
            return key;
        });
    }

    /**
     * At least one {@code <olla-for-choice>}; the questions' keys are the answer's first keys. A flag or an assessment
     * may not be named like one of them.
     */
    private void requireForChoiceKey() {
        if ( forChoices.isEmpty() ) {
            throw new TagException("`" + element.name() + "` needs at least one <" + prefix() + "for-choice>", element);
        }
        for ( String key : questions.keySet() ) {
            if ( flags.containsKey(key) || assessments.containsKey(key) ) {
                throw new TagException("`" + element.name() + "`: `" + key + "` is the key of a question of its <"
                        + prefix() + "for-choice>s; name the flag or assessment otherwise", element);
            }
        }
        keys.addAll(questions.keySet());
    }

    /** Each question: one of its answers. */
    private void addChoiceProperty(JsonObjectSchema.Builder schema) {
        questions.forEach((key, question) -> schema.addEnumProperty(key, new ArrayList<>(question.answers().keySet())));
    }

    /** The questions for the prompt: their keys, answers and texts, never a choice's or a scene's name. */
    private String questionsText() {
        StringBuilder sb = new StringBuilder();
        sb.append("DECISION NAMES ARE GIVEN AS ``name``. EACH TAKES EXACTLY ONE OF ITS VALUES.\n");
        questions.forEach((key, question) -> {
            sb.append("``").append(key).append("``:\n");
            question.answers().forEach((answer, when) ->
                    sb.append("  '").append(answer).append("' WHEN: ").append(when).append("\n"));
        });
        return sb.toString();
    }

    /**
     * Reads a chat answer: every question one of its answers, then the flags and the assessments. Only if all are
     * valid are the flags and assessments written and the choices shown or hidden (all or nothing).
     * {@code receiver} and {@code categories} are the select's and not used.
     */
    @Override
    protected boolean updateSymbols(String raw, String receiver, Set<String> categories, Map<String, String> flags,
                                    Map<String, Assessment> assessments) {
        JsonNode answer = parsedAnswer(raw, questions.size() + flags.size() + assessments.size());
        if ( answer == null ) return false;
        Map<String, String> answers = new HashMap<>();
        for ( Map.Entry<String, ShowOrHide> entry : questions.entrySet() ) {
            String key = entry.getKey();
            JsonNode value = answer.get(key);
            if ( value == null || !value.isTextual() || !entry.getValue().answers().containsKey(value.textValue()) ) {
                return invalid("`" + key + "` is none of " + entry.getValue().answers().keySet());
            }
            answers.put(key, value.textValue());
        }
        Map<String, Object> values = new LinkedHashMap<>();
        if ( !readFlagsAndAssessments(answer, flags, assessments, values) ) return false;
        apply(answers, values);
        return true;
    }

    /**
     * The decision route: each {@code <olla-for-choice>}'s question a one-of question, the rule its text and its
     * answers the options ({@link ShowOrHide#asChoiceQuestion}); then the flags and the assessments.
     */
    private void createDecisionRequest() {
        DecisionRequest.Builder builder = DecisionRequest.builder()
                .input(getAttributeAsString("input"));
        questions.forEach((key, question) -> builder.question(key, question.asChoiceQuestion(rule)));
        addFlagAndAssessmentQuestions(builder);
        decisionRequest = builder.build();
    }

    /**
     * Asks the decision model and, if every answer is usable, writes the flags and assessments and shows or hides the
     * choices. A model that fails leaves everything unchanged, logged; the call's time goes to
     * {@code time-receiver}.
     */
    private void decideAndProcessResult(TagElement element) {
        DecisionResponse response;
        long begin = System.currentTimeMillis();
        boolean debug = isDebugOn(element);
        try {
            if ( debug ) {
                logger.info(decisionRequest.toString());
            }
            response = Utilities.getDecisionModel(tagContext, modelId).decide(decisionRequest);
            if ( debug ) {
                logger.info(response.toString());
            }
        } catch (RuntimeException e) {
            logger.warning("`" + element.name() + "`: the decision model failed, nothing changed: " + e);
            return;
        } finally {
            writeTime(element, System.currentTimeMillis() - begin);
        }
        int asked = questions.size() + flags.size() + assessments.size();
        if ( response.answers().size() != asked ) {
            invalid("the model answered " + response.answers().size() + " questions of " + asked);
            return;
        }
        Map<String, String> answers = new HashMap<>();
        Map<String, Object> values = new LinkedHashMap<>();
        for ( Map.Entry<String, DecisionAnswer> entry : response.answers().entrySet() ) {
            String name = entry.getKey();
            DecisionAnswer answer = entry.getValue();
            ShowOrHide question = questions.get(name);
            if ( question != null && answer instanceof ChoiceAnswer choice
                    && question.answers().containsKey(Objects.toString(choice.value(), "")) ) {
                answers.put(name, choice.value());
            } else if ( !readFlagOrAssessmentAnswer(name, answer, values) ) {
                // a refusal (RefusalAnswer), a key the tag didn't ask, or an answer of the wrong kind
                invalid("`" + name + "`: " + answer);
                return;
            }
        }
        apply(answers, values);
    }

    /** Writes the flags and assessments, then shows or hides each choice by the answer to its question. */
    private void apply(Map<String, String> answers, Map<String, Object> values) {
        // what the filter does to each choice: [opened, closed, unchanged], in the current scene and in the others
        int[] current = new int[3];
        int[] others = new int[3];
        String currentScene = tagContext.som().currentSceneId();
        for ( ForChoice forChoice : forChoices ) {
            String answer = answers.get(forChoice.questionKey());
            int[] counts = forChoice.sceneId().equals(currentScene) ? current : others;
            counts[HIDE.equals(answer) ? CLOSED : SHOW.equals(answer) ? OPENED : UNCHANGED]++;
        }
        String counts = countsText(current, others);
        for ( ForChoice forChoice : forChoices ) {
            if ( forChoice.receiver() != null ) values.put(forChoice.receiver(), counts);
        }

        values.forEach((symbol, value) -> tagContext.symbols().set(symbol, value));
        for ( ForChoice forChoice : forChoices ) {
            String answer = answers.get(forChoice.questionKey());
            if ( NEITHER.equals(answer) ) continue;
            tagContext.som().scene(forChoice.sceneId())
                    .flatMap(scene -> scene.choice(forChoice.trigger()))
                    .ifPresent(HIDE.equals(answer) ? ChoiceInterface::hide : ChoiceInterface::show);
        }
    }

    private static final int OPENED = 0;
    private static final int CLOSED = 1;
    private static final int UNCHANGED = 2;

    /**
     * What a {@code <olla-for-choice receiver>} gets: the whole filter's counts of its choices, opened (shown: the
     * answer was {@value #SHOW}), closed (hidden: {@value #HIDE}) and unchanged ({@value #NEITHER}), first in
     * the current scene, then in the other scenes: {@code opened,closed,unchanged;;opened,closed,unchanged}, e.g.
     * {@code 1,0,3;;0,0,0}. Each {@code <olla-for-choice>} counts once, whatever the choice's state was before.
     */
    private static String countsText(int[] current, int[] others) {
        return current[OPENED] + "," + current[CLOSED] + "," + current[UNCHANGED] + ";;"
                + others[OPENED] + "," + others[CLOSED] + "," + others[UNCHANGED];
    }

}
