package eva.scan

/*
 * Offender detection: one data table of patterns, no scattered `if`s.
 *
 * - HOME: a path relative to the scanned home directory (`.gradle/caches`).
 * - NAME: a directory name anywhere below it (`node_modules`).
 * - NAME_NEXT_TO_MARKER: an ambiguous name (`build`, `target`, ...) that counts only when a project
 *   marker file (`package.json`, `Cargo.toml`, ...) sits in the same directory; a rule may name the
 *   markers it needs (`.gradle` only beside a Gradle build file: `~/.gradle` beside a stray
 *   `~/package.json` is the Gradle home, not a project cache).
 *
 * Name rules are not applied inside an offender (a `build/` inside `node_modules/` is part of it);
 * home rules always are, so `.cache/go-build` keeps its own tag inside `.cache`.
 *
 * The tool never deletes anything. Each rule carries a plain-text hint and a suggested shell
 * command that the user can read and copy; `{path}` stands for the quoted absolute path.
 */

enum class Category(val label: String) {
    GENERAL_CACHES("GENERAL CACHES"),
    JAVASCRIPT("JAVASCRIPT"),
    RUNTIMES("RUNTIME MANAGERS"),
    RUST("RUST"),
    JVM("JVM"),
    GO("GO"),
    PYTHON("PYTHON"),
    PHP("PHP"),
    IDES("IDES AND EDITORS"),
    AI_MODELS("AI MODELS"),
    ANDROID("ANDROID"),
    CONTAINERS("CONTAINERS AND VMS"),
    FLATPAK("FLATPAK"),
    TRASH("TRASH"),
    INFRA("INFRASTRUCTURE AND BUILD"),
    GODOT("GODOT"),
    BUILD_OUTPUT("BUILD OUTPUT"),
    OTHER("OTHER"),
}

enum class MatchKind { HOME, NAME, NAME_NEXT_TO_MARKER }

/** One row of the table: what matches, its category, a plain-text hint and a suggested command (shown, never run). */
class OffenderRule(
    val kind: MatchKind,
    val pattern: String,
    val category: Category,
    val what: String,
    val hint: String,
    val command: String,
    /** NAME_NEXT_TO_MARKER: the marker files that count (empty: any of [PROJECT_MARKERS]). */
    val needs: List<String> = emptyList(),
) {
    /** `JVM // GRADLE CACHES`: the tag on a chip. */
    val tag: String get() = category.label + " // " + what.uppercase()

    /** The suggested command for the directory at [absPath], with the path shell-quoted. */
    fun commandFor(absPath: String): String = command.replace("{path}", shellQuote(absPath))
}

/** [s] in single quotes for a POSIX shell (`'it'\''s'`). */
fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

private const val RM = "rm -rf -- {path}"

private fun home(path: String, c: Category, what: String, hint: String, command: String = RM) =
    OffenderRule(MatchKind.HOME, path, c, what, hint, command)

private fun name(n: String, c: Category, what: String, hint: String, command: String = RM) =
    OffenderRule(MatchKind.NAME, n, c, what, hint, command)

private fun nearMarker(n: String, c: Category, what: String, hint: String, command: String = RM, needs: List<String> = emptyList()) =
    OffenderRule(MatchKind.NAME_NEXT_TO_MARKER, n, c, what, hint, command, needs)

private val GRADLE_MARKERS = listOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts")

/** Files that make a directory a project. */
val PROJECT_MARKERS: List<String> = listOf(
    "package.json", "Cargo.toml", "pom.xml", "build.gradle", "build.gradle.kts",
    "settings.gradle", "settings.gradle.kts", "go.mod", "pyproject.toml", "project.godot",
)

