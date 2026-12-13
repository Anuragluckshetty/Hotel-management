package hotel;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/** Database access helpers, schema setup and demo data. */
public final class Db {
    static final String PATH = System.getProperty("hotel.db", "data/hotel.db");
    static final String URL = "jdbc:sqlite:" + PATH;

    public static Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(URL);
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA foreign_keys = ON");
            s.execute("PRAGMA busy_timeout = 5000");
        }
        return c;
    }

    public static void runScript(Connection c, String file) throws IOException, SQLException {
        StringBuilder sb = new StringBuilder();
        for (String line : Files.readAllLines(Paths.get(file))) {
            if (!line.trim().startsWith("--")) sb.append(line).append('\n');
        }
        try (Statement st = c.createStatement()) {
            for (String stmt : sb.toString().split(";\\s*\\n")) {
                if (!stmt.trim().isEmpty()) st.execute(stmt);
            }
        }
    }

    public static void init() throws Exception {
        Path p = Paths.get(PATH).toAbsolutePath();
        if (p.getParent() != null) Files.createDirectories(p.getParent());
        try (Connection c = open()) {
            try (Statement s = c.createStatement()) { s.execute("PRAGMA journal_mode = WAL"); }
            runScript(c, "sql/schema.sql");
            runScript(c, "sql/indexes.sql");
            if (i(one(c, "SELECT COUNT(*) AS n FROM users"), "n") == 0) seed(c);
        }
    }

    // ---- query helpers -------------------------------------------------

    private static void bind(PreparedStatement ps, Object[] params) throws SQLException {
        for (int k = 0; k < params.length; k++) ps.setObject(k + 1, params[k]);
    }

    private static String camel(String s) {
        StringBuilder b = new StringBuilder();
        boolean up = false;
        for (char ch : s.toCharArray()) {
            if (ch == '_') up = true;
            else { b.append(up ? Character.toUpperCase(ch) : ch); up = false; }
        }
        return b.toString();
    }

    /** Runs a SELECT; column names come back in camelCase (check_in -> checkIn). */
    public static List<Map<String, Object>> query(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                int n = md.getColumnCount();
                List<Map<String, Object>> out = new ArrayList<>();
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    for (int k = 1; k <= n; k++) m.put(camel(md.getColumnLabel(k)), rs.getObject(k));
                    out.add(m);
                }
                return out;
            }
        }
    }

    public static Map<String, Object> one(Connection c, String sql, Object... params) throws SQLException {
        List<Map<String, Object>> r = query(c, sql, params);
        return r.isEmpty() ? null : r.get(0);
    }

    public static int update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        }
    }

    public static long insert(Connection c, String sql, Object... params) throws SQLException {
        update(c, sql, params);
        return ((Number) one(c, "SELECT last_insert_rowid() AS id").get("id")).longValue();
    }

    public static int i(Map<String, Object> row, String key) {
        Object v = row == null ? null : row.get(key);
        return v == null ? 0 : ((Number) v).intValue();
    }

    // ---- demo data -----------------------------------------------------

    private static void seed(Connection c) throws SQLException {
        c.setAutoCommit(false);
        String as = Security.newSalt();
        Db.insert(c, "INSERT INTO users(name,email,password_hash,salt,role) VALUES(?,?,?,?, 'ADMIN')",
                "Front Desk Admin", "admin@hotel.com", Security.hash("Admin@123", as), as);
        String gs = Security.newSalt();
        long guest = Db.insert(c, "INSERT INTO users(name,email,password_hash,salt,role) VALUES(?,?,?,?, 'GUEST')",
                "Demo Guest", "guest@example.com", Security.hash("Guest@123", gs), gs);

        String[][] types = {
                {"Standard", "2", "2800", "WiFi,Air conditioning,Work desk"},
                {"Deluxe", "3", "4200", "WiFi,Air conditioning,Work desk,City view,Minibar"},
                {"Family", "4", "5600", "WiFi,Air conditioning,Two beds,Sofa,Minibar"},
                {"Suite", "3", "9200", "WiFi,Air conditioning,Living room,Bathtub,Minibar,Breakfast included"}
        };
        List<Long> roomIds = new ArrayList<>();
        List<Integer> roomPrice = new ArrayList<>();
        for (int floor = 1; floor <= 4; floor++) {
            for (int k = 1; k <= 6; k++) {
                int t = floor == 4 ? (k <= 2 ? 3 : 1) : (k <= 3 ? 0 : (k <= 5 ? 1 : 2));
                if (floor == 4 && k > 4) continue;
                String[] ty = types[t];
                int price = Integer.parseInt(ty[2]) + (floor - 1) * 150;
                long id = Db.insert(c, "INSERT INTO rooms(number,type,capacity,base_price,amenities) VALUES(?,?,?,?,?)",
                        floor + String.format("%02d", k), ty[0], Integer.parseInt(ty[1]), price, ty[3]);
                roomIds.add(id);
                roomPrice.add(price);
            }
        }

        // Sample bookings around today so demand pricing and the dashboard have data.
        Random rnd = new Random(7);
        LocalDate today = LocalDate.now();
        Map<Long, List<LocalDate[]>> taken = new HashMap<>();
        int made = 0, tries = 0;
        while (made < 55 && tries++ < 800) {
            boolean stayingNow = made < 9; // guarantee some rooms are occupied or arriving today
            int idx = stayingNow ? made * 2 : rnd.nextInt(roomIds.size());
            long rid = roomIds.get(idx);
            int nights = 1 + rnd.nextInt(4);
            LocalDate in = stayingNow ? today.minusDays(made % 3 == 0 ? 0 : rnd.nextInt(nights)) : today.plusDays(rnd.nextInt(75) - 25);
            LocalDate out = in.plusDays(nights);
            boolean clash = false;
            for (LocalDate[] r : taken.getOrDefault(rid, List.of())) {
                if (in.isBefore(r[1]) && out.isAfter(r[0])) { clash = true; break; }
            }
            if (clash) continue;
            taken.computeIfAbsent(rid, k -> new ArrayList<>()).add(new LocalDate[]{in, out});
            int[] occ = new int[nights];
            Arrays.fill(occ, 40 + rnd.nextInt(30));
            Map<String, Object> q = Pricing.quote(roomPrice.get(idx), in, out, occ, in.minusDays(10));
            int total = ((Number) q.get("total")).intValue();
            String status = out.isBefore(today) ? "CHECKED_OUT"
                    : (in.isBefore(today) ? "CHECKED_IN" : "CONFIRMED");
            LocalDate booked = in.minusDays(3 + rnd.nextInt(12));
            if (booked.isAfter(today)) booked = today.minusDays(rnd.nextInt(14));
            long bid = Db.insert(c,
                    "INSERT INTO bookings(reference,user_id,room_id,check_in,check_out,guests,nights,total,status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    Payments.ref("TC-"), guest, rid, in.toString(), out.toString(), 1 + rnd.nextInt(2), nights, total, status,
                    booked + " 10:00:00");
            Db.insert(c, "INSERT INTO payments(booking_id,method,amount,status,card_last4,reference,paid_at) VALUES(?,?,?,?,?,?,?)",
                    bid, "CARD", total, "PAID", "4242", Payments.ref("PAY-"), booked + " 10:00:00");
            made++;
        }
        c.commit();
        c.setAutoCommit(true);
    }
}
