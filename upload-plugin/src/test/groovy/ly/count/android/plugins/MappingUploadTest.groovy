package ly.count.android.plugins

import com.sun.net.httpserver.HttpServer
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.assertTrue

/** Verifies what the upload of the mapping file sends for the values a build script gives. */
class MappingUploadTest {
  @Rule
  public TemporaryFolder temp = new TemporaryFolder()

  @Test
  void sendsAVersionNameWithAVariableInIt() {
    int minor = 5

    String body = uploadedWith("1.${minor}")

    assertTrue(body, body.contains('name="build"\r\n\r\n1.5\r\n'))
  }

  /** Runs the upload in a project with this version name and returns the body the server got. */
  private String uploadedWith(Object versionName) {
    String body = null
    HttpServer server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
    server.createContext('/') { exchange ->
      body = exchange.requestBody.getText('UTF-8')
      exchange.sendResponseHeaders(200, -1)
      exchange.close()
    }
    server.start()
    try {
      Project project = ProjectBuilder.builder().withProjectDir(temp.root).build()
      project.extensions.add('android', [defaultConfig: [versionName: versionName]])
      project.pluginManager.apply(UploadSymbolsPlugin)
      project.extensions.getByName('countly').app_key = 'key'
      project.extensions.getByName('countly').server = "http://127.0.0.1:${server.address.port}"
      File mapping = new File(project.buildDir, 'outputs/mapping/release/mapping.txt')
      mapping.parentFile.mkdirs()
      mapping.text = 'a.b.C -> a.a:'

      def task = project.tasks.getByName('uploadJavaSymbols')
      task.actions.each { it.execute(task) }
    } finally {
      server.stop(0)
    }
    body
  }
}
