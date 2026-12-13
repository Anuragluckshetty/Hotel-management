package hotel;

import java.time.YearMonth;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;

/**
 * Simulated payment gateway. Validates the payment details and returns a result.
 * Full card numbers and CVVs are never stored - only the last four digits.
 * Test cards: any Luhn-valid number succeeds (e.g. 4242 4242 4242 4242);
 * numbers ending in 0002 are declined.
 */
public final class Payments {
    public record Result(String method, String status, String last4, String reference) {}

    private static final Pattern VPA = Pattern.compile("^[A-Za-z0-9._-]{2,}@[A-Za-z]{2,}$");
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final Random RND = new java.security.SecureRandom();

    public static String ref(String prefix) {
        StringBuilder b = new StringBuilder(prefix);
        for (int i = 0; i < 8; i++) b.append(ALPHABET.charAt(RND.nextInt(ALPHABET.length())));
        return b.toString();
    }

    public static Result charge(Map<String, Object> p, int amount) {
        if (p == null) throw new Api.ApiException(400, "Choose a payment method.");
        String method = String.valueOf(p.getOrDefault("method", ""));
        switch (method) {
            case "CARD": {
                String num = String.valueOf(p.getOrDefault("cardNumber", "")).replaceAll("[\\s-]", "");
                String holder = String.valueOf(p.getOrDefault("holder", "")).trim();
                String cvv = String.valueOf(p.getOrDefault("cvv", ""));
                if (holder.isEmpty()) throw new Api.ApiException(400, "Enter the name on the card.");
                if (!num.matches("\\d{13,19}") || !luhn(num)) throw new Api.ApiException(400, "That card number isn't valid.");
                if (!cvv.matches("\\d{3,4}")) throw new Api.ApiException(400, "Enter the 3 or 4 digit security code.");
                if (!notExpired(String.valueOf(p.getOrDefault("expiry", "")))) throw new Api.ApiException(400, "That card has expired or the expiry date is wrong (use MM/YY).");
                if (num.endsWith("0002")) throw new Api.ApiException(402, "The card was declined. Try another card or payment method.");
                return new Result("CARD", "PAID", num.substring(num.length() - 4), ref("PAY-"));
            }
            case "UPI": {
                String vpa = String.valueOf(p.getOrDefault("upiId", "")).trim();
                if (!VPA.matcher(vpa).matches()) throw new Api.ApiException(400, "Enter a valid UPI ID, like name@bank.");
                return new Result("UPI", "PAID", null, ref("PAY-"));
            }
            case "PAY_AT_HOTEL":
                return new Result("PAY_AT_HOTEL", "PENDING", null, ref("PAH-"));
            default:
                throw new Api.ApiException(400, "Choose a payment method.");
        }
    }

    static boolean luhn(String n) {
        int sum = 0;
        boolean dbl = false;
        for (int i = n.length() - 1; i >= 0; i--) {
            int d = n.charAt(i) - '0';
            if (dbl) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }

    static boolean notExpired(String mmyy) {
        if (!mmyy.matches("\\d{2}\\s*/\\s*\\d{2}")) return false;
        String[] a = mmyy.split("\\s*/\\s*");
        int m = Integer.parseInt(a[0]), y = 2000 + Integer.parseInt(a[1]);
        if (m < 1 || m > 12) return false;
        return !YearMonth.of(y, m).isBefore(YearMonth.now());
    }
}
