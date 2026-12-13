const $ = id => document.getElementById(id);
let currentTab = 'overview';

function showApp(on) {
  $('gate').hidden = on;
  $('app').hidden = !on;
  $('signOut').hidden = !on;
  if (on) loadTab(currentTab);
}

$('gateForm').addEventListener('submit', async e => {
  e.preventDefault();
  $('gErr').hidden = true;
  try {
    const auth = await API.post('/login', { email: $('gEmail').value, password: $('gPass').value });
    if (auth.user.role !== 'ADMIN') throw new Error('This account does not have staff access.');
    API.save(auth);
    showApp(true);
  } catch (err) {
    $('gErr').textContent = err.message;
    $('gErr').hidden = false;
  }
});

$('signOut').addEventListener('click', async () => {
  try { await API.post('/logout'); } catch (e) { /* already signed out */ }
  API.clear();
  showApp(false);
});

document.querySelectorAll('[data-tab]').forEach(b => b.addEventListener('click', () => {
  currentTab = b.dataset.tab;
  document.querySelectorAll('[data-tab]').forEach(x => x.setAttribute('aria-selected', String(x === b)));
  ['overview', 'bookings', 'rooms'].forEach(t => { $('tab-' + t).hidden = t !== currentTab; });
  loadTab(currentTab);
}));

async function loadTab(tab) {
  try {
    if (tab === 'overview') await loadOverview();
    if (tab === 'bookings') await loadBookings();
    if (tab === 'rooms') await loadRooms();
  } catch (err) {
    if (err.status === 401 || err.status === 403) { API.clear(); showApp(false); return; }
    toast(err.message);
  }
}

/* ---------- overview ---------- */
async function loadOverview() {
  const s = await API.get('/admin/stats');
  const max = Math.max(1, ...s.dailyRevenue.map(d => d.revenue));
  const bars = s.dailyRevenue.map(d =>
    '<div class="bar" title="' + esc(fmtDay(d.day)) + ': ' + money(d.revenue) + '"><i style="height:' + Math.round(100 * d.revenue / max) + '%"></i>' +
    '<span>' + esc(d.day.slice(8)) + '</span></div>').join('');
  const byStatus = s.bookingsByStatus.map(x => '<span class="badge ' + esc(x.status) + '">' + esc(label(x.status)) + ': ' + x.n + '</span>').join(' ');
  $('tab-overview').innerHTML =
    '<div class="tiles">' +
    tile(s.occupancyPct + '%', 'Occupied tonight (' + s.occupiedToday + ' of ' + s.rooms + ' rooms)') +
    tile(s.arrivalsToday, 'Arrivals still to check in') +
    tile(s.departuresToday, 'Departures to check out') +
    tile(money(s.revenue30), 'Revenue, last 30 days') +
    tile(money(s.revenueTotal), 'Revenue, all time') + '</div>' +
    '<div class="panel"><h3>Revenue per day, last 14 days</h3><div class="bars">' + bars + '</div></div>' +
    '<div class="panel"><h3>Bookings by status</h3>' + byStatus + '</div>';
}
const tile = (v, l) => '<div class="tile"><b>' + esc(v) + '</b><span>' + esc(l) + '</span></div>';

/* ---------- bookings ---------- */
async function loadBookings() {
  const box = $('tab-bookings');
  if (!$('fStatus')) {
    box.innerHTML = '<div class="toolbar"><div class="field"><label for="fStatus">Status</label><select id="fStatus">' +
      '<option value="">All</option><option value="CONFIRMED">Confirmed</option><option value="CHECKED_IN">Checked in</option>' +
      '<option value="CHECKED_OUT">Checked out</option><option value="CANCELLED">Cancelled</option></select></div>' +
      '<div class="field"><label for="fQuery">Search guest, email, reference or room</label><input type="text" id="fQuery"></div>' +
      '<button class="btn ghost" type="button" id="fGo">Search</button></div><div id="bkTable"></div>';
    $('fStatus').addEventListener('change', loadBookings);
    $('fGo').addEventListener('click', loadBookings);
    $('fQuery').addEventListener('keydown', e => { if (e.key === 'Enter') loadBookings(); });
  }
  const q = new URLSearchParams({ status: $('fStatus').value, q: $('fQuery').value });
  const { bookings } = await API.get('/admin/bookings?' + q);
  if (!bookings.length) { $('bkTable').innerHTML = '<div class="notice">No bookings match.</div>'; return; }
  $('bkTable').innerHTML = '<div class="scroll"><table><thead><tr><th>Reference</th><th>Guest</th><th>Room</th><th>Stay</th><th>Status</th><th>Payment</th><th class="num">Total</th><th>Actions</th></tr></thead><tbody>' +
    bookings.map(b => '<tr><td>' + esc(b.reference) + '</td><td>' + esc(b.guestName) + '<br><span class="muted">' + esc(b.guestEmail) + '</span></td>' +
      '<td>' + esc(b.roomNumber) + '<br><span class="muted">' + esc(b.roomType) + '</span></td>' +
      '<td>' + esc(fmtDate(b.checkIn)) + '<br><span class="muted">to ' + esc(fmtDate(b.checkOut)) + '</span></td>' +
      '<td><span class="badge ' + esc(b.status) + '">' + esc(label(b.status)) + '</span></td>' +
      '<td><span class="badge ' + esc(b.paymentStatus) + '">' + esc(label(b.paymentStatus)) + '</span><br><span class="muted">' + esc(label(b.payMethod)) + (b.cardLast4 ? ' ending ' + esc(b.cardLast4) : '') + '</span></td>' +
      '<td class="num">' + money(b.total) + '</td><td><div class="actions">' +
      (b.status === 'CONFIRMED' ? '<button class="btn small" data-st="CHECKED_IN" data-id="' + b.id + '">Check in</button><button class="btn danger small" data-cancel="' + b.id + '">Cancel</button>' : '') +
      (b.status === 'CHECKED_IN' ? '<button class="btn small" data-st="CHECKED_OUT" data-id="' + b.id + '">Check out</button>' : '') +
      '</div></td></tr>').join('') + '</tbody></table></div>';
}

