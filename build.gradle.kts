import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    java
    alias(libs.plugins.intellij.platform)
    alias(libs.plugins.logchange)
    alias(libs.plugins.errorprone)
    alias(libs.plugins.spotless)
}

group = providers.gradleProperty("pluginGroup").get()
// An IDE offers a plugin from a custom repository only when its version is newer than the one installed, so every
// snapshot the Build publishes carries the Build's run number, -PsnapshotStamp, after the snapshot version.
version = providers.gradleProperty("pluginVersion").get().let { line ->
    val stamp = providers.gradleProperty("snapshotStamp").orNull
    when {
        stamp == null -> line
        !line.endsWith("-SNAPSHOT") -> throw GradleException("-PsnapshotStamp=$stamp is for a snapshot, and $line is none")
        !stamp.matches(Regex("[0-9]+")) -> throw GradleException("-PsnapshotStamp=$stamp is no run number")
        else -> "$line.$stamp"
    }
}

val forgeSnapshots: Provider<String> = providers.environmentVariable("MAVEN_SNAPSHOTS_URL").filter { it.isNotEmpty() }
val forgeToken: Provider<String> = providers.environmentVariable("PORELO_PACKAGES_READ_TOKEN").filter { it.isNotEmpty() }

fun isLoopback(url: String): Boolean {
    val host = uri(url).host.orEmpty()
    return host == "localhost" || host.endsWith(".localhost") || host == "127.0.0.1"
}

repositories {
    mavenCentral()
    // Porelo's own artifacts are built against while they are developed; these serve those snapshots and nothing else, so
    // no other name is ever asked of them. A forge names its registry in MAVEN_SNAPSHOTS_URL, which holds only what was
    // built on that host, so it comes first and the central source still serves the rest. -PporeloSnapshots names another
    // central source, as a handover's local Maven repository is before it is published.
    val hostSnapshots = forgeSnapshots.orNull?.let { url ->
        maven(url) {
            name = "HostSnapshots"
            mavenContent { snapshotsOnly() }
            // The host's registry answers on loopback over http, and a token goes over http nowhere else.
            isAllowInsecureProtocol = url.startsWith("http:") && isLoopback(url)
            // The forge's own token goes to the forge's own address alone, and Gradle sends it only when asked.
            if (url.startsWith("http") && forgeToken.isPresent) {
                credentials {
                    username = "porelo-publisher"
                    password = forgeToken.get()
                }
            }
        }
    }
    val centralSnapshots = maven(providers.gradleProperty("poreloSnapshots")
        .orElse("https://central.sonatype.com/repository/maven-snapshots/")) {
        name = "CentralSnapshots"
        mavenContent { snapshotsOnly() }
    }
    exclusiveContent {
        forRepositories(*listOfNotNull(hostSnapshots, centralSnapshots).toTypedArray())
        filter { includeVersionByRegex("org\\.fuin\\.porelo", ".*", ".*-SNAPSHOT") }
    }
    intellijPlatform {
        defaultRepositories()
    }
}

