package ly.count.android.plugins

import com.sun.net.httpserver.HttpServer
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import java.util.concurrent.CountDownLatch

import static org.junit.Assert.assertEquals
import static org.junit.Assert.assertTrue
import static org.junit.Assert.fail

/** Verifies that uploadTimeout of the countly block reaches both uploads, and what they do with a wrong value. */
class UploadTimeoutOptionTest {
  @Rule
  public TemporaryFolder temp = new TemporaryFolder()

  @Test
  void defaultsToFiveMinutes() {
    Project project = projectWithPlugin()

    assertEquals(300, project.extensions.getByName('countly').uploadTimeout)
    assertEquals(300, project.tasks.getByName('uploadNativeSymbols').uploadTimeout.get())
    assertEquals(300, project.tasks.create('uploadOwnSymbols', UploadNativeSymbolsTask).uploadTimeout.get())
  }

  @Test
  void reachesTheNativeUpload() {
    Project project = projectWithPlugin()
    project.extensions.getByName('countly').uploadTimeout = 7

    assertEquals(7, project.tasks.getByName('uploadNativeSymbols').uploadTimeout.get())
  }

  @Test
  void limitsTheMappingFileUpload() {
    CountDownLatch testOver = new CountDownLatch(1)
    HttpServer silent = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
    silent.createContext('/') { testOver.await() }
    silent.start()
    try {
      Project project = projectWithPlugin()
      project.extensions.getByName('countly').with {
        app_key = 'key'
        server = "http://127.0.0.1:${silent.address.port}"
        uploadTimeout = 1
      }
      File mapping = new File(project.buildDir, 'outputs/mapping/release/mapping.txt')
      mapping.parentFile.mkdirs()
      mapping.text = 'a.b.C -> a.a:'

      String message = failureOf(project, 'uploadJavaSymbols')
      assertTrue(message, message.endsWith('no progress for 1 s, the limit set by countly { uploadTimeout }'))
    } finally {
      testOver.countDown()
      silent.stop(0)
    }
  }

  @Test
  void refusesALimitBelowOneSecondBeforeAnyWork() {
    Project project = projectWithPlugin()
    project.extensions.getByName('countly').with {
      app_key = 'key'
      server = 'http://127.0.0.1:9'
      uploadTimeout = 0
    }

    ['uploadJavaSymbols', 'uploadNativeSymbols'].each {
      assertEquals("${it}: countly { uploadTimeout } is 0, but it has to be at least 1 second.".toString(), failureOf(project, it))
    }
  }

  /** Runs the task and returns the message it fails with. */
  private static String failureOf(Project project, String taskName) {
    def task = project.tasks.getByName(taskName)
    try {
      task.actions.each { it.execute(task) }
    } catch (GradleException e) {
      return e.message
    }
    fail("expected ${taskName} to fail")
  }

  /** A project with the plugin applied and the one value the plugin reads from the android block. */
  private Project projectWithPlugin() {
    Project project = ProjectBuilder.builder().withProjectDir(temp.root).build()
    project.extensions.add('android', [defaultConfig: [versionName: '1.0']])
    project.pluginManager.apply(UploadSymbolsPlugin)
    project
  }
}
