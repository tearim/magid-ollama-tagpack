package tagpacks.magid.ollama.pack;

import com.fasterxml.jackson.databind.JsonNode;
import com.zarterstein.magid.api.som.ChoiceInterface;
import com.zarterstein.magid.api.tags.BadTagAttributeException;
import com.zarterstein.magid.api.tags.MagidXmlTag;
import com.zarterstein.magid.api.tags.SemanticType;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.YesNoQuestion;
import dev.langchain4j.model.decision.response.DecisionAnswer;
import dev.langchain4j.model.decision.response.DecisionResponse;
import dev.langchain4j.model.decision.response.YesNoAnswer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code <olla-filter>}: the model judges criteria that are independent of each other, and each
 * {@code <olla-for-choice>} shows or hides a choice by them (LLM-TAGPACK-DESIGN §5.2). What it shares with the other
 * decision tags (the rule, the flags, the assessments, the routes) is in {@link AbstractRuleBasedDecisionTag}.
 * <p>
 * {@code <olla-for-choice target="key" show-when="…" hide-when="…" [receiver="…"]/>}: {@code target} names an existing choice,
 * {@code key@scene} for another scene's; the filter never creates one. At least one of {@code show-when} and
 * {@code hide-when}, or both. The criteria are numbered {@code c1…cn}, the same text once: the model sees only those
 * keys and texts, never a choice, a scene or a symbol (§4 rule 5).
 * </p>
 * <table>
 *   <caption>What the model's judgement does to a choice</caption>
 *   <tr><td>{@code show-when} holds</td><td>shown</td></tr>
 *   <tr><td>{@code hide-when} holds</td><td>hidden</td></tr>
 *   <tr><td>both hold</td><td>hidden: the hide rule wins</td></tr>
 *   <tr><td>neither holds</td><td>unchanged</td></tr>
 *   <tr><td>a timeout, an error, an unusable answer</td><td>unchanged, and no flag or assessment written</td></tr>
 * </table>
 * Unchanged lets the author set the safe starting state ({@code listed="false"}) and lets filters build on each other
 * over turns. No receiver of its own, no fallback, no text: an {@code <olla-for-choice receiver="…">} gets the whole
 * filter's counts ({@link #countsText}), so a story can tell whether any door opened.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author Code: Claude Code (agentic implementation: the choices, their criteria, the answer and the decision route)
 */
@MagidXmlTag(target = "filter", types = {SemanticType.DYNAMIC_GENERATOR})
public class FilterTag extends AbstractRuleBasedDecisionTag{

    /** The first letter of a criterion's key ({@code c1}, {@code c2}, …). */
    private static final String CRITERION_KEY_PREFIX = "c";

    /**
     * A choice the filter shows or hides.
     *
     * @param sceneId the choice's scene
     * @param trigger the choice's key in its scene
     * @param showKey the key of its {@code show-when} criterion; {@code null} without one
     * @param hideKey the key of its {@code hide-when} criterion; {@code null} without one
     * @param receiver the symbol that gets the filter's counts ({@link #countsText}); {@code null} without one
     */
    private record ForChoice(String sceneId, String trigger, String showKey, String hideKey, String receiver) {}

