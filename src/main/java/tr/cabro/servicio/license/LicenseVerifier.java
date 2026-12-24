package tr.cabro.servicio.license;

import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;

/** Belgenin imzasını uygulamadaki açık anahtarlarla çevrimdışı doğrular. */
final class LicenseVerifier {

    /**
     * Güvenilen açık anahtarlar (X.509, Base64); biriyle doğrulanan belge kabul edilir. Listeden çıkarılan anahtarın
     * belgeleri geçersiz olur. Güncelleme imzasının anahtarı bilerek ayrıdır.
     */
    static final List<String> PUBLIC_KEYS = List.of(
            "MCowBQYDK2VwAyEAOF674XvPNDgikgebvDqLgvVdvN2fh+9FlPISsiOVgxM=", // server-1 (lisans.silaelektronik.online)
            "MCowBQYDK2VwAyEA8q9nYmtO7PqnSuJ7Q2KbMf7QQ0W43Qap0/1tW1YltgA="  // elle üretim: sunucu kaybolursa (license-offline.key, yayıncının bilgisayarında)
    );

    private final List<String> keys;

    LicenseVerifier(List<String> keys) {
        this.keys = keys;
    }

    LicenseDocument verify(SignedLicense license) throws LicenseException {
        byte[] payload;
        byte[] signature;
        try {
            payload = Base64.getDecoder().decode(license.payload());
            signature = Base64.getDecoder().decode(license.signature());
        } catch (RuntimeException e) {
            throw invalid("Lisans belgesi eksik ya da bozuk", e);
        }
        for (String key : keys) {
            if (matches(key, payload, signature)) return LicenseDocument.parse(payload);
        }
        throw invalid("Lisans belgesinin imzası geçersiz", null);
    }

    private static boolean matches(String key, byte[] payload, byte[] signature) throws LicenseException {
        Signature verifier;
        try {
            verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(KeyFactory.getInstance("Ed25519")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key))));
            verifier.update(payload);
        } catch (java.security.GeneralSecurityException e) {
            throw invalid("Ed25519 kullanılamıyor", e);
        }
        try {
            return verifier.verify(signature);
        } catch (java.security.SignatureException e) {
            return false; // imza biçimi bozuk
        }
    }

    private static LicenseException invalid(String message, Throwable cause) {
        return new LicenseException(LicenseException.Code.INVALID_DOCUMENT, message, List.of(), cause);
    }
}
