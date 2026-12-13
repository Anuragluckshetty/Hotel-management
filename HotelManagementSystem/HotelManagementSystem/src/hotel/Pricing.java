package hotel;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Dynamic pricing. Each night's rate is the room's base price multiplied by
 * a day-of-week factor, a seasonal factor and a demand (hotel occupancy) factor.
 * Stay-level discounts (long stay, book early) and GST are applied on top.
 */
public final class Pricing {
    // GST on room tariffs. Adjust here if the rates change.
    public static final int GST_THRESHOLD = 7500;
    public static final int GST_LOW = 5;
    public static final int GST_HIGH = 18;

    /** Occupancy percentage of the hotel for each night of the stay. One query for the whole stay. */
    public static int[] occupancy(Connection c, LocalDate in, LocalDate out) throws SQLException {
        int total = Db.i(Db.one(c, "SELECT COUNT(*) AS n FROM rooms WHERE active = 1"), "n");
        int nights = (int) ChronoUnit.DAYS.between(in, out);
        int[] booked = new int[nights];
        List<Map<String, Object>> rows = Db.query(c,
                "SELECT check_in, check_out FROM bookings WHERE status IN ('CONFIRMED','CHECKED_IN') AND check_in < ? AND check_out > ?",
                out.toString(), in.toString());
        for (Map<String, Object> b : rows) {
            LocalDate bi = LocalDate.parse((String) b.get("checkIn"));
            LocalDate bo = LocalDate.parse((String) b.get("checkOut"));
            for (int d = 0; d < nights; d++) {
                LocalDate day = in.plusDays(d);
                if (!day.isBefore(bi) && day.isBefore(bo)) booked[d]++;
            }
        }
        int[] pct = new int[nights];
        for (int d = 0; d < nights; d++) pct[d] = total == 0 ? 0 : Math.round(100f * booked[d] / total);
        return pct;
    }

    public static Map<String, Object> quote(int basePrice, LocalDate in, LocalDate out, int[] occPct, LocalDate today) {
        int nights = (int) ChronoUnit.DAYS.between(in, out);
        List<Object> nightList = new ArrayList<>();
        int subtotal = 0;
        for (int d = 0; d < nights; d++) {
            LocalDate day = in.plusDays(d);
            List<String> tags = new ArrayList<>();
            double f = 1.0;

            DayOfWeek dow = day.getDayOfWeek();
            if (dow == DayOfWeek.FRIDAY || dow == DayOfWeek.SATURDAY) { f *= 1.20; tags.add("Weekend +20%"); }

            int m = day.getMonthValue(), dm = day.getDayOfMonth();
            if ((m == 12 && dm >= 20) || (m == 1 && dm <= 5)) { f *= 1.30; tags.add("Festive peak +30%"); }
            else if (m >= 10) { f *= 1.15; tags.add("High season +15%"); }
            else if (m >= 6 && m <= 9) { f *= 0.90; tags.add("Low season -10%"); }

            int occ = occPct[d];
            if (occ >= 80) { f *= 1.20; tags.add("High demand +20%"); }
            else if (occ >= 60) { f *= 1.10; tags.add("Busy +10%"); }
            else if (occ <= 20) { f *= 0.95; tags.add("Quiet night -5%"); }

            int rate = (int) (Math.round(basePrice * f / 10.0) * 10);
            subtotal += rate;
            Map<String, Object> n = new LinkedHashMap<>();
            n.put("date", day.toString());
            n.put("rate", rate);
            n.put("occupancyPct", occ);
            n.put("tags", tags);
            nightList.add(n);
        }

        long daysAhead = ChronoUnit.DAYS.between(today, in);
        List<Object> discounts = new ArrayList<>();
        int pct = 0;
        int stayPct = nights >= 7 ? 12 : nights >= 4 ? 6 : 0;
        if (stayPct > 0) { pct += stayPct; discounts.add(disc("Long stay (" + nights + " nights)", stayPct, subtotal)); }
        int earlyPct = daysAhead >= 30 ? 8 : daysAhead >= 14 ? 4 : 0;
        if (earlyPct > 0) { pct += earlyPct; discounts.add(disc("Book early", earlyPct, subtotal)); }

        int discountTotal = (int) Math.round(subtotal * pct / 100.0);
        int taxable = subtotal - discountTotal;
        int avg = nights == 0 ? 0 : taxable / nights;
        int taxRate = avg <= GST_THRESHOLD ? GST_LOW : GST_HIGH;
        int tax = (int) Math.round(taxable * taxRate / 100.0);

        Map<String, Object> q = new LinkedHashMap<>();
        q.put("nights", nights);
        q.put("nightly", nightList);
        q.put("subtotal", subtotal);
        q.put("discounts", discounts);
        q.put("discountTotal", discountTotal);
        q.put("taxable", taxable);
        q.put("taxRate", taxRate);
        q.put("tax", tax);
        q.put("total", taxable + tax);
        q.put("avgRate", nights == 0 ? 0 : Math.round((float) subtotal / nights));
        return q;
    }

    private static Map<String, Object> disc(String label, int pct, int subtotal) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("label", label);
        d.put("percent", pct);
        d.put("amount", (int) Math.round(subtotal * pct / 100.0));
        return d;
    }
}
