package tagpacks.magid.ollama.pack.utilities;

import com.zarterstein.magid.api.tags.TagContext;
import com.zarterstein.magid.api.tags.TagElement;
import com.zarterstein.magid.api.tags.TagException;
import tagpacks.magid.ollama.pack.ConfigTag;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The API key of an {@code <olla-config>}: finds the key its {@code api-key} attribute names, checks that it may be
 * sent to the tag's {@code url}, and returns the header that carries it.
 * <pre>{@code
 * MAGID_PLUGIN_MAGID__OLLAMA__PACK_MY__KEY=alice-page.com;VerySecret123      (the server's environment)
 *
 * <olla-config url="https://alice-page.com" model="llama3" api-key="my-key"/>
 * }</pre>
 * The story holds the key's name, the pack's settings hold the key (how to set one up: {@link ConfigTag}, "API keys").
 * <ul>
 *   <li>{@link #checkAndSetApiKey} is the entry point: it does all of the below and returns
 *   {@code Authorization: Bearer <key>}, or stops the tag.</li>
 *   <li>{@link #parseApiKey} reads a setting's value: {@code <host>;<key>}, or {@code <key>} alone for
 *   {@code ollama.com}.</li>
 *   <li>{@link #isDomainApplicable} and {@link #hostOf}: a key goes to its own host only.</li>
 *   <li>{@link #mayCarryAKey}: and over {@code https} only, except to this machine.</li>
 * </ul>
 * Nothing here logs a key or puts one into a message.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author JavaDocs: Claude Code (Model: claude-opus-5-5)
 * @author Refactoring: Claude Code (agentic refactoring)
 */
public class ApiKey {

    protected static final Logger logger = Logger.getLogger(ApiKey.class.getName());

    /** The host of a key whose setting names none: Ollama's own cloud. */
    static final String DEFAULT_KEY_HOST = "ollama.com";
    /**
     * The attribute that lets a dev server take a key written into the story itself ({@link #checkAndSetApiKey}). Long
     * on purpose: nobody types it by accident, and it reads as the warning it is.
     */
    private static final String RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED = "i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk";
    /** The hosts a key may be sent to over {@code http}: this machine itself. */
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    /**
     * The headers that carry an {@code <olla-config>}'s API key. Looks the {@code api-key} attribute up as a name in the
     * pack's settings ({@code TagContext.pluginProps()}), reads the value ({@link #parseApiKey}) and gives the key out
     * only if {@code url} is on the key's host ({@link #isDomainApplicable}) and may carry a key
     * ({@link #mayCarryAKey}).
     * <p>
     * A name that isn't set looks like a key pasted into the story, and the tag stops. The one way around it: on a dev
     * server, with {@code i-know-that-i-might-leak-api-key-publicly-and-i-am-willing-to-take-the-risk="tRuEeE!"} on
     * the tag, the attribute's value is taken as the key itself, with a warning in the log on every run. Such a key
     * follows the same host and {@code https} rules.
     * </p>
     *
     * @param ctx     the tag's context: the pack's settings, whether this is a dev server
     * @param element the {@code <olla-config>}, which has an {@code api-key}; {@code null} gives no headers
     * @param url     the {@code <olla-config>}'s {@code url}: where the key would go
     * @return {@code Authorization: Bearer <key>}, for every model of the configuration; the key without its host part
     * @throws TagException <ul>
     *                      <li>the name isn't set and the risk attribute is missing, has another value than
     *                      {@code tRuEeE!}, or is used off a dev server;</li>
     *                      <li>the value isn't {@code <host>;<key>} or {@code <key>};</li>
     *                      <li>{@code url} has no host, is on another host than the key's, or is an {@code http}
     *                      address of another machine.</li>
     *                      </ul>
     *                      No message repeats the key.
     */
    public static Map<String, String> checkAndSetApiKey(TagContext ctx, TagElement element, String url) {
        if ( element == null) return Map.of();
        String candidate = ctx.pluginProps().get(element.attribute("api-key"));
        Map<String, String> result = new HashMap<>();
        // a key written into the story has no name: the attribute is the key, and no message may repeat it
        boolean named = !candidate.isEmpty();
        if ( candidate.isEmpty()) {
            if ( element.hasAttribute(RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED)) {
                if ( !ctx.isDevMode() ) {
                    throw new TagException("The attribute `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED+ "` can be used only in DEV MODE", element);
                }
                String value = element.attribute(RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED);
                if ( !value.equals("tRuEeE!")) {
                    throw new TagException("If you are using `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED+ "` in DEV MODE, to use it, the value of it must be set to `tRuEeE!`. You must be aware that you might be leaking your API keys.", element);
                }
                candidate = element.attribute("api-key");
                logger.warning("!!! API KEY WRITTEN INTO THE STORY !!! <olla-config> at " + element.name() + " uses the api-key attribute as the key "
                        + "itself, because `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED + "` says so. Everything that reads the story can read this key: its file on "
                        + "disk, the repository it is committed to, every backup and copy of the bundle, and anyone who can download the "
                        + "story from this server. A key in a story must be treated as public: revoke it at the provider as soon as you're "
                        + "done testing. This is only allowed on a dev server. The safe way: put the key into the environment or the "
                        + ".env next to the server (MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=<key>) and write api-key=\"<NAME>\" instead.");
            } else {
                throw new TagException("POSSIBLE API KEY LEAKAGE! `api-key` names no key in this pack's settings, so it looks like a key pasted into "
                        + "the story. DIRECT API KEYS MUST NOT BE SUPPLIED IN THE ATTRIBUTE: put the key into the environment or the "
                        + "server's .env as MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=<key> and write api-key=\"<NAME>\". Only on a dev "
                        + "server, and only for a key you will revoke, can you keep it in the story with "
                            + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED + "=\"tRuEeE!\".", element);
            }


        } else {
            if ( element.hasAttribute(RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED)) {
                logger.warning("You should delete `" + RIDICULOUSLY_LONG_ATTRIBUTE_NAME_SO_IT_IS_DISCOURAGED_TO_BE_USED+ "` attribute from your story. You're using a well-configured API KEY!");
            }
        }
        String keyName = named ? "the key `" + element.attribute("api-key") + "`" : "the key written into the story";
        ApiKey.ApiKeyRecord key = parseApiKey(candidate, keyName, element);
        String urlHost = hostOf(url);
        if ( urlHost == null) {
            throw new TagException("`url` must be an http or https address with a host, e.g. https://ollama.com, for " + keyName
                    + " to be sent there. Nothing was sent.", element);
        }
        if ( !isDomainApplicable(key.host(), urlHost)) {
            throw new TagException("API KEY NOT SENT: " + keyName + " is for the host `" + key.host() + "`, and this <olla-config>'s `url` is on `"
                    + urlHost + "`. A key goes only to its own host, so that a story can't send it elsewhere. If `" + urlHost
                    + "` is the right server, set the key for it in the server's environment or .env: "
                    + "MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=" + urlHost + ";<key> (one host per key; a value without a host is for `"
                    + DEFAULT_KEY_HOST + "` only).", element);
        }
        if ( !mayCarryAKey(url)) {
            throw new TagException("API KEY NOT SENT: this <olla-config>'s `url` is an http address, and over http anyone on the way to `"
                    + urlHost + "` could read " + keyName + ". Write the `url` with https://. Only this machine itself (localhost, "
                    + "127.0.0.1, [::1]) may be reached over http with a key.", element);
        }
        result.put("Authorization", "Bearer " + key.secret());
        return result;
    }

    /**
     * Whether a request to {@code url} may carry an API key: over {@code https} always; over {@code http} only to this
     * machine ({@code localhost}, {@code 127.0.0.1}, {@code [::1]}), where nobody listens on the way.
     *
     * @param url an address
     * @return {@code false} also for an address {@link #hostOf} can't read
     */
    static boolean mayCarryAKey(String url) {
        String host = hostOf(url);
        if ( host == null) return false;
        return url.strip().regionMatches(true, 0, "https:", 0, 6) || LOCAL_HOSTS.contains(host);
    }

    /**
     * Reads a key's setting: {@code <host>;<key>}, split at the first {@code ;} (a host can't contain one, a key may),
     * or {@code <key>} alone, which is a key for {@link #DEFAULT_KEY_HOST}. The host is a bare host name or IP address:
     * no scheme, port, path or user.
     * <pre>{@code
     * alice-page.com;VerySecret123   ->  host alice-page.com, key VerySecret123
     * VerySecret123                  ->  host ollama.com,     key VerySecret123
     * }</pre>
     *
     * @param value   the setting's value
     * @param keyName how messages call this key (its name, never its value)
     * @param element the tag, for the exception
     * @return the key and its host, the host in lower case
     * @throws TagException for an empty host, an empty key or a host that isn't a bare host; the message tells how to
     *                      set a key and doesn't repeat the value
     */
    public static ApiKey.ApiKeyRecord parseApiKey(String value, String keyName, TagElement element) {
        int cut = value.indexOf(';');
        String host = cut < 0 ? DEFAULT_KEY_HOST : normalizeHost(value.substring(0, cut));
        String secret = (cut < 0 ? value : value.substring(cut + 1)).strip();
        if ( host == null || secret.isEmpty()) {
            throw new TagException("API KEY MISCONFIGURED: " + keyName + " must be set as <host>;<key>, e.g. "
                    + "MAGID_PLUGIN_MAGID__OLLAMA__PACK_<NAME>=alice-page.com;<key>, or as <key> alone for `" + DEFAULT_KEY_HOST
                    + "`. The host is a bare host name (no https://, no port, no path), and one key has one host. "
                    + "Nothing was sent.", element);
        }
        return new ApiKey.ApiKeyRecord(host, secret);
    }

    /**
     * Whether a key for {@code keyHost} may go to {@code urlHost}: only when they are the same host, compared whole.
     * A sub-domain is another host, and so is a name that merely contains the key's host ({@code ollama.com.evil.net},
     * {@code evil-ollama.com}). Both hosts must be in the form {@link #parseApiKey} and {@link #hostOf} give (lower
     * case): this method compares them as they are.
     *
     * @param keyHost the key's host ({@link ApiKey.ApiKeyRecord#host})
     * @param urlHost the host the request goes to ({@link #hostOf})
     * @return whether the key may be sent; {@code false} for a {@code null} key host
     */
    public static boolean isDomainApplicable(String keyHost, String urlHost) {
        return keyHost != null &&  keyHost.equals(urlHost);
    }

    /**
     * The host an {@code http}/{@code https} address leads to, as {@link java.net.URI} reads it (Java's HTTP client
     * reads it the same way), in lower case: {@code https://ollama.com@evil.net/} leads to {@code evil.net}.
     *
     * @param url an address; may be {@code null}
     * @return the host, or {@code null} for an address that is malformed, has no host or is not http(s)
     */
    static String hostOf(String url) {
        if ( url == null) return null;
        try {
            java.net.URI uri = new java.net.URI(url.strip());
            String scheme = uri.getScheme();
            if ( scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return null;
            return normalizeHost(uri.getHost());
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    /**
     * A bare host in its comparable form: lower case, international names in their ASCII form, no trailing dot.
     *
     * @param host a host name or IP address (IPv6 in brackets); may be {@code null}
     * @return the host, or {@code null} when {@code host} is empty, is more than a host (a scheme, a port, a path, a
     *         user) or isn't a valid one
     */
    private static String normalizeHost(String host) {
        if ( host == null) return null;
        String h = host.strip();
        if ( h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if ( h.isEmpty()) return null;
        try {
            if ( !h.startsWith("[")) h = java.net.IDN.toASCII(h, java.net.IDN.USE_STD3_ASCII_RULES);
            h = h.toLowerCase(Locale.ROOT);
            // the text must be a host and nothing else: the URI built from it has this host, and no port, user or path
            java.net.URI probe = new java.net.URI("https://" + h);
            if ( probe.getHost() == null || !probe.getHost().equalsIgnoreCase(h) || probe.getPort() != -1
                    || probe.getRawUserInfo() != null || !probe.getRawPath().isEmpty()
                    || probe.getRawQuery() != null || probe.getRawFragment() != null) {
                return null;
            }
            return h;
        } catch (IllegalArgumentException | java.net.URISyntaxException e) {
            return null;
        }
    }

    /**
     * An API key as the pack's settings hold it: the one host it may be sent to, and the key itself.
     *
     * @param host   the host, in lower case (ASCII form)
     * @param secret the key; never logged
     */
    public record ApiKeyRecord(String host, String secret) {
        /** The host only: a record's default text would print the key. */
        @Override public String toString() { return "ApiKeyRecord[host=" + host + "]"; }
    }
}
