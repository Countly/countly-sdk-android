package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import ly.count.android.sdk.ai.AiFeedback;
import ly.count.android.sdk.ai.AiInteraction;
import ly.count.android.sdk.ai.AiPromptInfo;
import ly.count.android.sdk.ai.AiRating;
import ly.count.android.sdk.ai.AiStatus;
import ly.count.android.sdk.ai.AiToolCall;
import ly.count.android.sdk.ai.AiToolRun;
import ly.count.android.sdk.ai.AiUsage;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * AI observability: what the calls of the app and the options of the config leave in the log.
 */
@RunWith(AndroidJUnit4.class)
public class ModuleAiLogTests {
    // what a user or a model wrote, and what a tool was given
    private static final List<String> TEXTS = Arrays.asList("asked text", "answered text", "reasoned text", "error text", "comment text", "argument text");

    // the lines that the AI classes log at the info level
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private Countly countly;

    @Before
    public void setUp() {
        TestUtils.getCountlyStore().clear();
    }

    @After
    public void tearDown() {
        if (countly != null) {
            countly.halt();
        }
        TestUtils.getCountlyStore().clear();
    }

    /**
     * Every call the app can make leaves one line at the info level, which names the method and says what the call is about. No
     * line quotes a text or an argument, because the server can ask for the log.
     */
    @Test
    public void everyCall_leavesOneLineThatQuotesNoText() {
        init(TestUtils.createBaseConfig());
        List<AiPromptInfo> recorded = new ArrayList<>();

        assertLine("recordInteraction", () -> recorded.add(countly.ai().recordInteraction(interactionWithTexts())),
            "model:[gpt-4o]", "provider:[azure]", "status:[SUCCESS]", "runId:[run-1]", "threadId:[thread-1]", "usageProvided:[true]", "toolCount:[1]");
        AiPromptInfo info = recorded.get(0);
        assertLine("recordFeedback with prompt info", () -> countly.ai().recordFeedback(info, AiRating.THUMBS_DOWN),
            "runId:[run-1]", "eventId:[" + info.getEventId() + "]", "model:[gpt-4o]", "rating:[THUMBS_DOWN]");
        assertLine("recordFeedback with IDs", () -> countly.ai().recordFeedback("event-1", "run-1", AiRating.THUMBS_UP),
            "promptId:[event-1]", "runId:[run-1]", "rating:[THUMBS_UP]");
        assertLine("recordFeedback", () -> countly.ai().recordFeedback(new AiFeedback("run-2", "4 stars").setScore(4.0).setComment("comment text")),
            "promptId:[run-2]", "rating:[4 stars]", "score:[4.0]", "commentProvided:[true]");
        assertLine("recordToolCalls", () -> countly.ai().recordToolCalls(new AiToolRun("run-3", interactionWithTexts().getTools())),
            "runId:[run-3]", "toolCount:[1]");
        assertLine("recordInteraction", () -> countly.ai().recordInteraction(null), "interaction:[null]");
    }

    /**
     * The calls of a timer leave one line each. The first token leaves one for the call that counts only, because an app can
     * report every token of an answer.
     */
    @Test
    public void everyCallOfATimer_leavesOneLineThatQuotesNoText() {
        init(TestUtils.createBaseConfig());
        List<AiInteractionTimer> timers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            assertLine("startInteraction", () -> timers.add(countly.ai().startInteraction("gpt-4o", "azure")), "model:[gpt-4o]", "provider:[azure]");
        }