    /** Each criterion's text and its key, so that the same text is judged once. */
    private final Map<String, String> criterionKeys = new HashMap<>();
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
                    "FOR_CHOICES", choiceText(options)));
            buildChatRequest();
            queryChatAndProcessResult(element);
        } else if ( callModelAs.equals(DECISION)) {
            createDecisionRequest();
            decideAndProcessResult(element);
        }

        return Map.of();
    }

    /**
     * Reads an {@code <olla-for-choice>}: its target, which must name an existing choice, and its criteria, each
     * numbered once ({@link #options} holds each key's text).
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
                show.isEmpty() ? null : criterionKey(show),
                hide.isEmpty() ? null : criterionKey(hide),
                el.hasAttribute("receiver") ? el.attribute("receiver") : null));
    }

    /** The key of a criterion's text: the one it already has, or the next {@code c<n>}. */
    private String criterionKey(String text) {
        return criterionKeys.computeIfAbsent(text, t -> {
            String key = CRITERION_KEY_PREFIX + (options.size() + 1);
            options.put(key, t);
            return key;
        });
    }

    /**
     * At least one {@code <olla-for-choice>}; the criteria's keys are the answer's first keys. A flag or an assessment
     * may not be named like one of them.
     */
    private void requireForChoiceKey() {
        if ( forChoices.isEmpty() ) {
            throw new TagException("`" + element.name() + "` needs at least one <" + prefix() + "for-choice>", element);
        }
        for ( String key : options.keySet() ) {
            if ( flags.containsKey(key) || assessments.containsKey(key) ) {
                throw new TagException("`" + element.name() + "`: `" + key + "` is the key of a criterion of its <"
                        + prefix() + "for-choice>s; name the flag or assessment otherwise", element);
            }
        }
        keys.addAll(options.keySet());
    }

    /** Each criterion: a boolean, true when it holds. */
    private void addChoiceProperty(JsonObjectSchema.Builder schema) {
        options.keySet().forEach(schema::addBooleanProperty);
    }

    /** The criteria for the prompt: their keys and texts, never a choice's or a scene's name. */
    private String choiceText(Map<String, String> criteria) {
        StringBuilder sb = new StringBuilder();
        sb.append("CRITERION NAMES ARE GIVEN AS ``name``.\n");
        for ( Map.Entry<String, String> entry : criteria.entrySet()) {
            sb.append("``").append(entry.getKey()).append("`` SET THIS TO 'TRUE' WHEN IT HOLDS FOR THE INPUT: ")
                    .append(entry.getValue()).append("\n");
        }
        return sb.toString();
    }

    /**
     * Reads a chat answer: every criterion a boolean, then the flags and the assessments. Only if all are valid are the
     * flags and assessments written and the choices shown or hidden (all or nothing, LLM-TAGPACK-DESIGN §5.4).
     * {@code receiver} and {@code categories} are the select's and not used.
     */
    @Override
    protected boolean updateSymbols(String raw, String receiver, Set<String> categories, Map<String, String> flags,
                                    Map<String, Assessment> assessments) {
        JsonNode answer = parsedAnswer(raw, options.size() + flags.size() + assessments.size());
        if ( answer == null ) return false;
        Map<String, Boolean> holds = new HashMap<>();
        for ( String key : options.keySet() ) {
            JsonNode value = answer.get(key);
            if ( value == null || !value.isBoolean() ) return invalid("criterion `" + key + "` is not true/false");
            holds.put(key, value.booleanValue());
        }
        Map<String, Object> values = new LinkedHashMap<>();
        if ( !readFlagsAndAssessments(answer, flags, assessments, values) ) return false;
        apply(holds, values);
        return true;
    }

    /**
     * The decision route: each criterion a yes/no question, the rule its text and the criterion when it is yes (a
     * decision request has no instruction of its own: the select puts its rule into its main question too); then the
     * flags and the assessments.
     */
    private void createDecisionRequest() {
        DecisionRequest.Builder builder = DecisionRequest.builder()
                .input(getAttributeAsString("input"));
        options.forEach((key, text) -> builder.question(key, YesNoQuestion.builder().text(rule).yesWhen(text).build()));
        addFlagAndAssessmentQuestions(builder);
        decisionRequest = builder.build();
    }

    /**
     * Asks the decision model and, if every answer is usable, writes the flags and assessments and shows or hides the
     * choices. A model that fails leaves everything unchanged (§5.2), logged; the call's time goes to
     * {@code time-receiver}.
     */
    private void decideAndProcessResult(TagElement element) {
        DecisionResponse response;
        long begin = System.currentTimeMillis();
        try {
            response = Utilities.getDecisionModel(tagContext, modelId).decide(decisionRequest);
        } catch (RuntimeException e) {
            logger.warning("`" + element.name() + "`: the decision model failed, nothing changed: " + e);
            return;
        } finally {
            writeTime(element, System.currentTimeMillis() - begin);
        }
        int asked = options.size() + flags.size() + assessments.size();
        if ( response.answers().size() != asked ) {
            invalid("the model answered " + response.answers().size() + " questions of " + asked);
            return;
        }
        Map<String, Boolean> holds = new HashMap<>();
        Map<String, Object> values = new LinkedHashMap<>();
        for ( Map.Entry<String, DecisionAnswer> entry : response.answers().entrySet() ) {
            String name = entry.getKey();
            DecisionAnswer answer = entry.getValue();
            if ( options.containsKey(name) && answer instanceof YesNoAnswer yesNo ) {
                holds.put(name, yesNo.isYes(YES_THRESHOLD));
            } else if ( !readFlagOrAssessmentAnswer(name, answer, values) ) {
                // a refusal (RefusalAnswer), a key the tag didn't ask, or an answer of the wrong kind
                invalid("`" + name + "`: " + answer);
                return;
            }
        }
        apply(holds, values);
    }

    /** Writes the flags and assessments, then shows or hides each choice by its criteria (the hide rule wins). */
    private void apply(Map<String, Boolean> holds, Map<String, Object> values) {
        // what the filter does to each choice: [opened, closed, unchanged], in the current scene and in the others
        int[] current = new int[3];
        int[] others = new int[3];
        String currentScene = tagContext.som().currentSceneId();
        for ( ForChoice forChoice : forChoices ) {
            boolean show = forChoice.showKey() != null && holds.get(forChoice.showKey());
            boolean hide = forChoice.hideKey() != null && holds.get(forChoice.hideKey());
            int[] counts = forChoice.sceneId().equals(currentScene) ? current : others;
            counts[hide ? CLOSED : show ? OPENED : UNCHANGED]++;
        }
        String counts = countsText(current, others);
        for ( ForChoice forChoice : forChoices ) {
            if ( forChoice.receiver() != null ) values.put(forChoice.receiver(), counts);
        }

        values.forEach((symbol, value) -> tagContext.symbols().set(symbol, value));
        for ( ForChoice forChoice : forChoices ) {
            boolean show = forChoice.showKey() != null && holds.get(forChoice.showKey());
            boolean hide = forChoice.hideKey() != null && holds.get(forChoice.hideKey());
            if ( !show && !hide ) continue;
            tagContext.som().scene(forChoice.sceneId())
                    .flatMap(scene -> scene.choice(forChoice.trigger()))
                    .ifPresent(hide ? ChoiceInterface::hide : ChoiceInterface::show);
        }
    }

    private static final int OPENED = 0;
    private static final int CLOSED = 1;
    private static final int UNCHANGED = 2;

    /**
     * What a {@code <olla-for-choice receiver>} gets: the whole filter's counts of its choices, opened (shown: the
     * show rule held, the hide rule didn't), closed (hidden: the hide rule held) and unchanged (neither held), first in
     * the current scene, then in the other scenes: {@code opened,closed,unchanged;;opened,closed,unchanged}, e.g.
     * {@code 1,0,3;;0,0,0}. Each {@code <olla-for-choice>} counts once, whatever the choice's state was before.
     */
    private static String countsText(int[] current, int[] others) {
        return current[OPENED] + "," + current[CLOSED] + "," + current[UNCHANGED] + ";;"
                + others[OPENED] + "," + others[CLOSED] + "," + others[UNCHANGED];
    }

}