$('tab-bookings').addEventListener('click', async e => {
  const t = e.target.closest('[data-st],[data-cancel]');
  if (!t) return;
  try {
    if (t.dataset.st) {
      await API.post('/admin/bookings/' + t.dataset.id + '/status', { status: t.dataset.st });
      toast('Booking updated.');
    } else {
      if (!confirm('Cancel this booking? The standard refund policy applies.')) return;
      const r = await API.post('/bookings/' + t.dataset.cancel + '/cancel');
      toast(r.refund ? 'Cancelled. ' + money(r.refund) + ' refunded.' : 'Cancelled.');
    }
    loadBookings();
  } catch (err) { toast(err.message); }
});

/* ---------- rooms ---------- */
async function loadRooms() {
  const { rooms } = await API.get('/admin/rooms');
  $('tab-rooms').innerHTML =
    '<div class="panel"><h3>Add a room</h3><form id="roomForm" class="toolbar" novalidate>' +
    '<div class="field"><label for="rNum">Room number</label><input type="text" id="rNum"></div>' +
    '<div class="field"><label for="rType">Type</label><select id="rType"><option>Standard</option><option>Deluxe</option><option>Family</option><option>Suite</option></select></div>' +
    '<div class="field"><label for="rCap">Sleeps</label><input type="number" id="rCap" min="1" max="10" value="2"></div>' +
    '<div class="field"><label for="rPrice">Base price (₹ per night)</label><input type="number" id="rPrice" min="500" value="3000"></div>' +
    '<div class="field"><label for="rAm">Amenities, comma separated</label><input type="text" id="rAm" placeholder="WiFi,Air conditioning"></div>' +
    '<button class="btn" type="submit">Add room</button></form></div>' +
    '<div class="scroll"><table><thead><tr><th>Room</th><th>Type</th><th>Sleeps</th><th>Base price (₹ per night)</th><th>For sale</th><th></th></tr></thead><tbody>' +
    rooms.map(r => '<tr><td>' + esc(r.number) + '</td><td>' + esc(r.type) + '</td><td>' + r.capacity + '</td>' +
      '<td><input class="inline-price" type="number" min="500" value="' + r.basePrice + '" id="p' + r.id + '" aria-label="Base price for room ' + esc(r.number) + '"></td>' +
      '<td><input type="checkbox" id="a' + r.id + '"' + (r.active ? ' checked' : '') + ' aria-label="Room ' + esc(r.number) + ' is for sale"></td>' +
      '<td><button class="btn ghost small" data-save="' + r.id + '">Save changes</button></td></tr>').join('') + '</tbody></table></div>';
  $('roomForm').addEventListener('submit', async e => {
    e.preventDefault();
    try {
      await API.post('/admin/rooms', { number: $('rNum').value, type: $('rType').value, capacity: Number($('rCap').value), basePrice: Number($('rPrice').value), amenities: $('rAm').value });
      toast('Room added.');
      loadRooms();
    } catch (err) { toast(err.message); }
  });
}

$('tab-rooms').addEventListener('click', async e => {
  const t = e.target.closest('[data-save]');
  if (!t) return;
  const id = t.dataset.save;
  try {
    await API.put('/admin/rooms/' + id, { basePrice: Number($('p' + id).value), active: $('a' + id).checked });
    toast('Room saved.');
  } catch (err) { toast(err.message); }
});

// Start: verify the stored session is a staff session.
(async () => {
  if (API.token && API.user && API.user.role === 'ADMIN') {
    try { await API.get('/me'); showApp(true); return; } catch (e) { API.clear(); }
  }
  showApp(false);
})();
