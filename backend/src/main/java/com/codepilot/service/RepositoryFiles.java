package com.codepilot.service;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which files of a repository get indexed, and how each is labelled. Shared by every way a
 * repository's files are fetched -- the GitHub API for connected repositories (GitHubClient) and
 * a public source archive for the demo repository (DemoRepositoryService) -- so both index
 * exactly the same kinds of files and never index secrets.
 */
final class RepositoryFiles {

    static final int MAX_FILES = 300;
    static final long MAX_FILE_SIZE_BYTES = 200 * 1024L; // 200KB

    private static final Set<String> SKIP_DIR_SEGMENTS = Set.of(
            "node_modules", ".git", "dist", "build", "target", "out", "vendor",
            ".next", ".nuxt", ".venv", "venv", "env", "__pycache__", ".idea",
            ".vscode", "coverage", ".gradle", ".mvn", "bin", "obj"
    );

    private static final Set<String> SKIP_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "bmp", "ico", "svg", "webp", "tiff",
            "mp4", "mov", "avi", "mkv", "mp3", "wav", "flac", "ogg",
            "pdf", "zip", "tar", "gz", "tgz", "7z", "rar", "jar", "war", "ear",
            "class", "exe", "dll", "so", "dylib", "bin", "o", "a",
            "woff", "woff2", "ttf", "eot", "otf",
            "db", "sqlite", "sqlite3", "parquet", "pyc",
            // credential/key material -- must never be embedded/stored, let alone surfaced by RAG
            "pem", "key", "pfx", "p12", "jks", "keystore", "asc", "ppk"
    );

    // Exact (lowercased) basenames that conventionally hold live secrets, regardless of extension.
    private static final Set<String> SKIP_EXACT_FILENAMES = Set.of(
            ".npmrc", ".netrc", ".htpasswd", ".pgpass",
            "id_rsa", "id_rsa.pub", "id_dsa", "id_ecdsa", "id_ed25519",
            "credentials.json", "credentials.csv",
            // Machine-generated dependency lockfiles: huge, offer nothing for understanding a
            // codebase, and actively hurt keyword search -- a package name that happens to
            // substring-match a real keyword (e.g. "micromark-util-symbol" matching "symbol") can
            // outnumber every genuinely relevant chunk in the repo -- a real contributor to a
            // retrieval failure on the query "gold symbol".
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "npm-shrinkwrap.json",
            "composer.lock", "gemfile.lock", "cargo.lock", "poetry.lock", "pipfile.lock",
            "go.sum", "mix.lock"
    );

    // Committed templates that document env vars without real values -- safe (and useful) to index.
    private static final Set<String> ENV_TEMPLATE_BASENAMES = Set.of(
            ".env.example", ".env.sample", ".env.template", ".env.defaults"
    );

    private static final Map<String, String> LANGUAGE_BY_EXTENSION = Map.ofEntries(
            Map.entry("java", "java"), Map.entry("kt", "kotlin"), Map.entry("py", "python"),
            Map.entry("js", "javascript"), Map.entry("jsx", "javascript"), Map.entry("ts", "typescript"),
            Map.entry("tsx", "typescript"), Map.entry("go", "go"), Map.entry("rb", "ruby"),
            Map.entry("php", "php"), Map.entry("c", "c"), Map.entry("h", "c"),
            Map.entry("cpp", "cpp"), Map.entry("hpp", "cpp"), Map.entry("cs", "csharp"),
            Map.entry("rs", "rust"), Map.entry("swift", "swift"), Map.entry("scala", "scala"),
            Map.entry("sql", "sql"), Map.entry("sh", "shell"), Map.entry("bash", "shell"),
            Map.entry("yml", "yaml"), Map.entry("yaml", "yaml"), Map.entry("json", "json"),
            Map.entry("xml", "xml"), Map.entry("html", "html"), Map.entry("css", "css"),
            Map.entry("scss", "scss"), Map.entry("md", "markdown"), Map.entry("toml", "toml"),
            Map.entry("gradle", "groovy"), Map.entry("dockerfile", "dockerfile")
    );

    private RepositoryFiles() {
    }

    static boolean shouldSkipPath(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (String segment : SKIP_DIR_SEGMENTS) {
            if (lower.contains("/" + segment + "/") || lower.startsWith(segment + "/")) {
                return true;
            }
        }

        int lastSlash = lower.lastIndexOf('/');
        String basename = lastSlash >= 0 ? lower.substring(lastSlash + 1) : lower;

        if (SKIP_EXACT_FILENAMES.contains(basename)) {
            return true;
        }
        // .env / .env.local / .env.production etc hold live secrets in most frameworks; the
        // extension-based check below can't catch these since their "extension" (last dot) is
        // "local"/"production"/etc, not "env". Committed no-secret templates stay indexable.
        if (basename.startsWith(".env") && !ENV_TEMPLATE_BASENAMES.contains(basename)) {
            return true;
        }

        int dotIdx = lower.lastIndexOf('.');
        if (dotIdx >= 0 && dotIdx < lower.length() - 1) {
            String ext = lower.substring(dotIdx + 1);
            if (SKIP_EXTENSIONS.contains(ext)) {
                return true;
            }
        }
        return false;
    }

    static String detectLanguage(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith("dockerfile")) {
            return "dockerfile";
        }
        int dotIdx = lower.lastIndexOf('.');
        if (dotIdx < 0 || dotIdx == lower.length() - 1) {
            return "text";
        }
        String ext = lower.substring(dotIdx + 1);
        return LANGUAGE_BY_EXTENSION.getOrDefault(ext, "text");
    }

    /** Likely-binary content: contains a NUL byte, which text files don't. */
    static boolean looksBinary(byte[] content) {
        for (byte b : content) {
            if (b == 0) {
                return true;
            }
        }
        return false;
    }
}
