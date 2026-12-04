package tagpacks.magid.ollama.pack;

import com.zarterstein.magid.api.packs.PluginPropsInterface;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ServerWideConfig}: when an Ollama server is taken for dead, when it is polled again, and its settings with
 * their defaults. The wait is set, never slept: {@code 60000} to see a dead server wait, {@code 0} to see it polled
 * again.
 *
 * @author Mark-Marion Gondelman (Orchestration)
 * @author Code: Claude Code (agentic implementation)
 */
class ServerWideConfigTest {

    private static final String URL = "http://localhost:11434";
    private static final String OTHER_URL = "https://ollama.com";

    private final Map<String, String> settings = new HashMap<>();
    private final PluginPropsInterface props = (key, fallback) -> settings.getOrDefault(key, fallback);
    private final ServerWideConfig swc = new ServerWideConfig(props);

    @BeforeEach
    void forgetEveryServer() {
        ServerWideConfig.forgetServers();         // the servers are static: one test's must not reach the next
    }

    private void twoAttemptsAndWait(long ms) {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "2");
        settings.put(Constants.CFGK_WAIT_TILL_REVIVE, String.valueOf(ms));
    }

    // ─── dead or alive ──────────────────────────────────────────────────────

    @Test
    void aServerThePackDoesNotKnowIsPolled() {
        assertTrue(swc.shouldPoll(URL));
    }

    @Test
    void failuresBelowTheAttemptsLeaveTheServerAlive() {
        twoAttemptsAndWait(60_000);

        assertFalse(swc.reportFailed(URL));
        assertTrue(swc.shouldPoll(URL));
    }

    @Test
    void asManyFailuresInARowAsTheAttemptsMakeTheServerDead() {
        twoAttemptsAndWait(60_000);
        swc.reportFailed(URL);

        assertTrue(swc.reportFailed(URL));
        assertTrue(swc.isDead(URL));
    }

    @Test
    void aDeadServerIsNotPolledDuringTheWait() {
        twoAttemptsAndWait(60_000);
        swc.reportFailed(URL);
        swc.reportFailed(URL);

        assertFalse(swc.shouldPoll(URL));
    }

    @Test
    void aDeadServerIsPolledAgainAfterTheWait() {
        twoAttemptsAndWait(0);
        swc.reportFailed(URL);
        swc.reportFailed(URL);

        assertTrue(swc.shouldPoll(URL));
    }

    @Test
    void aFailedPollAfterTheWaitKeepsTheServerDeadForAnotherWait() {
        twoAttemptsAndWait(0);
        swc.reportFailed(URL);
        swc.reportFailed(URL);
        settings.put(Constants.CFGK_WAIT_TILL_REVIVE, "60000");

        assertTrue(swc.reportFailed(URL));
        assertFalse(swc.shouldPoll(URL));
    }

    @Test
    void aServerThatAnswersIsAliveAgain() {
        twoAttemptsAndWait(60_000);
        swc.reportFailed(URL);
        swc.reportFailed(URL);

        swc.reportAlive(URL);

        assertFalse(swc.isDead(URL));
        assertTrue(swc.shouldPoll(URL));
    }

    @Test
    void aServerThatAnswersHasItsFailuresForgotten() {
        twoAttemptsAndWait(60_000);
        swc.reportFailed(URL);
        swc.reportAlive(URL);

        assertFalse(swc.reportFailed(URL), "one failure since it answered, of two allowed");
    }

    @Test
    void oneServersFailuresDoNotTouchAnother() {
        twoAttemptsAndWait(60_000);
        swc.reportFailed(URL);
        swc.reportFailed(URL);

        assertFalse(swc.isDead(OTHER_URL));
        assertTrue(swc.shouldPoll(OTHER_URL));
    }

    @Test
    void aServerThePackDoesNotKnowIsNotDead() {
        assertFalse(swc.isDead(URL));
    }

    // ─── the settings ───────────────────────────────────────────────────────

    @Test
    void withoutSettingsTheDefaultsHold() {
        assertAll(
                () -> assertEquals(Constants.DEFAULT_PER_URL_ATTEMPTS, swc.perUrlAttempts()),
                () -> assertEquals(Constants.DEFAULT_WAIT_TILL_REVIVE, swc.waitTillReviveMs()),
                () -> assertEquals(Constants.DEFAULT_QUERY_MAX_RETRIES, swc.queryMaxRetries()),
                () -> assertEquals(Duration.ofMillis(Constants.DEFAULT_QUERY_TIMEOUT_MS), swc.queryTimeout()));
    }

    @Test
    void theSettingsAreRead() {
        settings.putAll(Map.of(
                Constants.CFGK_PER_URL_ATTEMPTS, "5",
                Constants.CFGK_WAIT_TILL_REVIVE, "60000",
                Constants.CFGK_QUERY_MAX_RETRIES, "1",
                Constants.CFGK_QUERY_TIMEOUT, "2000"));

        assertAll(
                () -> assertEquals(5, swc.perUrlAttempts()),
                () -> assertEquals(60_000, swc.waitTillReviveMs()),
                () -> assertEquals(1, swc.queryMaxRetries()),
                () -> assertEquals(Duration.ofMillis(2000), swc.queryTimeout()));
    }

    @Test
    void aSettingThatIsNotAWholeNumberTakesItsDefault() {
        settings.putAll(Map.of(
                Constants.CFGK_PER_URL_ATTEMPTS, "three",
                Constants.CFGK_WAIT_TILL_REVIVE, "1.5s",
                Constants.CFGK_QUERY_MAX_RETRIES, "",
                Constants.CFGK_QUERY_TIMEOUT, "soon"));

        assertAll(
                () -> assertEquals(Constants.DEFAULT_PER_URL_ATTEMPTS, swc.perUrlAttempts()),
                () -> assertEquals(Constants.DEFAULT_WAIT_TILL_REVIVE, swc.waitTillReviveMs()),
                () -> assertEquals(Constants.DEFAULT_QUERY_MAX_RETRIES, swc.queryMaxRetries()),
                () -> assertEquals(Duration.ofMillis(Constants.DEFAULT_QUERY_TIMEOUT_MS), swc.queryTimeout()));
    }

    @Test
    void aServerIsDeadAfterOneFailureAtLeast() {
        settings.put(Constants.CFGK_PER_URL_ATTEMPTS, "0");

        assertEquals(1, swc.perUrlAttempts());
    }

    @Test
    void aTimeoutThatIsNotPositiveTakesTheDefault() {
        settings.put(Constants.CFGK_QUERY_TIMEOUT, "0");

        assertEquals(Duration.ofMillis(Constants.DEFAULT_QUERY_TIMEOUT_MS), swc.queryTimeout());
    }
}
