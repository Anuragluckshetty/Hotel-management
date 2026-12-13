package hotel;

import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

/**
 * Measures the room-availability search before and after the SQL optimisations.
 *
 *   baseline  : one query per room (N+1 pattern), no indexes
 *   optimised : one NOT EXISTS query for all rooms, backed by idx_bookings_room_dates
 *
 * Run it with ./benchmark.sh - results depend on your machine, so the script prints
 * the numbers it measured instead of using fixed figures.
 */
public final class Benchmark {
    static final int ROOMS = 120, BOOKINGS_PER_ROOM = 800, QUERIES = 25;
    static final String ACTIVE = "status IN ('CONFIRMED','CHECKED_IN')";

    public static void main(String[] args) throws Exception {
        System.setProperty("hotel.db", "data/bench.db");
        Files.deleteIfExists(Paths.get("data/bench.db"));
        Files.deleteIfExists(Paths.get("data/bench.db-wal"));
        Files.deleteIfExists(Paths.get("data/bench.db-shm"));
        Files.createDirectories(Paths.get("data"));

        try (Connection c = DriverManager.getConnection("jdbc:sqlite:data/bench.db")) {
            Db.runScript(c, "sql/schema.sql");
            System.out.println("Loading " + ROOMS + " rooms and " + (ROOMS * BOOKINGS_PER_ROOM) + " bookings...");
            load(c);

            Random rnd = new Random(42);
            LocalDate base = LocalDate.of(2024, 1, 1);
            List<LocalDate[]> ranges = new ArrayList<>();
            for (int k = 0; k < QUERIES; k++) {
                LocalDate in = base.plusDays(rnd.nextInt(BOOKINGS_PER_ROOM * 2));
                ranges.add(new LocalDate[]{in, in.plusDays(1 + rnd.nextInt(5))});
            }

            for (LocalDate[] r : ranges) {
                if (run(c, r, false) != run(c, r, true)) throw new IllegalStateException("Query styles disagree for " + r[0]);
            }
            System.out.println("Check passed: both query styles return the same free rooms for all " + QUERIES + " searches.");

            double baseNoIdx = time(c, ranges, false);
            double oneNoIdx = time(c, ranges, true);
            Db.runScript(c, "sql/indexes.sql");
            try (Statement st = c.createStatement()) { st.execute("ANALYZE"); }
            double baseIdx = time(c, ranges, false);
            double oneIdx = time(c, ranges, true);

            System.out.println();
            System.out.printf("Average time per availability search (%d searches, %d bookings)%n", QUERIES, ROOMS * BOOKINGS_PER_ROOM);
            System.out.printf("  baseline  (query per room, no indexes) : %9.1f ms%n", baseNoIdx);
            System.out.printf("  single query, no indexes               : %9.1f ms%n", oneNoIdx);
            System.out.printf("  baseline  (query per room, indexed)    : %9.1f ms%n", baseIdx);
            System.out.printf("  optimised (single query, indexed)      : %9.1f ms%n", oneIdx);
            System.out.printf("%nImprovement, baseline -> optimised: %.1f%% less time per search%n", 100 * (baseNoIdx - oneIdx) / baseNoIdx);

            System.out.println("\nQuery plan of the optimised search:");
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("EXPLAIN QUERY PLAN " + single().replace("?", "'2024-06-01'"))) {
                while (rs.next()) System.out.println("  " + rs.getString("detail"));
            }
        }
        Files.deleteIfExists(Paths.get("data/bench.db"));
    }

    static String single() {
        return "SELECT r.id FROM rooms r WHERE r.active = 1 AND NOT EXISTS (SELECT 1 FROM bookings b WHERE b.room_id = r.id AND b." + ACTIVE
                + " AND b.check_in < ? AND b.check_out > ?)";
    }

    static void load(Connection c) throws SQLException {
        c.setAutoCommit(false);
        try (PreparedStatement u = c.prepareStatement("INSERT INTO users(name,email,password_hash,salt) VALUES('Bench','b@b.c','x','x')")) { u.executeUpdate(); }
        try (PreparedStatement r = c.prepareStatement("INSERT INTO rooms(number,type,capacity,base_price) VALUES(?,?,?,?)");
             PreparedStatement b = c.prepareStatement("INSERT INTO bookings(reference,user_id,room_id,check_in,check_out,guests,nights,total,status) VALUES(?,?,?,?,?,?,?,?,?)")) {
            Random rnd = new Random(1);
            int ref = 0;
            for (int room = 1; room <= ROOMS; room++) {
                r.setString(1, "R" + room); r.setString(2, "Standard"); r.setInt(3, 2); r.setInt(4, 3000);
                r.executeUpdate();
                LocalDate d = LocalDate.of(2024, 1, 1);
                for (int k = 0; k < BOOKINGS_PER_ROOM; k++) {
                    d = d.plusDays(rnd.nextInt(2));
                    int n = 1 + rnd.nextInt(3);
                    b.setString(1, "B" + (ref++)); b.setInt(2, 1); b.setInt(3, room);
                    b.setString(4, d.toString()); b.setString(5, d.plusDays(n).toString());
                    b.setInt(6, 2); b.setInt(7, n); b.setInt(8, 3000 * n);
                    b.setString(9, rnd.nextInt(10) == 0 ? "CANCELLED" : "CONFIRMED");
                    b.addBatch();
                    d = d.plusDays(n);
                }
                b.executeBatch();
            }
        }
        c.commit();
        c.setAutoCommit(true);
    }

    /** Average milliseconds per search over all date ranges (after one warm-up search). */
    static double time(Connection c, List<LocalDate[]> ranges, boolean singleQuery) throws SQLException {
        run(c, ranges.get(0), singleQuery);
        long t0 = System.nanoTime();
        for (LocalDate[] r : ranges) run(c, r, singleQuery);
        return (System.nanoTime() - t0) / 1e6 / ranges.size();
    }

    static int run(Connection c, LocalDate[] r, boolean singleQuery) throws SQLException {
        int free = 0;
        if (singleQuery) {
            try (PreparedStatement ps = c.prepareStatement(single())) {
                ps.setString(1, r[1].toString());
                ps.setString(2, r[0].toString());
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) free++; }
            }
        } else {
            for (int room = 1; room <= ROOMS; room++) {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT COUNT(*) FROM bookings WHERE room_id = ? AND " + ACTIVE + " AND check_in < ? AND check_out > ?")) {
                    ps.setInt(1, room);
                    ps.setString(2, r[1].toString());
                    ps.setString(3, r[0].toString());
                    try (ResultSet rs = ps.executeQuery()) { if (rs.next() && rs.getInt(1) == 0) free++; }
                }
            }
        }
        return free;
    }
}
