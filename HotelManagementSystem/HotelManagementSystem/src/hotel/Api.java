package hotel;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** REST API: routing, validation and business rules. */
public final class Api {

    public static final class ApiException extends RuntimeException {
        final int status;
        public ApiException(int status, String message) { super(message); this.status = status; }
    }

    interface Handler { Object run(Ctx c) throws Exception; }
    record Route(String method, Pattern pattern, Handler handler) {}

    static final class Ctx {
        final HttpExchange ex;
        Matcher m;
        final Map<String, String> query = new HashMap<>();
        private Map<String, Object> body;
        String token;
        Security.Session session;

        Ctx(HttpExchange ex) {
            this.ex = ex;
            String raw = ex.getRequestURI().getRawQuery();
            if (raw != null) {
                for (String kv : raw.split("&")) {
                    if (kv.isEmpty()) continue;
                    String[] p = kv.split("=", 2);
                    query.put(URLDecoder.decode(p[0], StandardCharsets.UTF_8),
                            p.length > 1 ? URLDecoder.decode(p[1], StandardCharsets.UTF_8) : "");
                }
            }
            String h = ex.getRequestHeaders().getFirst("Authorization");
            if (h != null && h.startsWith("Bearer ")) {
                token = h.substring(7).trim();
                session = Security.session(token);
            }
        }

        long id() { return Long.parseLong(m.group(1)); }

        @SuppressWarnings("unchecked")
        Map<String, Object> body() throws IOException {
            if (body == null) {
                byte[] raw = ex.getRequestBody().readNBytes(65537);
                if (raw.length > 65536) throw new ApiException(413, "Request is too large.");
                Object o = raw.length == 0 ? new HashMap<String, Object>() : Json.parse(new String(raw, StandardCharsets.UTF_8));
                if (!(o instanceof Map)) throw new ApiException(400, "Expected a JSON object.");
                body = (Map<String, Object>) o;
            }
            return body;
        }

        Security.Session user() {
            if (session == null) throw new ApiException(401, "Sign in to continue.");
            return session;
        }

        Security.Session admin() {
            Security.Session s = user();
            if (!"ADMIN".equals(s.role())) throw new ApiException(403, "Only hotel staff can do this.");
            return s;
        }
    }

    static final List<Route> ROUTES = new ArrayList<>();
    static final ReentrantLock BOOKING_LOCK = new ReentrantLock();
    static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    static void add(String method, String path, Handler h) {
        ROUTES.add(new Route(method, Pattern.compile("^" + path.replace("{id}", "(\\d+)") + "$"), h));
    }

    static {
        add("POST", "/api/register", Api::register);
        add("POST", "/api/login", Api::login);
        add("POST", "/api/logout", c -> { Security.endSession(c.token); return ok(); });
        add("GET", "/api/me", c -> Map.of("user", userJson(c.user())));
        add("GET", "/api/rooms/search", Api::search);
        add("GET", "/api/rooms/{id}/quote", Api::roomQuote);
        add("POST", "/api/bookings", Api::createBooking);
        add("GET", "/api/bookings", Api::myBookings);
        add("POST", "/api/bookings/{id}/cancel", Api::cancelBooking);
        add("GET", "/api/admin/stats", Api::stats);
        add("GET", "/api/admin/bookings", Api::adminBookings);
        add("POST", "/api/admin/bookings/{id}/status", Api::setStatus);
        add("GET", "/api/admin/rooms", Api::adminRooms);
        add("POST", "/api/admin/rooms", Api::createRoom);
        add("PUT", "/api/admin/rooms/{id}", Api::updateRoom);
    }

    // ---- plumbing ------------------------------------------------------

