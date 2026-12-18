import jadx.api.DecompilationMode;
import jadx.api.JadxArgs;
import jadx.api.JadxDecompiler;
import jadx.api.JavaClass;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;
import java.security.MessageDigest;

/** Re-run only the SDK classes with failed structured methods. Local outputs
 * are for inspection: SIMPLE emits labels and branches, not buildable Java. */
public final class RecoverSdkMethods {
    private static final Path SIMPLE = Path.of(".analysis/jadx-simple");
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
        if (args.length > 1 || (mode != DecompilationMode.SIMPLE && mode != DecompilationMode.FALLBACK))
            throw new IllegalArgumentException("Expected SIMPLE or FALLBACK");
        var out = Path.of(".analysis/jadx-" + mode.name().toLowerCase(Locale.ROOT));
        var apk = Path.of("GBox_1.8.4.02.apk");
        var digest = MessageDigest.getInstance("SHA-256");
        if (!HexFormat.of().formatHex(digest.digest(Files.readAllBytes(apk))).equals(
                "e19f71b249ae190067c52de84c586696315b8e305192c56710961fa72334f5ad")) {
            throw new IllegalArgumentException("APK hash mismatch");
        }
        Files.createDirectories(out);
        var dex = out.resolve("classes4.dex");
        try (var zip = new ZipFile(apk.toFile()); var in = zip.getInputStream(zip.getEntry("classes4.dex"))) {
            Files.copy(in, dex, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        var sources = new TreeMap<String, String>();
        for (var row : Files.readAllLines(SIMPLE.resolve("targets.tsv"))) {
            var fields = row.split("\t");
            if (fields.length != 3 || !fields[0].startsWith("com.vlite.sdk.") ||
                    fields[2].contains("..") || !fields[2].endsWith(".java")) throw new IllegalArgumentException(row);
            wanted.add(fields[0] + "\t" + fields[1]);
            sources.put(fields[0].split("\\$", 2)[0], fields[2]);
        }
        var options = new JadxArgs();
        options.setInputFile(dex.toFile());
        options.setThreadsCount(1);
        options.setSkipResources(true);
        options.setUseImports(false);
        options.setInlineAnonymousClasses(false);
        options.setInlineMethods(false);
        options.setDecompilationMode(mode);
        options.setShowInconsistentCode(true);
        int emitted = 0;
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
        Collections.sort(results);
        Files.write(out.resolve("locations.tsv"), results);
        System.out.printf("%s class files %d/%d, matched descriptors %d/%d%n",
                mode, emitted, sources.size(), results.size(), wanted.size());
        if (wanted.isEmpty() || emitted != sources.size() || results.size() != wanted.size())
            throw new IllegalStateException("Incomplete SDK method mapping");
    }
}