// The tests that start a headless IDE, apart from the unit tests: the platform's test framework on the unit tests'
// class path counts the JDK's own threads as leaked. They share the unit tests' helpers.
val ideTest: SourceSet = sourceSets.create("ideTest") {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output +
        configurations.testCompileClasspath.get()
    runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
}
configurations[ideTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[ideTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

// The tests that reach a real daemon or Windows' own ssh, apart from the unit tests so the build never compiles them;
// they share the unit tests' helpers.
val liveTest: SourceSet = sourceSets.create("liveTest") {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output +
        configurations.testCompileClasspath.get()
    // The IDE's own classes too, which the test of the whole watch runs without an IDE.
    runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output +
        configurations.testCompileClasspath.get()
}
configurations[liveTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[liveTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

// porelo-release and porelo-machines from Central, run as Java programs: the checks every Porelo repository runs.
val poreloTools: Configuration = configurations.create("poreloTools")

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        // The change tree a review shows, as IntelliJ's own comparison with a branch shows one.
        bundledModule("intellij.platform.vcs.impl")
        bundledModule("intellij.platform.vcs.impl.shared")
        // The Git log a push fetched into a project is shown in.
        bundledModule("intellij.platform.vcs.log")
        bundledModule("intellij.platform.vcs.log.impl")
        // Comment threads in a review's diff viewers, named only by the package org.fuin.porelo.intellij.review.
        bundledModule("intellij.platform.collaborationTools")
        pluginVerifier(libs.versions.plugin.verifier)
        // Left unnamed it is "+", whatever was published last, which the verification file then refuses.
        zipSigner(libs.versions.marketplace.zip.signer)
        testFramework(TestFrameworkType.Platform, configurationName = ideTest.implementationConfigurationName)
        testFramework(TestFrameworkType.JUnit5, configurationName = ideTest.implementationConfigurationName)
    }
    // The daemon is called through the clients generated from its contracts, bundled with the plugin with what they
    // stand on, and with porelo-wire, whose limit factors the plugin reads.
    implementation(libs.porelo.wire)
    implementation(libs.porelo.contracts.base)
    implementation(libs.porelo.contracts.http)
    implementation(libs.porelo.contracts.daemon)
    // The person's machine list is porelo-connections', read with its own reader, bundled likewise.
    implementation(libs.porelo.connections)
    // Tries a lost read again and pauses a machine that does not answer; the one third-party jar in the zip.
    implementation(libs.failsafe)
    compileOnly(libs.jspecify)
    errorprone(libs.errorprone)
    errorprone(libs.nullaway)
    poreloTools(libs.porelo.release)
    poreloTools(libs.porelo.machines)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj)
    testImplementation(libs.archunit)
    testImplementation(libs.porelo.contracts.standin)
    testRuntimeOnly(libs.junit.launcher)
    // The platform's test framework still loads JUnit 4's classes.
    "ideTestRuntimeOnly"(libs.junit4)
}

// Every IDE carries jspecify itself, so the zip leaves it out; compiling and the tests keep it.
configurations.runtimeClasspath {
    exclude(group = "org.jspecify", module = "jspecify")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

// What's New: the changelog entries of the version being built, from changelog/unreleased for a snapshot and from
// the version's own directory for a release, so the notes never drift from the changelog.
val changelogKinds = linkedMapOf(
    "added" to "Added", "changed" to "Changed", "deprecated" to "Deprecated", "removed" to "Removed",
    "fixed" to "Fixed", "security" to "Security", "dependency_update" to "Dependency updates", "other" to "Other",
)

fun changeNotesOf(directory: File, snapshot: Boolean): String {
    val link = "<p>Every version: the <a href=\"https://github.com/porelo-ai/porelo-intellij/tree/main/changelog\">" +
        "changelog</a>.</p>"
    val entries = directory.listFiles { file -> file.name.endsWith(".yml") }?.sortedBy { it.name }.orEmpty()
    // Right after a release the next snapshot has no entry yet; a release without one is a mistake.
    if (entries.isEmpty()) {
        if (snapshot) return "<p>No changes since the last release yet.</p>\n$link"
        throw GradleException("$directory holds no changelog entry for What's New")
    }
    val byKind = entries.map { file ->
        val lines = file.readLines().filter { it.isNotBlank() }
        val title = lines.singleOrNull { it.startsWith("title: ") }?.removePrefix("title: ")?.trim()
        val kind = lines.singleOrNull { it.startsWith("type: ") }?.removePrefix("type: ")?.trim()
        // A wrapped title or another key would be cut off or lost here, so only the two plain lines are taken.
        if (lines.size != 2 || title.isNullOrEmpty() || title.first() in "'\"|>" || kind !in changelogKinds) {
            throw GradleException("$file is not one plain line 'title: ...' and one 'type: ...' of a known type")
        }
        kind!! to title
    }.groupBy({ it.first }, { it.second })
    fun html(title: String) = title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace(Regex("`([^`]+)`"), "<code>$1</code>")
    return changelogKinds.filterKeys { it in byKind }.entries.joinToString("\n") { (kind, heading) ->
        "<h3>$heading</h3>\n<ul>\n" + byKind.getValue(kind).joinToString("\n") { "<li>${html(it)}</li>" } + "\n</ul>"
    } + "\n" + link
}

val builtVersion = project.version.toString()

intellijPlatform {
    pluginConfiguration {
        changeNotes = provider {
            val snapshot = builtVersion.contains("-SNAPSHOT")
            changeNotesOf(
                layout.projectDirectory.dir("changelog/" + if (snapshot) "unreleased" else "v$builtVersion").asFile,
                snapshot,
            )
        }
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }
    pluginVerification {
        ides {
            providers.gradleProperty("verifyIdeVersions").get().split(',').forEach {
                create(IntelliJPlatformType.IntellijIdea, it.trim())
            }
        }
    }
}

// Google Java Style in its AOSP variant, as every Porelo repository's build checks it; `check` runs spotlessCheck.
spotless {
    java {
        googleJavaFormat(libs.versions.google.java.format.get()).aosp()
    }
}

// Failsafe's jar holds no license text, so the text of its source at the same version ships beside it.
tasks.prepareSandbox {
    from(layout.projectDirectory.file("licenses/failsafe-${libs.versions.failsafe.get()}-LICENSE.txt")) {
        into(pluginName.map { "$it/lib" })
    }
}

// NullAway makes a broken @NullMarked contract a compile error, in main code only: tests pass null on purpose.
tasks.compileJava {
    options.errorprone {
        disableAllChecks = true
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:OnlyNullMarked", "true")
    }
}

tasks.compileTestJava {
    options.errorprone.enabled = false
}

tasks.named<JavaCompile>(ideTest.compileJavaTaskName) {
    options.errorprone.enabled = false
}

tasks.named<JavaCompile>(liveTest.compileJavaTaskName) {
    options.errorprone.enabled = false
}

tasks.test {
    useJUnitPlatform()
}

intellijPlatformTesting.testIde.register("ideTest") {
    task {
        description = "Runs the tests that start a headless IntelliJ IDEA."
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        testClassesDirs = ideTest.output.classesDirs
        // Beside the IDE the plugin puts on the task, never in its place.
        classpath += ideTest.runtimeClasspath
        useJUnitPlatform()
        // A display in the environment makes the IDE's JBR load a toolkit for it, headless or not.
        environment = environment - "WAYLAND_DISPLAY" - "DISPLAY"
        systemProperty("java.awt.headless", "true")
    }
}

tasks.check {
    dependsOn("ideTest")
}

// Against a real daemon on a machine somebody keeps, named in the environment; never part of the build.
tasks.register<Test>("liveTest") {
    description = "Runs the tests tagged live against the machine PORELO_LIVE_HOST names."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = liveTest.output.classesDirs
    classpath = liveTest.runtimeClasspath
    useJUnitPlatform {
        includeTags("live")
    }
    outputs.upToDateWhen { false }
}

// Through Windows' own ssh.exe to an OpenSSH server on the same Windows, in the Windows job only; never in the build.
tasks.register<Test>("windowsSshTest") {
    description = "Runs the tests tagged windows-ssh against the OpenSSH server PORELO_WINDOWS_SSH_HOST names."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = liveTest.output.classesDirs
    classpath = liveTest.runtimeClasspath
    useJUnitPlatform {
        includeTags("windows-ssh")
    }
    outputs.upToDateWhen { false }
}

fun poreloRelease(name: String, what: String, vararg arguments: String) = tasks.register<JavaExec>(name) {
    description = what
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    classpath = poreloTools
    mainClass = "org.fuin.porelo.release.Main"
    args = arguments.toList()
    workingDir = layout.projectDirectory.asFile
}

val checkActions = poreloRelease("checkActions", "Every workflow step pinned by commit.",
    "check-actions", ".github")
val checkShared = poreloRelease("checkShared",
    "The shared block of AGENTS.md carries the hash of its text, and .editorconfig is the shared one, so a copy edited on its own fails.",
    "check-shared", "AGENTS.md", ".editorconfig")
val checkCitations = poreloRelease("checkCitations",
    "No file cites an issue in a way that goes stale once the issue is finished and deleted.",
    "check-citations", ".")
val checkFetches = poreloRelease("checkFetches",
    "No workflow, action or script fetches from outside past the shared rule, and downloads.yml names every host.",
    "check-fetches", ".")
val checkDocSite = poreloRelease("checkDocSite",
    "Every page of doc/ is in mkdocs.yml's navigation once, and every link on it can be followed.",
    "check-doc-site", "doc", "mkdocs.yml")

// The custom plugin repository a person adds in the IDE: updatePlugins.xml names the zip by its published URL, under
// the channel its version belongs to, in Artifactory's generic repository that the Publish job uploads both into.
val updatePluginsXml = tasks.register("updatePluginsXml") {
    description = "Writes the custom plugin repository's updatePlugins.xml for the plugin's zip."
    group = "intellij platform"
    val distribution = "https://fuinorg.jfrog.io/artifactory/porelo-dist-intellij"
    val zip = tasks.named<Zip>("buildPlugin").flatMap { it.archiveFile }
    // The descriptor the zip carries, so the repository serves what an installed plugin shows.
    val pluginXml = tasks.named<org.jetbrains.intellij.platform.gradle.tasks.PatchPluginXmlTask>("patchPluginXml")
        .flatMap { it.outputFile }
    val since = providers.gradleProperty("pluginSinceBuild")
    val pluginVersion = version.toString()
    val output = layout.buildDirectory.file("distributions/updatePlugins.xml")
    inputs.file(zip)
    inputs.file(pluginXml)
    inputs.property("since", since)
    inputs.property("version", pluginVersion)
    outputs.file(output)
    doLast {
        val descriptor = pluginXml.get().asFile.readText()
        val id = Regex("<id>([^<]+)</id>").find(descriptor)?.groupValues?.get(1)
            ?: throw GradleException("plugin.xml names no <id>")
        val name = Regex("<name>([^<]+)</name>").find(descriptor)?.groupValues?.get(1)
            ?: throw GradleException("plugin.xml names no <name>")
        // Each value goes into XML and a URL as it is, so only what needs no escaping in either is taken.
        val plain = Regex("[A-Za-z0-9._+-]+")
        listOf("id" to id, "version" to pluginVersion, "since-build" to since.get(), "zip" to zip.get().asFile.name)
            .forEach { (what, value) ->
                if (!value.matches(plain)) throw GradleException("The plugin's $what '$value' is not plain enough for a URL")
            }
        // The IDE shows a custom repository's plugin from this entry before it downloads the zip.
        fun cdata(tag: String): String {
            val text = Regex("<$tag><!\\[CDATA\\[(.*?)]]></$tag>", RegexOption.DOT_MATCHES_ALL).find(descriptor)
                ?.groupValues?.get(1)?.trim()
            if (text.isNullOrBlank() || text.contains("]]>")) {
                throw GradleException("plugin.xml has no <$tag> in one CDATA section")
            }
            return "<$tag><![CDATA[$text]]></$tag>"
        }
        val vendor = Regex("<vendor url=\"(https://[A-Za-z0-9./_-]+)\">([A-Za-z0-9._-]+(?: [A-Za-z0-9._-]+)*)</vendor>")
            .find(descriptor) ?: throw GradleException("plugin.xml names no <vendor> with a plain https url and name")
        val description = cdata("description")
        val changeNotes = cdata("change-notes")
        val channel = if (pluginVersion.contains("-SNAPSHOT")) "snapshots" else "releases"
        val url = "$distribution/$channel/$pluginVersion/${zip.get().asFile.name}"
        // Joined, not trimMargin'd, so no line of the description is taken for a margin.
        output.get().asFile.writeText(
            listOf(
                """<?xml version="1.0" encoding="UTF-8"?>""",
                "<plugins>",
                """  <plugin id="$id" url="$url" version="$pluginVersion">""",
                "    <name>$name</name>",
                """    <idea-version since-build="${since.get()}"/>""",
                """    <vendor url="${vendor.groupValues[1]}">${vendor.groupValues[2]}</vendor>""",
                "    $description",
                "    $changeNotes",
                "  </plugin>",
                "</plugins>",
            ).joinToString("\n", postfix = "\n")
        )
    }
}

tasks.test {
    // The test of the published descriptor reads the one this build writes, so a changed one runs it again rather
    // than taking its result from the cache.
    inputs.files(updatePluginsXml).withPropertyName("updatePlugins")
    // The test of the bundled jars reads the zip's entries, which updatePlugins.xml does not reflect.
    inputs.files(tasks.named<Zip>("buildPlugin").flatMap { it.archiveFile }).withPropertyName("pluginZip")
    systemProperty("porelo.updatePlugins", updatePluginsXml.get().outputs.files.singleFile.absolutePath)
    systemProperty("porelo.version", version.toString())
    // The Porelo modules the plugin ships with, compile-only ones left out, which the test of its relations holds it to.
    systemProperty("porelo.modules", listOf(configurations.implementation, configurations.runtimeOnly)
        .flatMap { it.get().dependencies }.filter { it.group == "org.fuin.porelo" }.joinToString(",") { it.name })
    systemProperty("porelo.zip", tasks.named<Zip>("buildPlugin").get().archiveFile.get().asFile.absolutePath)
}

// What the 'Shared rules check' workflow runs: the checks on the documents. No test reads a document.
tasks.register("documents") {
    description = "Runs the shared checks on the documents."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    dependsOn(checkActions, checkShared, checkCitations, checkFetches, checkDocSite, "logchangeLint")
}

tasks.check {
    dependsOn(checkActions, checkShared, checkCitations, checkFetches, checkDocSite, "logchangeLint")
}

// Any porelo-release command, such as 'check-commits', which a pull request's commit messages are held to.
tasks.register<JavaExec>("release") {
    description = "Runs porelo-release with the arguments given as -Prelease.args."
    classpath = poreloTools
    mainClass = "org.fuin.porelo.release.Main"
    args = providers.gradleProperty("release.args").orElse("").get().split(' ').filter { it.isNotBlank() }
    workingDir = layout.projectDirectory.asFile
}

// porelo-release's class path in a file, so a step that holds a token runs the tool alone: it resolves nothing and runs
// no build script.
tasks.register("poreloToolsClasspath") {
    description = "Writes the class path of porelo-release to build/porelo-tools.cp."
    val tools = poreloTools.incoming.files
    val file = layout.buildDirectory.file("porelo-tools.cp")
    inputs.files(tools)
    outputs.file(file)
    doLast { file.get().asFile.writeText(tools.joinToString(File.pathSeparator) { it.absolutePath }) }
}

// Any porelo-machines command, such as 'jdk --github', which installs the pinned GraalVM in a CI job.
tasks.register<JavaExec>("machines") {
    description = "Runs porelo-machines with the arguments given as -Pmachines.args."
    classpath = poreloTools
    mainClass = "org.fuin.porelo.machines.Main"
    args = providers.gradleProperty("machines.args").orElse("").get().split(' ').filter { it.isNotBlank() }
}