        assertLine("firstToken", () -> timers.get(0).firstToken().firstToken(), "model:[gpt-4o]", "provider:[azure]");
        assertLine("end", () -> timers.get(0).end(new AiUsage().setInput(1).setOutput(2), AiStatus.SUCCESS),
            "model:[gpt-4o]", "provider:[azure]", "status:[SUCCESS]", "usageProvided:[true]");
        assertLine("end with an interaction", () -> timers.get(1).end(interactionWithTexts()), "model:[gpt-4o]", "status:[SUCCESS]", "threadId:[thread-1]");
        assertLine("fail", () -> timers.get(2).fail("error text"), "model:[gpt-4o]", "errorProvided:[true]");
        Assert.assertEquals(Collections.emptyList(), linesOf(() -> timers.get(0).firstToken()));
    }

    /**
     * A call that the SDK ends itself, because it stops or changes the user, is no call of the app: it leaves no line of one.
     */
    @Test
    public void aCallThatTheSdkEnds_leavesNoLineOfTheApp() {
        init(TestUtils.createBaseConfig());
        AiInteractionTimer timer = countly.ai().startInteraction("gpt-4o", null);

        Assert.assertEquals(Collections.emptyList(), linesOf(() -> countly.deviceId().changeWithoutMerge("user-2")));

        Assert.assertNull(timer.end(null, AiStatus.SUCCESS));
    }

    /**
     * The options are logged when the SDK starts, and code of the app only as given or not.
     */
    @Test
    public void theOptions_areLoggedAtTheStart() {
        CountlyConfig config = TestUtils.createBaseConfig();
        config.ai.setObservabilityLevel(1).setTextPreviewLength(50).setEnvironment("staging").setSource("chat").setTags(Arrays.asList("beta", "android")).setRunIdProvider(() -> "run-1");

        List<String> logged = linesOf(() -> init(config));

        Assert.assertEquals(logged.toString(), 1, logged.size());
        for (String detail : Arrays.asList("observabilityLevel:[1]", "textPreviewLength:[50]", "paramValueLength:[1024]", "environment:[staging]", "source:[chat]",
            "tagCount:[2]", "modelPriceCount:[0]", "runIdProviderProvided:[true]", "promptCallbackProvided:[false]")) {
            Assert.assertTrue(detail + " is missing in " + logged, logged.get(0).contains(detail));
        }
    }

    /**
     * A list of the app that throws while it is counted for the log does not reach the app, and the call is recorded.
     */
    @Test
    public void aToolListThatThrowsWhileItIsCounted_doesNotLoseTheCall() {
        init(TestUtils.createBaseConfig());
        List<AiToolCall> broken = new ArrayList<AiToolCall>() {
            @Override
            public int size() {
                throw new IllegalStateException();
            }
        };

        assertLine("recordInteraction", () -> Assert.assertNotNull(countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTools(broken))), "toolCount:[0]");
    }

    /**
     * A text or a name that is longer than its limit is cut, and no line of any level quotes it: the line about it says only how
     * long it is, and the line about the stored events how many they are.
     */
    @Test
    public void aTextThatIsCut_isNotQuoted() {
        List<String> all = new CopyOnWriteArrayList<>();
        CountlyConfig config = TestUtils.createBaseConfig().setLoggingEnabled(true).setLogListener((message, level) -> all.add(message));
        config.setEventQueueSizeToSend(1000);
        config.ai.setObservabilityLevel(2);
        countly = new Countly().init(config);
        String text = "my card is 4111 " + new String(new char[300]).replace('\0', 'x');
        AiToolCall tool = new AiToolCall("search").setError(text).setArguments(TestUtils.map(text, 1));

        countly.ai().recordInteraction(new AiInteraction().setModel("gpt-4o").setTextInput(text).setError(text).setProviderMetadata(TestUtils.map(text, text)).setTools(Collections.singletonList(tool)));
        countly.ai().recordFeedback(new AiFeedback("run-1", AiRating.THUMBS_DOWN).setComment(text));

        int cuts = 0;
        for (String line : all) {
            Assert.assertFalse(line, line.contains("my card is 4111"));
            cuts += line.contains("of [" + text.length() + "] characters is longer than the ") ? 1 : 0;
        }
        Assert.assertEquals(6, cuts);
        Assert.assertTrue(all.toString(), all.contains("[CountlyStore] recordEventsToEventQueue, event count:[3]"));
    }

    /**
     * Starts a new SDK instance with the config and keeps the lines of its AI classes.
     */
    private void init(CountlyConfig config) {
        config.setLogListener((message, level) -> {
            if (level == ModuleLog.LogLevel.Info && (message.startsWith("[Ai]") || message.startsWith("[ModuleAi]"))) {
                lines.add(message);
            }
        });
        countly = new Countly().init(config);
    }

    /**
     * A call with every text a call can carry.
     */
    private static AiInteraction interactionWithTexts() {
        return new AiInteraction()
            .setModel("gpt-4o")
            .setProvider("azure")
            .setStatus(AiStatus.SUCCESS)
            .setRunId("run-1")
            .setThreadId("thread-1")
            .setUsage(new AiUsage().setInput(1).setOutput(2))
            .setTextInput("asked text")
            .setTextOutput("answered text")
            .setTextReasoning("reasoned text")
            .setError("error text")
            .setTools(Collections.singletonList(new AiToolCall("search").setArguments(TestUtils.map("customer", "argument text"))));
    }

    /**
     * The lines that are logged while the call runs.
     */
    private List<String> linesOf(Runnable call) {
        lines.clear();
        call.run();
        return new ArrayList<>(lines);
    }

    /**
     * Runs the call and asserts its one line: it opens with the method, holds the details and quotes no text.
     */
    private void assertLine(String method, Runnable call, String... details) {
        List<String> logged = linesOf(call);
        Assert.assertEquals(method + " " + logged, 1, logged.size());
        String line = logged.get(0);
        Assert.assertTrue(line, line.startsWith("[Ai] Calling " + method + ", "));
        for (String detail : details) {
            Assert.assertTrue(detail + " is missing in " + line, line.contains(detail));
        }
        for (String text : TEXTS) {
            Assert.assertFalse(text + " is quoted in " + line, line.contains(text));
        }
    }
}
