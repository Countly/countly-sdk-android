package ly.count.android.plugins

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider

import java.nio.file.Path
import java.util.regex.Pattern

class UploadSymbolsPluginExtension {
  String app_key = ""
  String server = ""
  /**
   * The mapping file to upload, relative to the build directory. The upload does not build it: run on its
   * own, it sends the file that is there. When the same run builds it, the upload comes after R8. For
   * another shrinker, set that order yourself, with mustRunAfter on uploadJavaSymbols.
   */
  String mappingFile = "outputs/mapping/release/mapping.txt"
  String dumpSymsPath = "/usr/bin"
  /**
   * Directory of .so files to dump, relative to the build directory, where BUILD_TYPE stands for the
   * variant's build type. Unset means the libraries AGP merges for the variant, which is what the APK
   * ships: the module's own, still unstripped, plus the ones pulled out of AARs.
   *
   * The upload builds nothing in this directory. When the same run does, the upload comes after the
   * tasks of the Android Gradle plugin in the same module that write there. For a task of another module
   * or of your own, set that order yourself, with mustRunAfter on the upload of the variant:
   * uploadNativeSymbolsRelease, or uploadNativeSymbols when that is the only one.
   */
  String nativeObjectFilesDir = null
  String noteJava = "sdk-plugin automatic upload of mapping.txt"
  String noteNative = "sdk-plugin automatic upload of breakpad symbols"
  /**
   * Seconds to wait for the server to take more of the file, or to answer once the file is on its way,
   * before the upload fails the build. The whole upload may take longer than that. At least 1.
   */
  int uploadTimeout = SymbolUploadClient.DEFAULT_TIMEOUT_SECONDS
}

class UploadSymbolsPlugin implements Plugin<Project> {
  /**
   * The folders of the build directory that hold what the uploads send, and the tasks of the Android Gradle
   * plugin that write them. %s stands for the variant, the name of the next folder. Below cxx that folder is
   * a native build type, which tells neither the task nor the variant, so every native build of the module
   * counts. With core library desugaring, AGP 9 leaves the writing of the mapping file to L8.
   */
  private static final Map<String, String> AGP_TASKS = [
      'intermediates/cmake'                     : 'externalNativeBuild%s',
      'intermediates/cxx'                       : '(configure|build)(CMake|NdkBuild|Ninja).+|externalNativeBuild(?!Clean).+',
      'intermediates/library_and_local_jars_jni': 'copy%sJniLibsProjectAndLocalJars',
      'intermediates/library_jni'               : 'copy%sJniLibsProjectOnly',
      'intermediates/merged_jni_libs'           : 'merge%sJniLibFolders',
      'intermediates/merged_native_libs'        : 'merge%sNativeLibs',
      'intermediates/ndkBuild'                  : 'externalNativeBuild%s',
      'intermediates/ninja'                     : 'externalNativeBuild%s',
      'intermediates/prefab_package'            : 'prefab%sPackage',
      'intermediates/stripped_native_libs'      : 'strip%sDebugSymbols',
      'outputs/mapping'                         : 'minify%sWithR8|l8DexDesugarLib%s',
  ]

  void apply(Project project) {
    def ext = project.extensions.create('countly', UploadSymbolsPluginExtension)
    project.tasks.register('uploadJavaSymbols') {
      group = "countly"
      description = "Upload Java minification mapping file mapping.txt to Countly server"

      // Resolve project/extension values at configuration time to avoid
      // capturing non-serializable Project reference in task actions
      def buildVersion = project.android.defaultConfig.versionName?.toString()
      def appKey = ext.app_key
      def serverUrl = ext.server
      def noteJava = ext.noteJava
      def uploadTimeout = ext.uploadTimeout
      def mappingFilePath = "${project.buildDir}/${ext.mappingFile}"
      // An order and not a dependency: a build started by the upload could replace the mapping file of the app that shipped.
      mustRunAfter { agpTasksWriting(project, new File(mappingFilePath)) }

      if (!appKey || !serverUrl) {
        logger.warn("[Countly] uploadJavaSymbols: 'app_key' or 'server' is empty. " +
            "Make sure the countly block is configured before this task is realized. " +
            "Disabling task.")
        enabled = false
      }

      doLast {
        SymbolUploadClient.requireTimeout('uploadJavaSymbols', uploadTimeout)
        String url = SymbolUploadClient.endpointUrl(serverUrl)
        logger.debug("uploadJavaSymbols, Version name:[ {} ], Upload symbol url:[ {} ], Mapping file path:[ {} ]", buildVersion, url, mappingFilePath)
        File file = new File(mappingFilePath)
        if (!file.exists()) {
          throw new GradleException("uploadJavaSymbols: mapping file not found at ${mappingFilePath}")
        }
        Map<String, String> fields = [
            platform: "android",
            app_key : appKey,
            build   : buildVersion ?: "",
            note    : noteJava,
        ]
        SymbolUploadClient.Result response
        try {
          response = SymbolUploadClient.upload(url, file, "text/plain", fields, uploadTimeout)
        } catch (IOException e) {
          throw new GradleException("uploadJavaSymbols: uploading ${file.name} to ${url} failed: ${e.message}", e)
        }
        if (!response.successful) {
          String responseBody = response.body.empty ? "no response body" : response.body
          throw new GradleException("uploadJavaSymbols: uploading ${file.name} to ${url} failed with HTTP ${response.statusCode}: ${responseBody}")
        }
        logger.debug("File upload successful")
      }
    }

    // Native symbols come from one task per application variant, fed by the libraries AGP merges for
    // that variant. Running the task builds those libraries first, so it can never dump a stale .so
    // that no longer matches the APK, and the directory includes what AARs contribute, such as
    // libcountly_native.so. AGP publishes it as SingleArtifact.MERGED_NATIVE_LIBS since 8.1; on older
    // versions, or outside an application module, a single task reads nativeObjectFilesDir as before.
    def components = project.extensions.findByName('androidComponents')
    def mergedNativeLibs = mergedNativeLibsArtifact(components)
    if (project.plugins.hasPlugin('com.android.application') && mergedNativeLibs != null) {
      def everyRelease = project.tasks.register('uploadNativeSymbols') {
        group = "countly"
        description = "Upload breakpad symbols of every release variant to Countly server"
      }
      components.onVariants(components.selector().all()) { variant ->
        String variantName = variant.name
        def upload = registerNativeUpload(project, ext, "uploadNativeSymbols${variantName.capitalize()}",
            variantName, variant.buildType ?: variantName,
            variant.artifacts.get(mergedNativeLibs), variant.outputs.first().versionName)
        if (variant.buildType == 'release') {
          everyRelease.configure { dependsOn upload }
        }
      }
    } else {
      if (components != null && mergedNativeLibs == null) {
        project.logger.warn("[Countly] This Android Gradle plugin predates SingleArtifact.MERGED_NATIVE_LIBS (AGP 8.1). " +
            "uploadNativeSymbols reads nativeObjectFilesDir and does not build the libraries first; run it right after assembling.")
      }
      registerNativeUpload(project, ext, 'uploadNativeSymbols', 'release', 'release', null, null)
    }
  }

