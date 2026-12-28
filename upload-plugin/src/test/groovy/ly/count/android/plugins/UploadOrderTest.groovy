package ly.count.android.plugins

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskProvider
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.assertEquals
import static org.junit.Assert.assertTrue

/** Verifies that both uploads come after the tasks that write what they send, and neither start nor configure any other. */
class UploadOrderTest {
  /** The tasks with which the Android Gradle plugin builds the native code of a module, of any version, tool and variant. */
  private static final List<String> NATIVE_BUILDS = [
      'configureCMakeRelWithDebInfo[arm64-v8a]', 'buildCMakeRelWithDebInfo[arm64-v8a]', 'configureCMakeDebug[x86]-2', 'buildCMakeDebug[x86]-2',
      'configureNdkBuildRelease[arm64-v8a]', 'buildNdkBuildRelease[arm64-v8a]', 'configureNinjaRelease[arm64-v8a]-2', 'buildNinjaRelease[arm64-v8a]-2',
      'externalNativeBuildRelease', 'externalNativeBuildFreeRelease', 'externalNativeBuildDebug', 'externalNativeBuildDebugAndroidTest']

  @Rule
  public TemporaryFolder temp = new TemporaryFolder()
  @Rule
  public UploadRecorder server = new UploadRecorder()

  @Test
  void uploadsLibrariesThatTheSameRunMerges() {
    Assume.assumeTrue('dump_syms is a shell script here', File.separator == '/')

    assertUploadsWhatTheSameRunWrites('mergeReleaseNativeLibs', 'uploadNativeSymbols', 'android_native')
  }

  @Test
  void uploadsTheMappingFileThatTheSameRunWrites() {
    assertUploadsWhatTheSameRunWrites('minifyReleaseWithR8', 'uploadJavaSymbols', 'android')
  }

  @Test
  void mappingUploadComesAfterTheAgpTasksThatWriteItsFile() {
    [
        'outputs/mapping/release/mapping.txt'           : ['minifyReleaseWithR8', 'l8DexDesugarLibRelease'],
        'outputs/mapping/freeRelease/mapping.txt'       : ['minifyFreeReleaseWithR8', 'l8DexDesugarLibFreeRelease'],
        'outputs/../outputs/mapping/release/mapping.txt': ['minifyReleaseWithR8', 'l8DexDesugarLibRelease'],
        'outputs/proguard/release/mapping/mapping.txt'  : [],
        '../mapping.txt'                                : [],
    ].each { String file, List<String> writers ->
      Project project = projectOfAgp(writers)
      project.extensions.getByName('countly').mappingFile = file
      Task upload = project.tasks.getByName('uploadJavaSymbols')

      assertEquals(file, writers as Set, tasksBefore(upload))
      assertEquals(file, [] as Set, tasksStartedBy(upload))
    }
  }

  @Test
  void nativeUploadComesAfterTheAgpTasksThatWriteItsFolder() {
    [
        [null, ['mergeReleaseNativeLibs']],
        ['intermediates/merged_native_libs/BUILD_TYPE', ['mergeReleaseNativeLibs']],
        ['intermediates/merged_native_libs/debug', ['mergeDebugNativeLibs']],
        ['outputs/../intermediates/merged_native_libs/release', ['mergeReleaseNativeLibs']],
        ['intermediates/merged_native_libs/freeRelease/mergeFreeReleaseNativeLibs/out', ['mergeFreeReleaseNativeLibs']],
        ['intermediates/merged_native_libs', ['mergeReleaseNativeLibs', 'mergeFreeReleaseNativeLibs', 'mergeDebugNativeLibs', 'mergeDebugAndroidTestNativeLibs']],
        ['intermediates/merged_jni_libs/release', ['mergeReleaseJniLibFolders']],
        ['intermediates/stripped_native_libs/debug', ['stripDebugDebugSymbols']],
        ['intermediates/library_jni/release', ['copyReleaseJniLibsProjectOnly']],
        ['intermediates/library_and_local_jars_jni/release', ['copyReleaseJniLibsProjectAndLocalJars']],
        ['intermediates/prefab_package/release', ['prefabReleasePackage']],
        ['intermediates/cmake/release/obj', ['externalNativeBuildRelease']],
        ['intermediates/ndkBuild/release/obj/local', ['externalNativeBuildRelease']],
        ['intermediates/ninja/release/obj', ['externalNativeBuildRelease']],
        ['intermediates/cxx/RelWithDebInfo/2g68un3x/obj', NATIVE_BUILDS],
        ['intermediates/cxx', NATIVE_BUILDS],
        ['intermediates/javac/release', []],
        ['intermediates', []],
        ['../../prebuilt/BUILD_TYPE', []],
    ].each { String folder, List<String> writers ->
      Project project = projectOfAgp(writers)
      project.extensions.getByName('countly').nativeObjectFilesDir = folder

      assertEquals(folder, writers as Set, tasksBefore(upload(project)))
      assertEquals(folder, [] as Set, tasksStartedBy(upload(project)))
    }
  }

  @Test
  void nativeUploadComesAfterTheTasksThatWriteTheFolderSetOnTheTask() {
    Project project = projectOfAgp(['mergeFreeReleaseNativeLibs'])
    upload(project).nativeLibs = project.layout.buildDirectory.dir('intermediates/merged_native_libs/freeRelease')

    assertEquals(['mergeFreeReleaseNativeLibs'] as Set, tasksBefore(upload(project)))
    assertEquals([] as Set, tasksStartedBy(upload(project)))
  }

