import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;
import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

/** Sign an aligned release APK locally; the signing key never enters CI. */
class SignAndroid {
    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("input.apk output.apk keystore.p12");
        String secret = System.getenv("DRIVE_SCREEN_SIGNING_PASSWORD");
        if (secret == null || secret.isEmpty()) throw new IllegalArgumentException("Missing signing password environment variable");
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (FileInputStream input = new FileInputStream(args[2])) { store.load(input, secret.toCharArray()); }
        PrivateKey key = (PrivateKey) store.getKey("drive-screen", secret.toCharArray());
        List<X509Certificate> certificates = new ArrayList<>();
        for (java.security.cert.Certificate cert : store.getCertificateChain("drive-screen")) certificates.add((X509Certificate) cert);
        ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder("drive-screen", key, certificates).build();
        new ApkSigner.Builder(List.of(signer)).setInputApk(new File(args[0])).setOutputApk(new File(args[1])).setMinSdkVersion(26).setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true).build().sign();
        ApkVerifier.Result result = new ApkVerifier.Builder(new File(args[1])).setMinCheckedPlatformVersion(26).build().verify();
        if (!result.isVerified()) throw new IllegalStateException("APK signature verification failed: " + result.getErrors());
        String fingerprint = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(result.getSignerCertificates().get(0).getEncoded()));
        System.out.println("APK signature verified. Certificate SHA-256: " + fingerprint);
    }
}
