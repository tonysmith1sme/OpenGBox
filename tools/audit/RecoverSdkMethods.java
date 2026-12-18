import jadx.api.DecompilationMode;
import jadx.api.JadxArgs;
import jadx.api.JadxDecompiler;
import jadx.api.JavaClass;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;
import java.security.MessageDigest;

/** Re-run only the selected classes with failed structured methods. Local outputs
 * are for inspection: SIMPLE emits labels and branches, not buildable Java. */
public final class RecoverSdkMethods {
    private static final Set<String> wanted = new HashSet<>();
    private static final List<String> results = new ArrayList<>();

    private static void inspect(JavaClass cls, String text, String file) {
        for (var method : cls.getMethods()) {
            String key = cls.getRawName() + "\t" + method.getMethodNode().getMethodInfo().getShortId();
            if (!wanted.contains(key)) continue;
            int pos = method.getDefPos();
            int line = pos > 0 && pos < text.length() ? 1 + (int)text.substring(0, pos).chars().filter(c -> c == '\n').count() : 0;
            results.add(key + "\t" + file + "\t" + line);
        }
        for (var inner : cls.getInnerClasses()) inspect(inner, text, file);
    }

    public static void main(String[] args) throws Exception {
        var mode = args.length == 0 ? DecompilationMode.SIMPLE : DecompilationMode.valueOf(args[0]);
        boolean app = args.length == 2 && args[1].equals("--app");
        if ((args.length > 1 && !app) || (mode != DecompilationMode.SIMPLE && mode != DecompilationMode.FALLBACK))
            throw new IllegalArgumentException("Expected SIMPLE or FALLBACK");
        var prefix = app ? ".analysis/jadx-app-" : ".analysis/jadx-";
        var out = Path.of(prefix + mode.name().toLowerCase(Locale.ROOT));
        var targets = Path.of(prefix + "simple", "targets.tsv");
        var apk = Path.of("GBox_1.8.4.02.apk");
        var digest = MessageDigest.getInstance("SHA-256");
        if (!HexFormat.of().formatHex(digest.digest(Files.readAllBytes(apk))).equals(
                "e19f71b249ae190067c52de84c586696315b8e305192c56710961fa72334f5ad")) {
            throw new IllegalArgumentException("APK hash mismatch");
        }
        Files.createDirectories(out);
        var groups = new TreeMap<String, Map<String,String>>();
        for (var row : Files.readAllLines(targets)) {
            var fields = row.split("\t");
            if (fields.length != (app ? 4 : 3) || !fields[0].startsWith(app ? "com.gbox." : "com.vlite.sdk.") ||
                    fields[2].contains("..") || !fields[2].endsWith(".java")) throw new IllegalArgumentException(row);
            var dexName = app ? fields[3] : "classes4.dex";
            if (!dexName.matches("classes[0-9]*\\.dex")) throw new IllegalArgumentException(row);
            wanted.add(fields[0] + "\t" + fields[1]);
            var group = groups.computeIfAbsent(dexName, key -> new TreeMap<>());
            String owner = app ? fields[0] : fields[0].split("\\$", 2)[0];
            String path = app ? owner.substring("com.gbox.".length()).replace('.', '/') + ".java" : fields[2];
            group.put(owner, path);
        }
        int emitted = 0, sourceCount = 0;
        for (var group : groups.entrySet()) {
            var dex = out.resolve(group.getKey());
            try (var zip = new ZipFile(apk.toFile()); var in = zip.getInputStream(zip.getEntry(group.getKey()))) {
                Files.copy(in, dex, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            var sources = group.getValue();
            sourceCount += sources.size();
            var options = new JadxArgs();
            options.setInputFile(dex.toFile());
            options.setThreadsCount(1);
            options.setSkipResources(true);
            options.setUseImports(false);
            options.setInlineAnonymousClasses(false);
            options.setInlineMethods(false);
            if (app) {
                // Treat compiler-generated Kotlin adapters as independent
                // classes. Their enclosing methods need not be decompiled.
                options.setMoveInnerClasses(false);
                options.setAllowInlineKotlinLambda(false);
            }
            options.setDecompilationMode(mode);
            options.setShowInconsistentCode(true);
            try (var jadx = new JadxDecompiler(options)) {
                jadx.load();
                for (var cls : jadx.getClasses()) {
                    String file = sources.get(cls.getRawName());
                    if (file == null) continue;
                    Path dest = out.resolve(file).normalize();
                    if (!dest.startsWith(out)) throw new IllegalArgumentException(file);
                    Files.createDirectories(dest.getParent());
                    String text = cls.getCode();
                    Files.writeString(dest, text.replace("\r\n", "\n"));
                    inspect(cls, text, file);
                    emitted++;
                }
            }
        }
        Collections.sort(results);
        Files.write(out.resolve("locations.tsv"), results);
        System.out.printf("%s class files %d/%d, matched descriptors %d/%d%n",
                mode, emitted, sourceCount, results.size(), wanted.size());
        if (wanted.isEmpty() || emitted != sourceCount || results.size() != wanted.size())
            throw new IllegalStateException("Incomplete method mapping");
    }
}
