import java.io.File;
import java.io.InputStream;
import java.io.PrintWriter;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 从 APK 的 META-INF/*.RSA|DSA|EC 里导出 X.509 证书。
 *
 * 用法：java CertDump.java <outDir> <apk...>
 * 输出：<outDir>/<apk名>.cert.txt（含 DER hex 与指纹），便于直接抄进源码。
 */
public class CertDump {

    public static void main(String[] args) throws Exception {
        File outDir = new File(args[0]);
        outDir.mkdirs();
        for (int i = 1; i < args.length; i++) {
            dump(outDir, args[i]);
        }
    }

    private static void dump(File outDir, String path) throws Exception {
        File apk = new File(path);
        String name = apk.getName();
        System.out.println("=== " + name);
        if (!apk.isFile()) {
            System.out.println("MISSING");
            return;
        }
        try (JarFile jar = new JarFile(apk)) {
            int found = 0;
            Enumeration<JarEntry> es = jar.entries();
            while (es.hasMoreElements()) {
                JarEntry e = es.nextElement();
                String n = e.getName().toUpperCase();
                if (!n.startsWith("META-INF/")) continue;
                if (!(n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))) continue;
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                try (InputStream in = jar.getInputStream(e)) {
                    Collection<? extends Certificate> certs = cf.generateCertificates(in);
                    for (Certificate c : certs) {
                        X509Certificate x = (X509Certificate) c;
                        byte[] der = x.getEncoded();
                        String subject = x.getSubjectX500Principal().getName();
                        String sha256 = hex(MessageDigest.getInstance("SHA-256").digest(der));
                        String sha1 = hex(MessageDigest.getInstance("SHA-1").digest(der));
                        String derHex = hex(der);

                        File out = new File(outDir, name + ".cert" + found + ".txt");
                        try (PrintWriter w = new PrintWriter(out, "UTF-8")) {
                            w.println("apk      = " + apk.getAbsolutePath());
                            w.println("entry    = " + e.getName());
                            w.println("subject  = " + subject);
                            w.println("sha1     = " + sha1);
                            w.println("sha256   = " + sha256);
                            w.println("derLen   = " + der.length);
                            w.println("derHex   = " + derHex);
                        }
                        System.out.println("  " + subject);
                        System.out.println("  sha1=" + sha1);
                        System.out.println("  derLen=" + der.length + " -> " + out.getName());
                        found++;
                    }
                }
            }
            if (found == 0) System.out.println("  NO_CERT_FOUND");
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}