    public static void handle(HttpExchange ex) throws IOException {
        int status = 200;
        Object result;
        try {
            Ctx c = new Ctx(ex);
            String path = ex.getRequestURI().getPath();
            Handler h = null;
            boolean pathMatched = false;
            for (Route r : ROUTES) {
                Matcher m = r.pattern().matcher(path);
                if (m.matches()) {
                    pathMatched = true;
                    if (r.method().equals(ex.getRequestMethod())) { c.m = m; h = r.handler(); break; }
                }
            }
            if (h == null) throw new ApiException(pathMatched ? 405 : 404, pathMatched ? "Method not allowed." : "Not found.");
            result = h.run(c);
        } catch (ApiException e) {
            status = e.status;
            result = Map.of("error", e.getMessage());
        } catch (IllegalArgumentException | DateTimeParseException e) {
            status = 400;
            result = Map.of("error", e instanceof DateTimeParseException ? "Dates must look like 2026-12-31." : "Request could not be read.");
        } catch (Exception e) {
            e.printStackTrace();
            status = 500;
            result = Map.of("error", "Something went wrong on our side. Please try again.");
        }
        byte[] out = Json.write(result).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(status, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    static Map<String, Object> ok() { return Map.of("ok", true); }

    static Map<String, Object> m(Object... kv) {
        Map<String, Object> r = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) r.put((String) kv[i], kv[i + 1]);
        return r;
    }

    static ApiException bad(String msg) { return new ApiException(400, msg); }

    static String reqStr(Map<String, Object> b, String key, int max) {
        Object v = b.get(key);
        String s = v == null ? "" : v.toString().trim();
        if (s.isEmpty()) throw bad("Fill in " + key + ".");
        if (s.length() > max) throw bad(key + " is too long.");
        return s;
    }

    static int reqInt(Map<String, Object> b, String key, int min, int max) {
        Object v = b.get(key);
        if (!(v instanceof Number n) || n.doubleValue() != Math.floor(n.doubleValue()))
            throw bad("Enter a whole number for " + key + ".");
        int i = n.intValue();
        if (i < min || i > max) throw bad(key + " must be between " + min + " and " + max + ".");
        return i;
    }

    static Map<String, Object> userJson(Security.Session s) {
        return m("id", s.userId(), "name", s.name(), "role", s.role());
    }

    static Map<String, Object> authResponse(long id, String name, String role, String email) {
        String token = Security.createSession(id, name, role);
        return m("token", token, "user", m("id", id, "name", name, "role", role, "email", email));
    }

    static LocalDate[] stayDates(String in, String out) {
        if (in == null || out == null) throw bad("Choose check-in and check-out dates.");
        LocalDate a = LocalDate.parse(in), b = LocalDate.parse(out);
        if (a.isBefore(LocalDate.now())) throw bad("Check-in can't be in the past.");
        if (!b.isAfter(a)) throw bad("Check-out must be after check-in.");
        if (ChronoUnit.DAYS.between(a, b) > 30) throw bad("Stays are limited to 30 nights.");
        if (ChronoUnit.DAYS.between(LocalDate.now(), a) > 365) throw bad("Bookings open up to one year ahead.");
        return new LocalDate[]{a, b};
    }

    static Map<String, Object> roomJson(Map<String, Object> r) {
        Map<String, Object> o = new LinkedHashMap<>(r);
        String am = String.valueOf(r.get("amenities"));
        o.put("amenities", am.isEmpty() ? List.of() : Arrays.asList(am.split(",")));
        o.put("active", Db.i(r, "active") == 1);
        return o;
    }

    // ---- auth ----------------------------------------------------------

    static Object register(Ctx c) throws Exception {
        Map<String, Object> b = c.body();
        String name = reqStr(b, "name", 80);
        String email = reqStr(b, "email", 120).toLowerCase(Locale.ROOT);
        String pw = reqStr(b, "password", 100);
        if (!EMAIL.matcher(email).matches()) throw bad("Enter a valid email address.");
        if (pw.length() < 8 || !pw.matches(".*[A-Za-z].*") || !pw.matches(".*\\d.*"))
            throw bad("Password needs at least 8 characters, with a letter and a number.");
        String salt = Security.newSalt();
        try (Connection cn = Db.open()) {
            long id = Db.insert(cn, "INSERT INTO users(name,email,password_hash,salt,role) VALUES(?,?,?,?, 'GUEST')",
                    name, email, Security.hash(pw, salt), salt);
            return authResponse(id, name, "GUEST", email);
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("UNIQUE"))
                throw new ApiException(409, "An account with this email already exists. Sign in instead.");
            throw e;
        }
    }

