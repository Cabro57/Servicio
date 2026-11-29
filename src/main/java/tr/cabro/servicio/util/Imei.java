package tr.cabro.servicio.util;

/** IMEI yardımcıları: biçim/Luhn denetimi ve TAC (model kodu) çıkarma. */
public final class Imei {

    private Imei() {
    }

    /** 15 hane ve son hane Luhn algoritmasıyla hesaplanan kontrol hanesi mi. */
    public static boolean isValid(String imei) {
        if (imei == null || !imei.matches("\\d{15}")) return false;
        int sum = 0;
        for (int i = 0; i < 15; i++) {
            int d = imei.charAt(14 - i) - '0';
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) d -= 9;
            }
            sum += d;
        }
        return sum % 10 == 0;
    }

    /** İlk 8 hane: Type Allocation Code. Aynı TAC = aynı marka/model. */
    public static String tac(String imei) {
        return imei.substring(0, 8);
    }
}
