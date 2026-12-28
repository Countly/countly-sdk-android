package ly.count.android.plugins

import com.sun.net.httpserver.HttpServer
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import java.util.concurrent.CopyOnWriteArrayList

import static org.junit.Assert.assertEquals
import static org.junit.Assert.assertTrue

/** Verifies that the native upload comes after the tasks that write the folder it reads, and starts none of them itself. */
class NativeUploadOrderTest {
  @Rule
  public TemporaryFolder temp = new TemporaryFolder()

  @Test
  void uploadsLibrariesThatTheSameRunMerges() {
    Assume.assumeTrue('dump_syms is a shell script here', File.separator == '/')
    List<String> uploads = new CopyOnWriteArrayList<>()
    HttpServer server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 0)
    server.createContext('/') { exchange ->
      uploads << exchange.requestBody.getText('ISO-8859-1')
      exchange.sendResponseHeaders(200, -1)
      exchange.close()
    }
    server.start()
    try {
      writeBuildThatMergesALibrary(server.address.port)

      ['stored', 'reused'].each {
        BuildResult result = GradleRunner.create().withProjectDir(temp.root).withPluginClasspath()
            .withArguments('mergeReleaseNativeLibs', 'uploadNativeSymbols', '--configuration-cache').build()

        assertEquals([':mergeReleaseNativeLibs', ':uploadNativeSymbols'], result.taskPaths(TaskOutcome.SUCCESS))
        assertTrue(result.output, result.output.contains("Configuration cache entry ${it}"))
      }
      assertEquals(2, uploads.size())
      uploads.each { assertTrue(it, it.contains('name="platform"\r\n\r\nandroid_native\r\n')) }
    } finally {
      server.stop(0)
    }
  }

  @Test
  void comesAfterTheMergeOfItsVariantByDefault() {
    Project project = projectWithPlugin()
    Task merge = taskWriting(project, 'mergeReleaseNativeLibs', 'intermediates/merged_native_libs/release/out')
    taskWriting(project, 'mergeDebugNativeLibs', 'intermediates/merged_native_libs/debug/out')
    taskWriting(project, 'stripReleaseDebugSymbols', 'intermediates/stripped_native_libs/release/out')

    assertOnlyOrderedAfter([merge], project)
  }

  @Test
  void comesAfterEveryAgpTaskThatWritesTheFolderOfTheOption() {
    Project project = projectWithPlugin()
    project.extensions.getByName('countly').nativeObjectFilesDir = 'intermediates/cxx/RelWithDebInfo'
    List<Task> writers = [
        taskWriting(project, 'buildCMakeRelWithDebInfo[arm64-v8a]', 'intermediates/cxx/RelWithDebInfo/2g68un3x/obj/arm64-v8a'),
        taskWriting(project, 'configureCMakeRelWithDebInfo[arm64-v8a]', 'intermediates/cxx/RelWithDebInfo/2g68un3x/logs/arm64-v8a'),
        taskWriting(project, 'externalNativeBuildRelease', 'intermediates/cxx'),
    ]
    taskWriting(project, 'buildCMakeDebug[arm64-v8a]', 'intermediates/cxx/Debug/4k1x6s3a/obj/arm64-v8a')
    taskWriting(project, 'mergeReleaseNativeLibs', 'intermediates/merged_native_libs/release/out')

    assertOnlyOrderedAfter(writers, project)
  }

  @Test
  void knowsEveryAgpTaskThatWritesLibraries() {
    Project project = projectWithPlugin()
    project.extensions.getByName('countly').nativeObjectFilesDir = 'intermediates'
    List<Task> writers = ['configureCMakeRelWithDebInfo[arm64-v8a]', 'buildCMakeRelWithDebInfo[arm64-v8a]', 'configureNdkBuildRelease[x86]',
        'buildNdkBuildRelease[x86]', 'externalNativeBuildRelease', 'mergeReleaseJniLibFolders', 'mergeFreeReleaseNativeLibs',
        'stripReleaseDebugSymbols'].collect { taskWriting(project, it, "intermediates/${it}") }
    taskWriting(project, 'compileReleaseJavaWithJavac', 'intermediates/javac')

    assertOnlyOrderedAfter(writers, project)
  }

  @Test
  void readsAFolderOutsideTheBuildFolder() {
    Project project = projectWithPlugin()
    project.extensions.getByName('countly').nativeObjectFilesDir = '../../prebuilt/BUILD_TYPE'
    taskWriting(project, 'mergeReleaseNativeLibs', 'intermediates/merged_native_libs/release/out')

    assertOnlyOrderedAfter([], project)
    assertEquals(new File(temp.root.canonicalFile, 'prebuilt/release'), upload(project).nativeLibs.get().asFile.canonicalFile)
  }

  @Test
  void leavesTasksAloneThatTheRunHasNoUseFor() {
    Project project = projectWithPlugin()
    project.tasks.register('publishToStore') { throw new GradleException('configured without need') }

    assertOnlyOrderedAfter([], project)
  }

  /** Asserts which tasks the native upload waits for when they are part of the run, and that it makes none part of it. */
  private static void assertOnlyOrderedAfter(List<Task> expected, Project project) {
    Task upload = upload(project)
    assertEquals(expected as Set, upload.mustRunAfter.getDependencies(upload))
    assertEquals([] as Set, upload.taskDependencies.getDependencies(upload))
  }

  /** The native upload task of the project. */
  private static UploadNativeSymbolsTask upload(Project project) {
    project.tasks.getByName('uploadNativeSymbols') as UploadNativeSymbolsTask
  }

  /** Adds a task with this name that says it writes this folder below the build folder. */
  private static Task taskWriting(Project project, String name, String folder) {
    project.tasks.create(name) { outputs.dir(project.layout.buildDirectory.dir(folder)) }
  }

  /** A project below the test's folder with the plugin applied and the one value the plugin reads from the android block. */
  private Project projectWithPlugin() {
    Project project = ProjectBuilder.builder().withProjectDir(temp.newFolder('app')).build()
    project.extensions.add('android', [defaultConfig: [versionName: '1.0']])
    project.pluginManager.apply(UploadSymbolsPlugin)
    project
  }

  /** Writes a build whose merge task creates a library where AGP does, and that uploads to this port of the machine. */
  private void writeBuildThatMergesALibrary(int port) {
    temp.newFile('settings.gradle')
    temp.newFile('dump_syms').with {
      text = '#!/bin/sh\necho "MODULE Linux arm64 A139F3051119770088C62C06AD1B2B800 libproof.so"\n'
      executable = true
    }
    temp.newFile('build.gradle').text = """
        plugins { id 'ly.count.android.plugins.upload-symbols' }
        extensions.add('android', [defaultConfig: [versionName: '1.0']])
        countly {
          server 'http://127.0.0.1:${port}'
          app_key 'key'
          dumpSymsPath projectDir.path
        }
        tasks.register('mergeReleaseNativeLibs') {
          def merged = layout.buildDirectory.dir('intermediates/merged_native_libs/release/out')
          outputs.dir(merged)
          outputs.upToDateWhen { false }
          doLast { new File(merged.get().asFile, 'libproof.so').text = 'library' }
        }
        """.stripIndent()
  }
}