  /**
   * Registers the upload of one variant's symbols. The configuration closure runs when the task is
   * realized, after the build script has run its countly block, so the extension is complete by then.
   * mergedLibs and variantVersionName are null on the fallback path, where AGP offers neither.
   *
   * The countly block is one block for the whole project, so its values are conventions rather than
   * set values: a build that gives one variant its own app_key or server, by configuring that
   * variant's task, keeps it whichever way round Gradle happens to run the two configurations.
   */
  private static TaskProvider<UploadNativeSymbolsTask> registerNativeUpload(Project project, UploadSymbolsPluginExtension ext,
      String taskName, String variantName, String buildType, Provider<Directory> mergedLibs, Provider<String> variantVersionName) {
    project.tasks.register(taskName, UploadNativeSymbolsTask) { task ->
      task.description = "Upload breakpad symbols of the ${variantName} variant to Countly server"
      task.server.convention(ext.server)
      task.appKey.convention(ext.app_key)
      task.note.convention(ext.noteNative)
      task.uploadTimeout.convention(ext.uploadTimeout)
      task.dumpSymsPath.convention(ext.dumpSymsPath)
      task.workDir.set(project.layout.buildDirectory.dir("intermediates/countly/${variantName}"))

      String defaultVersionName = project.android.defaultConfig.versionName
      task.versionName.convention(variantVersionName != null ? variantVersionName.orElse(defaultVersionName) : defaultVersionName)

      if (ext.nativeObjectFilesDir != null) {
        task.nativeLibs.convention(project.layout.buildDirectory.dir(BreakpadSymbols.substituteBuildType(ext.nativeObjectFilesDir, buildType)))
      } else if (mergedLibs != null) {
        task.nativeLibs.convention(mergedLibs)
      } else {
        task.nativeLibs.convention(project.layout.buildDirectory.dir("intermediates/merged_native_libs/${buildType}"))
      }
      // An order and not a dependency, so that the upload builds nothing in a folder it was only pointed at.
      task.mustRunAfter { nativeLibsTasks(project, task) }
    }
  }

  /**
   * The names of the Android Gradle plugin's tasks that write the folder of this upload. None when the
   * folder comes from the task that builds it: that sets the order already, and Gradle may refuse to tell
   * the folder before that task ran.
   */
  private static Collection<String> nativeLibsTasks(Project project, UploadNativeSymbolsTask upload) {
    boolean handedOver = upload.inputs.files.buildDependencies.getDependencies(upload)
    handedOver ? [] : agpTasksWriting(project, upload.nativeLibs.orNull?.asFile)
  }

  /**
   * The names of the Android Gradle plugin's tasks that write this file or folder, null for none. The path
   * alone tells them: Gradle configures a task before it shows its outputs, and a task that the run has no
   * use for may fail at that.
   */
  private static Collection<String> agpTasksWriting(Project project, File output) {
    Path build = project.layout.buildDirectory.get().asFile.toPath()
    Path path = output?.toPath()?.normalize()
    if (!path?.startsWith(build)) {
      return []
    }
    def (String area, String kind, String variant) = build.relativize(path)*.toString()
    String names = AGP_TASKS.getOrDefault(area + '/' + kind, '')
    Pattern writers = ~names.replace('%s', variant ? Pattern.quote(variant.capitalize()) : '.+')
    project.tasks.names.findAll { it ==~ writers }
  }

  /** SingleArtifact.MERGED_NATIVE_LIBS, or null when this AGP is too old to have it. */
  private static Object mergedNativeLibsArtifact(Object components) {
    if (components == null) {
      return null
    }
    try {
      return Class.forName('com.android.build.api.artifact.SingleArtifact$MERGED_NATIVE_LIBS', true, components.class.classLoader)
          .getField('INSTANCE').get(null)
    } catch (ReflectiveOperationException ignored) {
      return null
    }
  }
}