val OFFENDER_RULES: List<OffenderRule> = listOf(
    // General caches
    home(".cache", Category.GENERAL_CACHES, "XDG cache", "Application caches; programs rebuild what they need. Clear while they are closed.", "rm -rf -- {path}/*"),
    home(".cache/yay", Category.GENERAL_CACHES, "AUR builds", "AUR build trees and packages; old ones are not needed.", "yay -Sc"),
    home(".cache/mozilla", Category.GENERAL_CACHES, "Firefox cache", "Firefox web cache; Firefox rebuilds it. Close Firefox first."),
    // JavaScript
    home(".npm", Category.JAVASCRIPT, "npm cache", "npm download cache; packages are downloaded again on demand.", "npm cache clean --force"),
    home(".cache/yarn", Category.JAVASCRIPT, "Yarn cache", "Yarn package cache; packages are downloaded again on demand.", "yarn cache clean"),
    home(".local/share/pnpm", Category.JAVASCRIPT, "pnpm store", "pnpm content store; pruning drops packages no project references.", "pnpm store prune"),
    home(".bun", Category.JAVASCRIPT, "Bun", "Bun runtime and install cache.", "bun pm cache rm"),
    home(".nvm", Category.JAVASCRIPT, "nvm Node.js", "Node.js versions from nvm; uninstall the versions you no longer use.", "nvm ls  # then: nvm uninstall <version>"),
    home(".local/share/fnm", Category.JAVASCRIPT, "fnm Node.js", "Node.js versions from fnm; uninstall the versions you no longer use.", "fnm list  # then: fnm uninstall <version>"),
    home(".volta", Category.JAVASCRIPT, "Volta", "Volta-managed Node.js versions and tools.", "volta list all"),
    // Runtime managers
    home(".local/share/mise", Category.RUNTIMES, "mise", "mise runtimes and SDKs; pruning removes versions no config uses.", "mise prune"),
    home(".sdkman", Category.RUNTIMES, "SDKMAN", "SDKMAN JDKs, Gradle, Maven, Kotlin; flushing clears archives and temp files.", "sdk flush"),
    home(".asdf", Category.RUNTIMES, "asdf", "asdf runtimes; uninstall the versions you no longer use.", "asdf list  # then: asdf uninstall <tool> <version>"),
    // Rust
    home(".rustup", Category.RUST, "rustup toolchains", "Rust toolchains and components; uninstall old toolchains.", "rustup toolchain list  # then: rustup toolchain uninstall <name>"),
    home(".cargo/registry", Category.RUST, "crate registry", "Downloaded crates; cargo fetches them again when a build needs them."),
    home(".cargo/git", Category.RUST, "cargo git deps", "Git dependencies of cargo builds; fetched again by the next build."),
    // JVM
    home(".gradle/caches", Category.JVM, "Gradle caches", "Gradle dependency and build caches; refilled by the next build. Stop the daemons first.", "gradle --stop; rm -rf -- {path}"),
    home(".gradle/wrapper", Category.JVM, "Gradle wrapper", "Downloaded Gradle distributions; only versions a project still uses come back."),
    home(".m2/repository", Category.JVM, "Maven repository", "Maven local repository; dependencies are downloaded again by the next build."),
    home(".ivy2", Category.JVM, "Ivy cache", "Ivy dependencies (sbt, Ant); fetched again on demand."),
    home(".sbt", Category.JVM, "sbt", "sbt boot files and caches; fetched again on demand."),
    home(".cache/coursier", Category.JVM, "Coursier cache", "JVM dependency cache of sbt, Mill and Scala CLI; fetched again on demand."),
    // Go
    home(".cache/go-build", Category.GO, "Go build cache", "Go compilation cache; rebuilt by the next build.", "go clean -cache"),
    home("go/pkg/mod", Category.GO, "Go module cache", "Go module dependencies (read-only files); downloaded again on demand.", "go clean -modcache"),
    // Python
    home(".pyenv", Category.PYTHON, "pyenv", "Python versions from pyenv; uninstall the versions you no longer use.", "pyenv versions  # then: pyenv uninstall <version>"),
    home(".cache/pip", Category.PYTHON, "pip cache", "pip download cache.", "pip cache purge"),
    home(".cache/uv", Category.PYTHON, "uv cache", "uv package cache; pruning keeps what environments still use.", "uv cache prune"),
    home(".local/share/uv", Category.PYTHON, "uv Pythons", "uv-managed Python installations and tools.", "uv python list"),
    home(".conda", Category.PYTHON, "Conda", "Conda package cache and environments.", "conda clean --all"),
    home("miniconda3", Category.PYTHON, "Miniconda", "Conda installation and environments; remove environments you no longer use.", "conda env list  # then: conda env remove -n <name>"),
    // PHP
    home(".cache/composer", Category.PHP, "Composer cache", "PHP Composer cache.", "composer clear-cache"),
    // IDEs and editors
    home(".cache/JetBrains", Category.IDES, "JetBrains caches", "IDE caches and indexes; rebuilt on start. Folders of old IDE versions can go first."),
    home(".local/share/JetBrains", Category.IDES, "JetBrains data", "IDE data and plugins; folders of old IDE versions can go.", "ls {path}"),
    home(".vscode/extensions", Category.IDES, "VS Code extensions", "VS Code extensions; old versions linger after updates.", "code --list-extensions --show-versions"),
    home(".config/Code", Category.IDES, "VS Code data", "VS Code data: caches, workspace storage, logs. The Cache folders are safe to clear.", "rm -rf -- {path}/Cache {path}/CachedData {path}/logs"),
    home(".local/share/nvim", Category.IDES, "Neovim data", "Neovim plugins and language servers (lazy, mason).", "ls {path}"),
    // AI models
    home(".cache/huggingface", Category.AI_MODELS, "Hugging Face", "Models and datasets; pick what to drop interactively.", "huggingface-cli delete-cache"),
    home(".cache/torch", Category.AI_MODELS, "PyTorch hub", "PyTorch models and checkpoints; downloaded again on use."),
    home(".ollama", Category.AI_MODELS, "Ollama models", "Downloaded LLM models; remove the models you no longer use.", "ollama list  # then: ollama rm <model>"),
    // Android
    home(".android", Category.ANDROID, "Android SDK data", "Android SDK and emulator data; unused emulator images (AVDs) are the big part.", "avdmanager list avd  # then: avdmanager delete avd -n <name>"),
    // Containers and VMs
    home(".local/share/containers", Category.CONTAINERS, "Podman storage", "Podman containers and images; pruning removes unused ones.", "podman system prune"),
    home(".docker", Category.CONTAINERS, "Docker", "Docker configuration and related data; images live in /var/lib/docker.", "docker system prune"),
    home(".wine", Category.CONTAINERS, "Wine prefix", "Wine prefix with installed Windows programs; check what is installed first.", "ls {path}/drive_c"),
    home(".vagrant.d", Category.CONTAINERS, "Vagrant boxes", "Vagrant boxes; pruning removes outdated box versions.", "vagrant box prune"),
    // Flatpak
    home(".local/share/flatpak", Category.FLATPAK, "Flatpak runtimes", "User Flatpak runtimes and apps; orphaned runtimes can go.", "flatpak uninstall --user --unused"),
    home(".var/app", Category.FLATPAK, "Flatpak app data", "Flatpak application data and caches, one folder per app.", "ls {path}"),
    // Trash
    home(".local/share/Trash", Category.TRASH, "Desktop trash", "Desktop trash; emptying it frees the space.", "gio trash --empty"),
    // Infrastructure and build
    home(".terraform.d", Category.INFRA, "Terraform plugins", "Terraform plugins and caches; providers are downloaded again."),
    home(".cache/bazel", Category.INFRA, "Bazel cache", "Bazel build cache; expunge it per workspace.", "bazel clean --expunge"),
    // Godot
    home(".local/share/godot", Category.GODOT, "Godot data", "Godot editor data and export templates; old template versions can go.", "ls {path}/export_templates"),
    home(".cache/godot", Category.GODOT, "Godot cache", "Godot editor cache; rebuilt on demand."),
    // Project-local: JavaScript
    name("node_modules", Category.JAVASCRIPT, "node_modules", "Node.js dependencies; 'npm ci' or 'pnpm install' restores them."),
    name(".next", Category.JAVASCRIPT, "Next.js cache", "Next.js build cache; rebuilt by 'next build'."),
    name(".nuxt", Category.JAVASCRIPT, "Nuxt build", "Nuxt build artifacts; rebuilt by 'nuxt build'."),
    name(".turbo", Category.JAVASCRIPT, "Turborepo cache", "Turborepo cache; rebuilt by the next run."),
    name(".parcel-cache", Category.JAVASCRIPT, "Parcel cache", "Parcel cache; rebuilt by the next build."),
    name(".angular", Category.JAVASCRIPT, "Angular cache", "Angular CLI cache; rebuilt by the next build."),
    // Project-local: build output
    nearMarker("target", Category.BUILD_OUTPUT, "target", "Rust or Maven build output; rebuilt by the next build ('cargo clean' / 'mvn clean')."),
    nearMarker("build", Category.BUILD_OUTPUT, "build", "Gradle and other build output; rebuilt by the next build."),
    nearMarker(".gradle", Category.BUILD_OUTPUT, "project .gradle", "Project-local Gradle cache; rebuilt by the next build.", needs = GRADLE_MARKERS),
    nearMarker("dist", Category.BUILD_OUTPUT, "dist", "Compiled distributions; rebuilt by the build."),
    nearMarker("out", Category.BUILD_OUTPUT, "out", "Compiled output; rebuilt by the build."),
    name("coverage", Category.BUILD_OUTPUT, "coverage", "Test coverage output; written again by the next test run."),
    // Project-local: Python
    name(".venv", Category.PYTHON, ".venv", "Python virtual environment; recreate it from the project's requirements."),
    name("venv", Category.PYTHON, "venv", "Python virtual environment; recreate it from the project's requirements."),
    name("__pycache__", Category.PYTHON, "__pycache__", "Python bytecode; regenerated on import."),
    // Project-local: other
    nearMarker("vendor", Category.OTHER, "vendor", "Vendored dependencies; check first, a project may commit them.", "git -C {path}/.. status --short -- vendor"),
    name(".terraform", Category.OTHER, ".terraform", "Terraform providers and modules; 'terraform init' restores them."),
    name("Pods", Category.OTHER, "Pods", "CocoaPods dependencies; 'pod install' restores them."),
    name("DerivedData", Category.OTHER, "DerivedData", "Xcode build artifacts; rebuilt by Xcode."),
    name(".godot", Category.GODOT, "Godot import cache", "Godot project import cache; the editor rebuilds it."),
)