    static Object login(Ctx c) throws Exception {
        Map<String, Object> b = c.body();
        String email = reqStr(b, "email", 120).toLowerCase(Locale.ROOT);
        String pw = reqStr(b, "password", 100);
        long locked = Security.lockedSeconds(email);
        if (locked > 0) throw new ApiException(429, "Too many failed attempts. Try again in " + locked + " seconds.");
        try (Connection cn = Db.open()) {
            Map<String, Object> u = Db.one(cn, "SELECT * FROM users WHERE email = ?", email);
            if (u == null || !Security.verify(pw, (String) u.get("salt"), (String) u.get("passwordHash"))) {
                Security.loginFailed(email);
                throw new ApiException(401, "Email or password is incorrect.");
            }
            Security.loginOk(email);
            return authResponse(((Number) u.get("id")).longValue(), (String) u.get("name"), (String) u.get("role"), email);
        }
    }

    // ---- rooms & pricing -----------------------------------------------

    static Object search(Ctx c) throws Exception {
        LocalDate[] d = stayDates(c.query.get("checkIn"), c.query.get("checkOut"));
        int guests = Integer.parseInt(c.query.getOrDefault("guests", "1"));
        if (guests < 1 || guests > 10) throw bad("Guests must be between 1 and 10.");
        String type = c.query.getOrDefault("type", "");
        try (Connection cn = Db.open()) {
            // One availability query for all rooms (NOT EXISTS uses idx_bookings_room_dates).
            List<Object> params = new ArrayList<>(List.of(guests));
            String typeSql = "";
            if (!type.isEmpty()) { typeSql = " AND r.type = ?"; params.add(type); }
            params.add(d[1].toString());
            params.add(d[0].toString());
            List<Map<String, Object>> rooms = Db.query(cn,
                    "SELECT r.* FROM rooms r WHERE r.active = 1 AND r.capacity >= ?" + typeSql +
                    " AND NOT EXISTS (SELECT 1 FROM bookings b WHERE b.room_id = r.id" +
                    " AND b.status IN ('CONFIRMED','CHECKED_IN') AND b.check_in < ? AND b.check_out > ?)" +
                    " ORDER BY r.base_price, r.number", params.toArray());
            int[] occ = Pricing.occupancy(cn, d[0], d[1]); // computed once, reused for every room
            List<Object> out = new ArrayList<>();
            for (Map<String, Object> r : rooms) {
                Map<String, Object> o = roomJson(r);
                o.put("quote", Pricing.quote(Db.i(r, "basePrice"), d[0], d[1], occ, LocalDate.now()));
                out.add(o);
            }
            return m("checkIn", d[0].toString(), "checkOut", d[1].toString(), "rooms", out);
        }
    }

    static Object roomQuote(Ctx c) throws Exception {
        LocalDate[] d = stayDates(c.query.get("checkIn"), c.query.get("checkOut"));
        try (Connection cn = Db.open()) {
            Map<String, Object> r = Db.one(cn, "SELECT * FROM rooms WHERE id = ? AND active = 1", c.id());
            if (r == null) throw new ApiException(404, "That room isn't available.");
            int[] occ = Pricing.occupancy(cn, d[0], d[1]);
            return m("room", roomJson(r), "quote", Pricing.quote(Db.i(r, "basePrice"), d[0], d[1], occ, LocalDate.now()));
        }
    }

    // ---- bookings ------------------------------------------------------

