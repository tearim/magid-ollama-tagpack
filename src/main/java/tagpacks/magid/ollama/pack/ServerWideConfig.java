package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.packs.PluginPropsInterface;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * What the pack knows about its Ollama servers across the whole Magid server: every session and every story share
 * it. A server that fails {@code per-url-attempts} polls in a row is dead; a dead server isn't polled again until
 * {@code wait-till-revive-url-ms} has passed since its last poll, and then once: if that poll fails, it stays dead for
 * another wait, if it succeeds, it is alive again. So a story whose Ollama is down doesn't wait for every poll of every
 * tag, and an Ollama that comes back is found again without a restart.
 * <p>
 * The servers are kept in a static map, so they live as long as the pack's classes: a restart of the Magid server or
 * {@code reload-packs} forgets them. The settings are read from the pack's settings ({@code TagContext.pluginProps()})
 * whenever they are asked for, so a changed setting counts at once:
 * </p>
 * <ul>
 *   <li>{@value Constants#CFGK_PER_URL_ATTEMPTS}: failed polls in a row before a server is dead (default
 *   {@value Constants#DEFAULT_PER_URL_ATTEMPTS});</li>
 *   <li>{@value Constants#CFGK_WAIT_TILL_REVIVE}: how long a dead server isn't polled, in milliseconds (default
 *   {@value Constants#DEFAULT_WAIT_TILL_REVIVE});</li>
 *   <li>{@value Constants#CFGK_QUERY_MAX_RETRIES}: how often a failed request to a model is sent again (default
 *   {@value Constants#DEFAULT_QUERY_MAX_RETRIES}), when an {@code <olla-config>} has no {@code max-retries}; the
 *   models read it through {@link Utilities#defaultMaxRetries}, not through this class;</li>
 *   <li>{@value Constants#CFGK_QUERY_TIMEOUT}: how long a request to a model may take, in milliseconds (default
 *   {@value Constants#DEFAULT_QUERY_TIMEOUT_MS}).</li>
 * </ul>
 * A setting that isn't set, or isn't a whole number (logged), takes its default, so an Ollama with no settings at all
 * works. Thread-safe: sessions run in parallel.
 *
 * @author Mark-Marion Gondelman (Creator)
 * @author Code: Claude Code (agentic implementation of the skeleton)
 */
public class ServerWideConfig {
    private static final Logger logger = Logger.getLogger(ServerWideConfig.class.getName());

    /** One Ollama server: when it was last polled, when it last answered, how many polls in a row failed. */
    private static class OllamaServerInfo {
        long lastPolled;
        long lastAlive;
        int failures;
        boolean isDead;

        /**
         * Records a poll.
         *
         * @param alive    whether the server answered
         * @param attempts failed polls in a row after which the server is dead
         */
        synchronized void poll(boolean alive, int attempts) {
            lastPolled = System.currentTimeMillis();
            if ( alive ) {
                lastAlive = lastPolled;
                failures = 0;
                isDead = false;
            } else {
                failures++;
                isDead = failures >= attempts;
            }
        }

        /** @param wait how long a dead server isn't polled, in milliseconds */
        synchronized boolean shouldRequery(long wait) {
            if ( !isDead ) {
                return true;
            }
            return System.currentTimeMillis() - lastPolled >= wait;
        }

        synchronized boolean isDead() {
            return isDead;
        }

        OllamaServerInfo(long lastPolled, boolean isDead) {
            this.lastPolled = lastPolled;
            this.isDead = isDead;
            if ( !isDead ) {
                this.lastAlive = lastPolled;
            }
        }
    }

    // url, info
    private static final Map<String, OllamaServerInfo> servers = new ConcurrentHashMap<>();

    private final PluginPropsInterface pluginProps;

    /** @param props the pack's settings, e.g. {@code tagContext.pluginProps()} */
    public ServerWideConfig(PluginPropsInterface props) {
        pluginProps = props;
    }

    public void addServer( String url, boolean isDead ) {
        servers.putIfAbsent(url, new OllamaServerInfo(System.currentTimeMillis(), isDead));
    }

    public boolean hasServer(String url) {
        return servers.containsKey(url);
    }

    /**
     * Whether to poll {@code url} now: yes for a server the pack doesn't know yet or that is alive, and for a dead one
     * once {@code wait-till-revive-url-ms} has passed since its last poll.
     */
    public boolean shouldPoll(String url) {
        OllamaServerInfo info = servers.get(url);
        return info == null || info.shouldRequery(waitTillReviveMs());
    }

    /** Records that {@code url} answered: it is alive, and its failures are forgotten. */
    public void reportAlive(String url) {
        servers.computeIfAbsent(url, u -> new OllamaServerInfo(System.currentTimeMillis(), false))
                .poll(true, perUrlAttempts());
    }

    /**
     * Records that a poll of {@code url} failed; after {@code per-url-attempts} failures in a row the server is dead.
     *
     * @return whether the server is dead now
     */
    public boolean reportFailed(String url) {
        OllamaServerInfo info = servers.computeIfAbsent(url, u -> new OllamaServerInfo(System.currentTimeMillis(), false));
        info.poll(false, perUrlAttempts());
        if ( info.isDead() ) {
            logger.severe("Ollama at `" + url + "` is taken for dead after " + perUrlAttempts()
                    + " failed polls in a row; it is polled again in " + waitTillReviveMs() + " ms at the earliest.");
        }
        return info.isDead();
    }

    /** Whether {@code url} is dead now: {@code false} for a server the pack doesn't know. */
    public boolean isDead(String url) {
        OllamaServerInfo info = servers.get(url);
        return info != null && info.isDead();
    }

    /** {@value Constants#CFGK_PER_URL_ATTEMPTS}: failed polls in a row before a server is dead; at least 1. */
    public int perUrlAttempts() {
        return (int) Math.max(1, longSetting(Constants.CFGK_PER_URL_ATTEMPTS, Constants.DEFAULT_PER_URL_ATTEMPTS));
    }

    /** {@value Constants#CFGK_WAIT_TILL_REVIVE}: how long a dead server isn't polled, in milliseconds. */
    public long waitTillReviveMs() {
        return longSetting(Constants.CFGK_WAIT_TILL_REVIVE, Constants.DEFAULT_WAIT_TILL_REVIVE);
    }

    /**
     * {@value Constants#CFGK_QUERY_MAX_RETRIES}: how often a failed request to a model is sent again. Nothing calls it:
     * {@link Utilities#defaultMaxRetries} reads the same setting itself (with the default 2, not clamped at 0).
     */
    public int queryMaxRetries() {
        return (int) Math.max(0, longSetting(Constants.CFGK_QUERY_MAX_RETRIES, Constants.DEFAULT_QUERY_MAX_RETRIES));
    }

    /** {@value Constants#CFGK_QUERY_TIMEOUT}: how long a request to a model may take. */
    public Duration queryTimeout() {
        long ms = longSetting(Constants.CFGK_QUERY_TIMEOUT, Constants.DEFAULT_QUERY_TIMEOUT_MS);
        return Duration.ofMillis(ms > 0 ? ms : Constants.DEFAULT_QUERY_TIMEOUT_MS);
    }

    /** Forgets every server, as a restart would; for tests. */
    static void forgetServers() {
        servers.clear();
    }

    /** A whole-number setting; its default if it isn't set or isn't a whole number (logged). */
    private long longSetting(String key, long fallback) {
        String candidate = pluginProps.get(key).strip();
        if ( candidate.isEmpty() ) {
            return fallback;
        }
        try {
            return Long.parseLong(candidate);
        } catch ( NumberFormatException e ) {
            logger.warning("Properties misconfigured: `" + key + "` must be a whole number, not `" + candidate
                    + "`; using " + fallback);
            return fallback;
        }
    }
}
