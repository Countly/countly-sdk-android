package ly.count.android.sdk;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

@RunWith(AndroidJUnit4.class)
public class BreadcrumbHelperTests {

    /**
     * "addBreadcrumb"
     * should add a breadcrumb to the breadcrumb list.
     */
    @Test
    public void addBreadcrumb() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(5, new ModuleLog());
        breadcrumbHelper.addBreadcrumb("test", 10, 5);
        Assert.assertEquals(list("test"), breadcrumbHelper.getBreadcrumbs());
    }

    /**
     * "addBreadcrumb" with empty string
     * should not add an empty string to the breadcrumb list.
     */
    @Test(expected = AssertionError.class)
    public void addBreadcrumb_emptyString() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(5, new ModuleLog());
        breadcrumbHelper.addBreadcrumb("", 10, 5);
    }

    /**
     * "addBreadcrumb" with null
     * should not add a null string to the breadcrumb list.
     */
    @Test(expected = AssertionError.class)
    public void addBreadcrumb_null() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(5, new ModuleLog());
        breadcrumbHelper.addBreadcrumb(null, 10, 5);
    }

    /**
     * "addBreadcrumb" with a string that exceeds the character limit
     * should add the string to the breadcrumb list, but only the first n characters.
     */
    @Test
    public void addBreadcrumb_exceedsCharacterLimit() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(5, new ModuleLog());
        breadcrumbHelper.addBreadcrumb("Test", 2, 5);
        Assert.assertEquals(list("Te"), breadcrumbHelper.getBreadcrumbs());
    }

    /**
     * "addBreadcrumb" with a string that exceeds the breadcrumb limit
     * should add the string to the breadcrumb list, but first remove the oldest breadcrumb.
     */
    @Test
    public void addBreadcrumb_exceedsLimit() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(2, new ModuleLog());
        breadcrumbHelper.addBreadcrumb("Test", 3, 2);
        Assert.assertEquals(list("Tes"), breadcrumbHelper.getBreadcrumbs());
        breadcrumbHelper.addBreadcrumb("Doggy", 3, 2);
        Assert.assertEquals(list("Tes", "Dog"), breadcrumbHelper.getBreadcrumbs());
        breadcrumbHelper.addBreadcrumb("Geralt", 3, 2);
        Assert.assertEquals(list("Dog", "Ger"), breadcrumbHelper.getBreadcrumbs());
    }

    /**
     * "addBreadcrumb" after the limit was lowered, as the server can do while the SDK runs
     * should remove every oldest breadcrumb over the new limit, not only one.
     */
    @Test
    public void addBreadcrumb_limitLowered() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(5, new ModuleLog());
        for (String breadcrumb : new String[] { "1", "2", "3", "4", "5" }) {
            breadcrumbHelper.addBreadcrumb(breadcrumb, 10, 5);
        }
        breadcrumbHelper.addBreadcrumb("6", 10, 2);
        Assert.assertEquals(list("5", "6"), breadcrumbHelper.getBreadcrumbs());
    }

    /**
     * "getBreadcrumbs"
     * should return a copy, so a crash report keeps its breadcrumbs while other threads add more, and reading it never
     * fails.
     */
    @Test
    public void getBreadcrumbs_whileOtherThreadsAdd() throws InterruptedException {
        //stub only, as a mock that remembers every call runs out of memory here
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(100, mock(ModuleLog.class, withSettings().stubOnly()));
        for (int i = 0; i < 100; i++) {
            breadcrumbHelper.addBreadcrumb("step", 10, 100);
        }
        AtomicBoolean adding = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Thread thread = new Thread(() -> {
                try {
                    while (adding.get()) {
                        breadcrumbHelper.addBreadcrumb("step", 10, 100);
                    }
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            threads.add(thread);
            thread.start();
        }

        try {
            for (int i = 0; i < 2000; i++) {
                for (String breadcrumb : breadcrumbHelper.getBreadcrumbs()) {
                    Assert.assertEquals("step", breadcrumb);
                }
            }
        } finally {
            adding.set(false);
            for (Thread thread : threads) {
                thread.join();
            }
        }
        Assert.assertNull(failure.get());
        Assert.assertEquals(100, breadcrumbHelper.getBreadcrumbs().size());
    }

    /**
     * "clearBreadcrumbs"
     * should clear the breadcrumb list.
     */
    @Test
    public void clearBreadcrumbs() {
        BreadcrumbHelper breadcrumbHelper = new BreadcrumbHelper(2, new ModuleLog());
        breadcrumbHelper.addBreadcrumb("Test", 3, 2);
        Assert.assertEquals(list("Tes"), breadcrumbHelper.getBreadcrumbs());
        breadcrumbHelper.clearBreadcrumbs();
        Assert.assertEquals(list(), breadcrumbHelper.getBreadcrumbs());
    }

    private List<String> list(String... breadcrumbs) {
        if (breadcrumbs == null) {
            return new ArrayList<>();
        }
        return Arrays.asList(breadcrumbs);
    }
}
