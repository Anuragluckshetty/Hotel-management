-- Tables for the Hotel Management System (SQLite)

CREATE TABLE IF NOT EXISTS users (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    name          TEXT NOT NULL,
    email         TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    salt          TEXT NOT NULL,
    role          TEXT NOT NULL DEFAULT 'GUEST' CHECK (role IN ('GUEST','ADMIN')),
    created_at    TEXT NOT NULL DEFAULT (datetime('now'))
);

CREATE TABLE IF NOT EXISTS rooms (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    number     TEXT NOT NULL UNIQUE,
    type       TEXT NOT NULL,
    capacity   INTEGER NOT NULL CHECK (capacity > 0),
    base_price INTEGER NOT NULL CHECK (base_price > 0),
    amenities  TEXT NOT NULL DEFAULT '',
    active     INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE IF NOT EXISTS bookings (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    reference  TEXT NOT NULL UNIQUE,
    user_id    INTEGER NOT NULL REFERENCES users(id),
    room_id    INTEGER NOT NULL REFERENCES rooms(id),
    check_in   TEXT NOT NULL,
    check_out  TEXT NOT NULL,
    guests     INTEGER NOT NULL,
    nights     INTEGER NOT NULL,
    total      INTEGER NOT NULL,
    status     TEXT NOT NULL DEFAULT 'CONFIRMED'
               CHECK (status IN ('CONFIRMED','CHECKED_IN','CHECKED_OUT','CANCELLED')),
    created_at TEXT NOT NULL DEFAULT (datetime('now')),
    CHECK (check_out > check_in)
);

CREATE TABLE IF NOT EXISTS payments (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    booking_id    INTEGER NOT NULL REFERENCES bookings(id),
    method        TEXT NOT NULL CHECK (method IN ('CARD','UPI','PAY_AT_HOTEL')),
    amount        INTEGER NOT NULL,
    status        TEXT NOT NULL CHECK (status IN ('PAID','PENDING','REFUNDED','VOID')),
    card_last4    TEXT,
    reference     TEXT NOT NULL,
    refund_amount INTEGER NOT NULL DEFAULT 0,
    paid_at       TEXT
);
