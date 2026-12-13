package hotel;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Password hashing (PBKDF2) and in-memory session tokens. */
public final class Security {
    private static final SecureRandom RND = new SecureRandom();
    private static final int ITERATIONS = 120_000;
    private static final long SESSION_MS = 8L * 60 * 60 * 1000;

    public record Session(long userId, String name, String role, long expiresAt) {}

    private static final Map<String, Session> SESSIONS = new ConcurrentHashMap<>();
    private static final Map<String, long[]> FAILS = new ConcurrentHashMap<>(); // email -> {count, lockedUntil}

    public static String newSalt() {
        byte[] b = new byte[16];
        RND.nextBytes(b);
        return Base64.getEncoder().encodeToString(b);
    }

    public static String hash(String password, String salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(salt), ITERATIONS, 256);
            byte[] h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(h);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean verify(String password, String salt, String expected) {
        return MessageDigest.isEqual(hash(password, salt).getBytes(), expected.getBytes());
    }

    public static String createSession(long userId, String name, String role) {
        byte[] b = new byte[32];
        RND.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        SESSIONS.put(token, new Session(userId, name, role, System.currentTimeMillis() + SESSION_MS));
        return token;
    }

    public static Session session(String token) {
        if (token == null) return null;
        Session s = SESSIONS.get(token);
        if (s == null) return null;
        if (s.expiresAt() < System.currentTimeMillis()) { SESSIONS.remove(token); return null; }
        return s;
    }

    public static void endSession(String token) { if (token != null) SESSIONS.remove(token); }

    /** Seconds the account stays locked after repeated failed logins, or 0. */
    public static long lockedSeconds(String email) {
        long[] f = FAILS.get(email);
        if (f == null) return 0;
        long left = (f[1] - System.currentTimeMillis()) / 1000;
        return Math.max(left, 0);
    }

    public static void loginFailed(String email) {
        long[] f = FAILS.computeIfAbsent(email, k -> new long[2]);
        synchronized (f) {
            f[0]++;
            if (f[0] >= 5) { f[1] = System.currentTimeMillis() + 2 * 60 * 1000; f[0] = 0; }
        }
    }

    public static void loginOk(String email) { FAILS.remove(email); }
}
