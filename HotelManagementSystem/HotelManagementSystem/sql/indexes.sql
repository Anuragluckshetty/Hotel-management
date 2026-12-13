-- Indexes that serve the hottest queries.

-- Availability / overlap check: bookings of one room that overlap a date range.
CREATE INDEX IF NOT EXISTS idx_bookings_room_dates ON bookings(room_id, check_in, check_out);

-- Demand pricing and dashboard: bookings by status and date.
CREATE INDEX IF NOT EXISTS idx_bookings_status_dates ON bookings(status, check_in, check_out);

-- "My bookings" lookups.
CREATE INDEX IF NOT EXISTS idx_bookings_user ON bookings(user_id, check_in DESC);

-- Joining a booking to its payment, and revenue reports by payment date.
CREATE INDEX IF NOT EXISTS idx_payments_booking ON payments(booking_id);
CREATE INDEX IF NOT EXISTS idx_payments_paid_at ON payments(paid_at);