  @Test
  void leavesTheOrderToATaskThatHandsItsFolderOver() {
    Project project = projectOfAgp([])
    TaskProvider<UnpackLibraries> unpack = project.tasks.register('unpackLibraries', UnpackLibraries) {
      unpacked = project.layout.buildDirectory.dir('intermediates/merged_native_libs/release')
    }
    upload(project).nativeLibs = unpack.flatMap { it.unpacked }.map { it.dir('lib') }

    assertEquals([] as Set, tasksBefore(upload(project)))
    assertEquals(['unpackLibraries'] as Set, tasksStartedBy(upload(project)))
  }

  @Test
  void leavesAnUploadWithoutAFolderAlone() {
    Project project = projectOfAgp([])
    upload(project).nativeLibs = project.provider { null }

    assertEquals([] as Set, tasksBefore(upload(project)))
  }

  @Test
  void readsAFolderOutsideTheBuildFolder() {
    Project project = projectOfAgp([])
    project.extensions.getByName('countly').nativeObjectFilesDir = '../../prebuilt/BUILD_TYPE'

    assertEquals(new File(project.projectDir.parentFile.canonicalFile, 'prebuilt/release'), upload(project).nativeLibs.get().asFile.canonicalFile)
  }

  /** Asks for the upload and then for the task that writes what it sends, twice, and asserts that both runs turn that around and upload. */
  private void assertUploadsWhatTheSameRunWrites(String writer, String upload, String platform) {
    writeBuildThatUploads()

    ['stored', 'reused'].each {
      BuildResult result = GradleRunner.create().withProjectDir(temp.root).withPluginClasspath()
          .withArguments(upload, writer, '--configuration-cache').build()

      assertEquals([":${writer}", ":${upload}"]*.toString(), result.taskPaths(TaskOutcome.SUCCESS))
      assertTrue(result.output, result.output.contains("Configuration cache entry ${it}"))
    }
    assertEquals(2, server.bodies.size())
    server.bodies.each { assertTrue(it, it.contains("name=\"platform\"\r\n\r\n${platform}\r\n")) }
  }

  /** The names of the tasks that come before this one when they are part of the run. */
  private static Set<String> tasksBefore(Task task) {
    task.mustRunAfter.getDependencies(task)*.name as Set
  }

  /** The names of the tasks that this one makes part of the run. */
  private static Set<String> tasksStartedBy(Task task) {
    task.taskDependencies.getDependencies(task)*.name as Set
  }

  /** The native upload task of the project. */
  private static UploadNativeSymbolsTask upload(Project project) {
    project.tasks.getByName('uploadNativeSymbols') as UploadNativeSymbolsTask
  }

  /** A project with the plugin and tasks of the Android Gradle plugin, of which all but these fail when something configures them. */
  private Project projectOfAgp(List<String> usable) {
    Project project = ProjectBuilder.builder().withProjectDir(temp.newFolder()).build()
    project.extensions.add('android', [defaultConfig: [versionName: '1.0']])
    project.pluginManager.apply(UploadSymbolsPlugin)
    List<String> names = NATIVE_BUILDS + ['Release', 'FreeRelease', 'Debug', 'DebugAndroidTest'].collectMany {
      ["merge${it}NativeLibs", "merge${it}JniLibFolders", "strip${it}DebugSymbols", "copy${it}JniLibsProjectOnly", "copy${it}JniLibsProjectAndLocalJars",
       "prefab${it}Package", "externalNativeBuildClean${it}", "minify${it}WithR8", "l8DexDesugarLib${it}", "compile${it}JavaWithJavac"]*.toString()
    }
    names.each { String name ->
      project.tasks.register(name) {
        if (!usable.contains(name)) {
          throw new GradleException("${name} was configured without need")
        }
      }
    }
    project
  }

  /** Writes a build whose tasks create a library and a mapping file where AGP does, and that uploads to the recording server. */
  private void writeBuildThatUploads() {
    temp.newFile('settings.gradle')
    temp.newFile('dump_syms').with {
      text = '#!/bin/sh\necho "MODULE Linux arm64 A139F3051119770088C62C06AD1B2B800 libproof.so"\n'
      executable = true
    }
    temp.newFile('build.gradle').text = """
        plugins { id 'ly.count.android.plugins.upload-symbols' }
        extensions.add('android', [defaultConfig: [versionName: '1.0']])
        countly {
          server '${server.url}'
          app_key 'key'
          dumpSymsPath projectDir.path
        }
        tasks.register('mergeReleaseNativeLibs') {
          def merged = layout.buildDirectory.dir('intermediates/merged_native_libs/release/out')
          outputs.dir(merged)
          outputs.upToDateWhen { false }
          doLast { new File(merged.get().asFile, 'libproof.so').text = 'library' }
        }
        tasks.register('minifyReleaseWithR8') {
          def mapping = layout.buildDirectory.file('outputs/mapping/release/mapping.txt')
          outputs.file(mapping)
          outputs.upToDateWhen { false }
          doLast { mapping.get().asFile.text = 'a.b.C -> a.a:' }
        }
        """.stripIndent()
  }

  /** A task of an integrator's own that provides the libraries. */
  static abstract class UnpackLibraries extends DefaultTask {
    @OutputDirectory
    abstract DirectoryProperty getUnpacked()
  }
}