private val HOME_RULES: Map<String, OffenderRule> = OFFENDER_RULES.filter { it.kind == MatchKind.HOME }.associateBy { it.pattern }

private val NAME_RULES: Map<String, OffenderRule> = OFFENDER_RULES.filter { it.kind != MatchKind.HOME }.associateBy { it.pattern }

private val MARKER_SET: Set<String> = PROJECT_MARKERS.toSet()

fun isProjectMarker(fileName: String): Boolean = fileName in MARKER_SET

/**
 * The rule for a directory, or null.
 * [rel] is its path relative to the scan root (`a/b`), [dirName] its name, [markers] the project
 * marker files next to it (in its parent), [inOffender] whether an ancestor is an offender,
 * [homeRules] whether the root is the home directory (home paths only mean something there).
 */
fun classify(rel: String, dirName: String, markers: List<String>, inOffender: Boolean, homeRules: Boolean): OffenderRule? {
    if (homeRules) {
        val h = HOME_RULES[rel]
        if (h != null) return h
    }
    if (inOffender) return null
    val r = NAME_RULES[dirName] ?: return null
    if (r.kind != MatchKind.NAME_NEXT_TO_MARKER) return r
    if (markers.isEmpty()) return null
    if (r.needs.isEmpty()) return r
    for (m in markers) if (m in r.needs) return r
    return null
}
