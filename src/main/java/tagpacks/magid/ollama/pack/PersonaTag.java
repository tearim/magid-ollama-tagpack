package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.symbols.SymbolRef;
import com.zarterstein.magid.api.tags.*;

import java.util.Map;

import static com.zarterstein.magid.api.tags.AttributeRequired.YES;
import static com.zarterstein.magid.api.tags.AttributeUse.DEFINES;

/**
 * {@code <olla-persona id="…" rule="…"/>}: defines a persona, the role a model plays when
 * {@code <olla-reply persona="…">} asks it something.
 * <pre>{@code
 * <on-entry>
 *     <olla-persona id="butler" rule="You are a butler. You answer politely, in two sentences."/>
 * </on-entry>
 * ...
 * <olla-reply request="{question}" persona="butler"/>
 * }</pre>
 * <p>
 * The story can print a persona's rule as {@code {^ai-persona/butler}}. A persona isn't saved with the story: define
 * it where it runs again after a restore, e.g. in the scene's {@code <on-entry>}.
 * </p>
 * It runs in an action or {@code <on-entry>} and prints nothing.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 */
@MagidXmlTag(target = "persona", types = {SemanticType.DYNAMIC_GENERATOR})
@MagidAttribute(name = "id", required = YES, refersTo = "persona", use = DEFINES, evaluated = false,
                description = "The persona's name, which <olla-reply persona> picks")
@MagidAttribute(name = "rule", required = YES, description = "The role the model plays, in plain words")
public class PersonaTag extends MagidTag {

    /**
     * Defines the persona {@code ^ai-persona/<id>} with the (evaluated) rule.
     *
     * @return no text
     * @throws MissingTagAttributeException if {@code id} or {@code rule} is missing
     */
    @Override
    public Map<String, String> process(TagElement element, String context) {
        if ( !element.hasAttribute("id") ) {
            throw new MissingTagAttributeException(element, "id", "the persona's name, e.g. butler");
        }
        if ( !element.hasAttribute("rule") ) {
            throw new MissingTagAttributeException(element, "rule", "who the persona is and how it speaks");
        }
        tagContext.symbols().set(Constants.PERSONA_PREFIX + element.attribute("id"), getAttributeValue("rule"));
        return TagProcessorResult.emptyMapWithTextField();
    }

    @Override
    public boolean newLine() {
        return false;
    }

    @Override
    public boolean zeroLength() {
        return false;
    }



}