    static final String BOOKING_SELECT =
            "SELECT b.*, r.number AS room_number, r.type AS room_type, u.name AS guest_name, u.email AS guest_email," +
            " p.method AS pay_method, p.status AS payment_status, p.card_last4, p.refund_amount" +
            " FROM bookings b JOIN rooms r ON r.id = b.room_id JOIN users u ON u.id = b.user_id" +
            " LEFT JOIN payments p ON p.booking_id = b.id";

    @SuppressWarnings("unchecked")
    static Object createBooking(Ctx c) throws Exception {
        Security.Session s = c.user();
        Map<String, Object> b = c.body();
        int roomId = reqInt(b, "roomId", 1, Integer.MAX_VALUE);
        int guests = reqInt(b, "guests", 1, 10);
        LocalDate[] d = stayDates(String.valueOf(b.get("checkIn")), String.valueOf(b.get("checkOut")));
        Object pay = b.get("payment");
        if (!(pay instanceof Map)) throw bad("Choose a payment method.");

        BOOKING_LOCK.lock(); // serialises bookings so two guests can't take the same room
        try (Connection cn = Db.open()) {
            cn.setAutoCommit(false);
            try {
                Map<String, Object> room = Db.one(cn, "SELECT * FROM rooms WHERE id = ? AND active = 1", roomId);
                if (room == null) throw new ApiException(404, "That room isn't available.");
                if (Db.i(room, "capacity") < guests)
                    throw bad("Room " + room.get("number") + " sleeps " + room.get("capacity") + " guests at most.");
                Map<String, Object> clash = Db.one(cn,
                        "SELECT 1 AS x FROM bookings WHERE room_id = ? AND status IN ('CONFIRMED','CHECKED_IN')" +
                        " AND check_in < ? AND check_out > ?", roomId, d[1].toString(), d[0].toString());
                if (clash != null) throw new ApiException(409, "Someone just booked that room for these dates. Please search again.");

                int[] occ = Pricing.occupancy(cn, d[0], d[1]);
                Map<String, Object> q = Pricing.quote(Db.i(room, "basePrice"), d[0], d[1], occ, LocalDate.now());
                int total = ((Number) q.get("total")).intValue();
                int nights = ((Number) q.get("nights")).intValue();

                Payments.Result pr = Payments.charge((Map<String, Object>) pay, total);

                String ref = Payments.ref("TC-");
                long bid = Db.insert(cn,
                        "INSERT INTO bookings(reference,user_id,room_id,check_in,check_out,guests,nights,total,status) VALUES(?,?,?,?,?,?,?,?, 'CONFIRMED')",
                        ref, s.userId(), roomId, d[0].toString(), d[1].toString(), guests, nights, total);
                Db.insert(cn, "INSERT INTO payments(booking_id,method,amount,status,card_last4,reference,paid_at) VALUES(?,?,?,?,?,?, CASE WHEN ? = 'PAID' THEN datetime('now') END)",
                        bid, pr.method(), total, pr.status(), pr.last4(), pr.reference(), pr.status());
                cn.commit();
                return m("booking", Db.one(cn, BOOKING_SELECT + " WHERE b.id = ?", bid), "quote", q);
            } catch (Exception e) {
                cn.rollback();
                throw e;
            }
        } finally {
            BOOKING_LOCK.unlock();
        }
    }

    static Object myBookings(Ctx c) throws Exception {
        Security.Session s = c.user();
        try (Connection cn = Db.open()) {
            return m("bookings", Db.query(cn, BOOKING_SELECT + " WHERE b.user_id = ? ORDER BY b.check_in DESC, b.id DESC", s.userId()));
        }
    }

