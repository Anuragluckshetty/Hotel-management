# Hotel Management System

A full-stack hotel management system for room booking and administration, built with **Java**, **SQL (SQLite)**, **HTML**, **CSS** and **JavaScript**.

Guests search for rooms, see how every night is priced, and book with a payment method. Hotel staff manage bookings, rooms, prices and see a live dashboard.

| Guest site | Staff dashboard |
| --- | --- |
| ![Guest search](docs/guest-search.png) | ![Staff dashboard](docs/admin-dashboard.png) |

## Features

- **Authentication and roles:** sign up and sign in, PBKDF2-SHA256 password hashing with per-user salts, session tokens, lockout after repeated failed logins, separate guest and staff (admin) permissions enforced on the server.
- **Room booking:** date search with availability, guest and room-type filters, double-booking protection (checked in a database transaction behind a lock), 30-night limit, cancellation with a refund policy.
- **Dynamic pricing:** each night's rate is built from the room's base price, then adjusted for weekends, season and hotel demand (occupancy). Stay discounts and GST are added on top. The booking screen shows the reason for every night's rate. Details below.
- **Payment handling:** card, UPI and pay-at-hotel. Card numbers are validated (Luhn, expiry, CVV) and only the last four digits are stored. Refunds are recorded when a paid booking is cancelled. The gateway is a simulator, so no real money moves.
- **Staff dashboard:** occupancy tonight, arrivals and departures, 30-day and all-time revenue, a 14-day revenue chart, booking search and filters, check-in and check-out actions, cancellations, adding rooms, and changing prices or taking rooms off sale.
- **Optimized SQL:** composite indexes, one availability query instead of one per room, and one occupancy query per stay. A benchmark is included (see below).

## Tech stack

| Layer | Technology |
| --- | --- |
| Backend | Java 17+ using only the JDK's built-in `HttpServer` (no frameworks), JDBC |
| Database | SQLite via the `sqlite-jdbc` driver (included in `lib/`) |
| Frontend | HTML, CSS and vanilla JavaScript (no build step) |

## Getting started

You need **JDK 17 or newer** (check with `javac -version`). Nothing else has to be installed.

```bash
# Linux / macOS
./run.sh

# Windows
run.bat
```

Then open <http://localhost:8080>. The first start creates `data/hotel.db` with demo rooms and bookings. To use another port, set the `PORT` environment variable. To reset all data, stop the server and delete the `data/` folder's `.db` files.

### Demo accounts

| Role | Email | Password |
| --- | --- | --- |
| Staff | `admin@hotel.com` | `Admin@123` |
| Guest | `guest@example.com` | `Guest@123` |

Staff open the dashboard at <http://localhost:8080/admin.html>. Change these passwords before using the system anywhere real.

### Test payments

| Method | What to enter | Result |
| --- | --- | --- |
| Card | `4242 4242 4242 4242`, any future expiry, any 3-digit code | Paid |
| Card | a number ending in `0002` (Luhn valid, e.g. `4000 0000 0000 0002`) | Declined |
| UPI | `name@bank` | Paid |
| Pay at hotel | nothing | Pending until check-out |

## Project structure

```
HotelManagementSystem/
├── src/hotel/
│   ├── Server.java      HTTP server and static file serving
│   ├── Api.java         routes, validation, booking and admin logic
│   ├── Pricing.java     dynamic pricing, discounts and GST
│   ├── Payments.java    payment validation and gateway simulator
│   ├── Security.java    password hashing, sessions, login lockout
│   ├── Db.java          connections, query helpers, demo data
│   ├── Json.java        small JSON reader and writer
│   └── Benchmark.java   SQL performance benchmark
├── sql/
│   ├── schema.sql       tables
│   └── indexes.sql      indexes
├── web/
│   ├── index.html       guest site (search, book, my bookings)
│   ├── admin.html       staff dashboard
│   ├── css/style.css
│   └── js/              api.js, app.js, admin.js
├── lib/sqlite-jdbc.jar  database driver
├── docs/                screenshots
├── run.sh / run.bat     compile and start
└── benchmark.sh / .bat  run the SQL benchmark
```

## Dynamic pricing

For every night of a stay:

```
rate = base price x weekend x season x demand      (rounded to the nearest 10)
```

| Factor | Rule |
| --- | --- |
| Weekend | Friday and Saturday nights +20% |
| Season | 20 Dec to 5 Jan +30%, October to 19 Dec +15%, June to September -10% |
| Demand | hotel 80% or more full +20%, 60% or more +10%, 20% or less -5% |

Then, on the stay total:

- **Long stay:** 4 to 6 nights -6%, 7 or more nights -12%
- **Book early:** 14 to 29 days ahead -4%, 30 or more days ahead -8%
- **GST:** 5% when the average nightly rate is ₹7,500 or less, otherwise 18%

All of these numbers live in `Pricing.java`, including the GST rates, so check them against current rules and adjust before real use.

Cancellation refunds: full if check-in is 2 or more days away, 50% if 1 day away, none if sooner.

## SQL optimization

The availability search is the busiest query in the system. It was improved in three ways:

1. **Composite index** `idx_bookings_room_dates (room_id, check_in, check_out)` so the overlap check for a room is an index range search instead of a table scan.
2. **One query instead of one per room.** Availability for all rooms is a single `NOT EXISTS` query rather than looping over rooms (the N+1 pattern).
3. **One occupancy query per stay.** Demand pricing reads all overlapping bookings once and counts nights in memory, instead of one query per night per room.

Other indexes cover "my bookings", booking status filters and payment lookups (`sql/indexes.sql`).

### Measure it yourself

```bash
./benchmark.sh      # Windows: benchmark.bat
```

It builds a temporary database with 120 rooms and 96,000 bookings, checks that both query styles return identical results, then times the old and new approach. Example output from one development run:

```
baseline  (query per room, no indexes) :   524.4 ms
optimised (single query, indexed)      :     3.4 ms
```

Your numbers will differ with your hardware and data size. This is a synthetic benchmark, so quote the figures you measure on your own machine and describe the data you used.

## API overview

All endpoints are under `/api`. Send `Authorization: Bearer <token>` for protected routes.

| Method and path | Access | Purpose |
| --- | --- | --- |
| `POST /register`, `POST /login`, `POST /logout` | public / signed in | account and session |
| `GET /me` | signed in | current user |
| `GET /rooms/search?checkIn&checkOut&guests&type` | public | free rooms with priced quotes |
| `GET /rooms/{id}/quote?checkIn&checkOut` | public | night-by-night price breakdown |
| `POST /bookings` | guest | book and pay |
| `GET /bookings` | guest | my bookings |
| `POST /bookings/{id}/cancel` | owner or staff | cancel and refund |
| `GET /admin/stats` | staff | dashboard numbers |
| `GET /admin/bookings?status&q` | staff | search all bookings |
| `POST /admin/bookings/{id}/status` | staff | check in or check out |
| `GET/POST /admin/rooms`, `PUT /admin/rooms/{id}` | staff | list, add, price or retire rooms |

## Security notes

- All SQL uses prepared statements. Responses and the UI escape user-provided text.
- Passwords are hashed with PBKDF2 (120,000 iterations). Full card numbers and CVVs are never stored.
- Sessions are held in memory and last 8 hours, so restarting the server signs everyone out.
- This is a learning and portfolio project. Before real use, add HTTPS, a real payment provider, persistent sessions, and rate limiting at the network edge.

## Possible next steps

- Real payment gateway integration
- Email confirmations and invoices
- Room photos and a calendar view for staff
- Move to PostgreSQL or MySQL for multi-server deployment

## License

MIT
