package tr.cabro.servicio.license;

/** Sunucunun verdiği imzalı belge. İmza, {@code payload}'ın Base64'ten çözülmüş baytlarına aittir. */
public record SignedLicense(String keyId, String payload, String signature) {
}