    static Object cancelBooking(Ctx c) throws Exception {
        Security.Session s = c.user();
        try (Connection cn = Db.open()) {
            cn.setAutoCommit(false);
            try {
                Map<String, Object> b = Db.one(cn, "SELECT * FROM bookings WHERE id = ?", c.id());
                if (b == null || (((Number) b.get("userId")).longValue() != s.userId() && !"ADMIN".equals(s.role())))
                    throw new ApiException(404, "Booking not found.");
                if (!"CONFIRMED".equals(b.get("status")))
                    throw new ApiException(409, "Only upcoming bookings can be cancelled.");
                long daysLeft = ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse((String) b.get("checkIn")));
                int refundPct = daysLeft >= 2 ? 100 : daysLeft >= 1 ? 50 : 0;
                Db.update(cn, "UPDATE bookings SET status = 'CANCELLED' WHERE id = ?", c.id());
                Map<String, Object> p = Db.one(cn, "SELECT * FROM payments WHERE booking_id = ?", c.id());
                int refund = 0;
                if (p != null) {
                    if ("PAID".equals(p.get("status"))) {
                        refund = Db.i(p, "amount") * refundPct / 100;
                        Db.update(cn, "UPDATE payments SET status = 'REFUNDED', refund_amount = ? WHERE id = ?", refund, p.get("id"));
                    } else if ("PENDING".equals(p.get("status"))) {
                        Db.update(cn, "UPDATE payments SET status = 'VOID' WHERE id = ?", p.get("id"));
                    }
                }
                cn.commit();
                return m("ok", true, "refund", refund, "refundPercent", refundPct);
            } catch (Exception e) {
                cn.rollback();
                throw e;
            }
        }
    }

    // ---- admin ---------------------------------------------------------

    static Object stats(Ctx c) throws Exception {
        c.admin();
        String today = LocalDate.now().toString();
        try (Connection cn = Db.open()) {
            int rooms = Db.i(Db.one(cn, "SELECT COUNT(*) AS n FROM rooms WHERE active = 1"), "n");
            int occupied = Db.i(Db.one(cn,
                    "SELECT COUNT(*) AS n FROM bookings WHERE status IN ('CONFIRMED','CHECKED_IN') AND check_in <= ? AND check_out > ?",
                    today, today), "n");
            int arrivals = Db.i(Db.one(cn, "SELECT COUNT(*) AS n FROM bookings WHERE status = 'CONFIRMED' AND check_in = ?", today), "n");
            int departures = Db.i(Db.one(cn, "SELECT COUNT(*) AS n FROM bookings WHERE status = 'CHECKED_IN' AND check_out = ?", today), "n");
            Map<String, Object> rev = Db.one(cn,
                    "SELECT COALESCE(SUM(amount - refund_amount),0) AS total FROM payments WHERE status IN ('PAID','REFUNDED')");
            Map<String, Object> rev30 = Db.one(cn,
                    "SELECT COALESCE(SUM(amount - refund_amount),0) AS total FROM payments WHERE status IN ('PAID','REFUNDED') AND paid_at >= datetime('now','-30 days')");
            List<Map<String, Object>> daily = Db.query(cn,
                    "SELECT substr(paid_at,1,10) AS day, SUM(amount - refund_amount) AS revenue FROM payments" +
                    " WHERE status IN ('PAID','REFUNDED') AND paid_at >= date('now','-13 days') GROUP BY day ORDER BY day");
            Map<String, Integer> byDay = new HashMap<>();
            for (Map<String, Object> r : daily) byDay.put((String) r.get("day"), Db.i(r, "revenue"));
            List<Object> series = new ArrayList<>();
            for (int k = 13; k >= 0; k--) {
                String day = LocalDate.now().minusDays(k).toString();
                series.add(m("day", day, "revenue", byDay.getOrDefault(day, 0)));
            }
            List<Map<String, Object>> byStatus = Db.query(cn, "SELECT status, COUNT(*) AS n FROM bookings GROUP BY status");
            return m("rooms", rooms, "occupiedToday", occupied, "occupancyPct", rooms == 0 ? 0 : Math.round(100f * occupied / rooms),
                    "arrivalsToday", arrivals, "departuresToday", departures,
                    "revenueTotal", Db.i(rev, "total"), "revenue30", Db.i(rev30, "total"),
                    "dailyRevenue", series, "bookingsByStatus", byStatus);
        }
    }

    static Object adminBookings(Ctx c) throws Exception {
        c.admin();
        String status = c.query.getOrDefault("status", "");
        String q = c.query.getOrDefault("q", "").trim();
        StringBuilder sql = new StringBuilder(BOOKING_SELECT + " WHERE 1=1");
        List<Object> p = new ArrayList<>();
        if (!status.isEmpty()) { sql.append(" AND b.status = ?"); p.add(status); }
        if (!q.isEmpty()) {
            sql.append(" AND (u.name LIKE ? OR u.email LIKE ? OR b.reference LIKE ? OR r.number = ?)");
            String like = "%" + q + "%";
            p.add(like); p.add(like); p.add(like); p.add(q);
        }
        sql.append(" ORDER BY b.check_in DESC, b.id DESC LIMIT 200");
        try (Connection cn = Db.open()) {
            return m("bookings", Db.query(cn, sql.toString(), p.toArray()));
        }
    }

    static Object setStatus(Ctx c) throws Exception {
        c.admin();
        String next = reqStr(c.body(), "status", 20);
        try (Connection cn = Db.open()) {
            cn.setAutoCommit(false);
            try {
                Map<String, Object> b = Db.one(cn, "SELECT * FROM bookings WHERE id = ?", c.id());
                if (b == null) throw new ApiException(404, "Booking not found.");
                String cur = (String) b.get("status");
                boolean legal = ("CHECKED_IN".equals(next) && "CONFIRMED".equals(cur))
                        || ("CHECKED_OUT".equals(next) && "CHECKED_IN".equals(cur));
                if (!legal) throw new ApiException(409, "A " + cur.toLowerCase().replace('_', ' ') + " booking can't change to " + next.toLowerCase().replace('_', ' ') + ".");
                Db.update(cn, "UPDATE bookings SET status = ? WHERE id = ?", next, c.id());
                if ("CHECKED_OUT".equals(next)) // guests who chose pay-at-hotel settle at check-out
                    Db.update(cn, "UPDATE payments SET status = 'PAID', paid_at = datetime('now') WHERE booking_id = ? AND status = 'PENDING'", c.id());
                cn.commit();
                return ok();
            } catch (Exception e) {
                cn.rollback();
                throw e;
            }
        }
    }

    static Object adminRooms(Ctx c) throws Exception {
        c.admin();
        try (Connection cn = Db.open()) {
            List<Object> out = new ArrayList<>();
            for (Map<String, Object> r : Db.query(cn, "SELECT * FROM rooms ORDER BY number")) out.add(roomJson(r));
            return m("rooms", out);
        }
    }

    static Object createRoom(Ctx c) throws Exception {
        c.admin();
        Map<String, Object> b = c.body();
        String number = reqStr(b, "number", 10), type = reqStr(b, "type", 30);
        int cap = reqInt(b, "capacity", 1, 10), price = reqInt(b, "basePrice", 500, 200000);
        String amenities = b.get("amenities") == null ? "" : b.get("amenities").toString().trim();
        try (Connection cn = Db.open()) {
            long id = Db.insert(cn, "INSERT INTO rooms(number,type,capacity,base_price,amenities) VALUES(?,?,?,?,?)",
                    number, type, cap, price, amenities);
            return m("room", roomJson(Db.one(cn, "SELECT * FROM rooms WHERE id = ?", id)));
        } catch (SQLException e) {
            if (e.getMessage() != null && e.getMessage().contains("UNIQUE"))
                throw new ApiException(409, "Room " + number + " already exists.");
            throw e;
        }
    }

    static Object updateRoom(Ctx c) throws Exception {
        c.admin();
        Map<String, Object> b = c.body();
        int price = reqInt(b, "basePrice", 500, 200000);
        boolean active = !Boolean.FALSE.equals(b.get("active"));
        try (Connection cn = Db.open()) {
            int n = Db.update(cn, "UPDATE rooms SET base_price = ?, active = ? WHERE id = ?", price, active ? 1 : 0, c.id());
            if (n == 0) throw new ApiException(404, "Room not found.");
            return ok();
        }
    }
}
