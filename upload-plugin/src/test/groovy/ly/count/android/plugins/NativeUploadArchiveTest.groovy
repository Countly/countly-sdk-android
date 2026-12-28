package ly.count.android.plugins

import org.apache.tools.ant.util.JAXPUtils
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import java.lang.reflect.Field
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory

import static org.junit.Assert.assertEquals
import static org.junit.Assert.assertTrue

/** Verifies the archive that the native upload packs and sends. */
class NativeUploadArchiveTest {
  private static final String DEBUG_ID = 'A139F3051119770088C62C06AD1B2B800'

  @Rule
  public TemporaryFolder temp = new TemporaryFolder()
  @Rule
  public UploadRecorder server = new UploadRecorder()

  @Before
  void needsAShell() {
    Assume.assumeTrue('dump_syms is a shell script here', File.separator == '/')
  }

  @Test
  void holdsTheSymbolStoreAndNothingElse() {
    String longName = "lib${'n' * 60}.so"

    File archive = uploadSymbolsOf('libproof.so', longName)

    assertEquals(["symbols/libproof.so/${DEBUG_ID}/libproof.so.sym".toString(), "symbols/${longName}/${DEBUG_ID}/${longName}.sym".toString()] as Set,
        filesIn(archive))
    assertEquals("MODULE Linux arm64 ${DEBUG_ID} libproof.so\n".toString(),
        outputOf('tar', '-xzOf', archive.path, "symbols/libproof.so/${DEBUG_ID}/libproof.so.sym"))
    assertTrue(server.bodies.first().contains(archive.getText('ISO-8859-1')))
  }

  @Test
  void isPackedWhateverXmlParserAnEarlierBuildLeftInAnt() {
    Field parserOfTheDaemon = JAXPUtils.getDeclaredField('nsParserFactory')
    parserOfTheDaemon.accessible = true
    Object original = parserOfTheDaemon.get(null)
    parserOfTheDaemon.set(null, new ParserOfAnotherBuild())
    try {
      File archive = uploadSymbolsOf('libproof.so')

      assertEquals(["symbols/libproof.so/${DEBUG_ID}/libproof.so.sym".toString()] as Set, filesIn(archive))
      assertEquals(1, server.bodies.size())
    } finally {
      parserOfTheDaemon.set(null, original)
    }
  }

  /** Runs the native upload in a project with these libraries and returns the archive it sent. */
  private File uploadSymbolsOf(String... libraries) {
    temp.newFile('dump_syms').with {
      text = "#!/bin/sh\necho \"MODULE Linux arm64 ${DEBUG_ID} \$(basename \"\$1\")\"\n"
      executable = true
    }
    Project project = ProjectBuilder.builder().withProjectDir(temp.root).build()
    project.extensions.add('android', [defaultConfig: [versionName: '1.0']])
    project.pluginManager.apply(UploadSymbolsPlugin)
    project.extensions.getByName('countly').with {
      app_key = 'key'
      server = this.server.url
      dumpSymsPath = temp.root.path
    }
    UploadNativeSymbolsTask task = project.tasks.getByName('uploadNativeSymbols') as UploadNativeSymbolsTask
    task.nativeLibs.get().asFile.mkdirs()
    libraries.each { new File(task.nativeLibs.get().asFile, it).text = 'library' }

    task.actions.each { it.execute(task) }

    new File(task.workDir.get().asFile, 'symbols.tar.gz')
  }

  /** The paths of the files in the archive, as the tar of this machine lists them. */
  private static Set<String> filesIn(File archive) {
    outputOf('tar', '-tzf', archive.path).readLines().findAll { !it.endsWith('/') } as Set
  }

  /** Runs a program and returns what it prints. */
  private static String outputOf(String... command) {
    new ProcessBuilder(command).redirectErrorStream(true).start().inputStream.text
  }

  /** The XML parsers of a build that is over: of no use to a build with class loaders of its own. */
  private static class ParserOfAnotherBuild extends SAXParserFactory {
    @Override
    SAXParser newSAXParser() {
      throw new ClassCastException('a parser of another build')
    }

    @Override
    void setFeature(String name, boolean value) {
    }

    @Override
    boolean getFeature(String name) {
      false
    }
  }
}
