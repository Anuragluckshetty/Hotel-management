const $ = id => document.getElementById(id);
const state = { search: null, pending: null, authMode: 'login' };

/* ---------- navigation and account ---------- */
function renderNav() {
  const u = API.user;
  $('accountBtn').textContent = u ? 'Sign out (' + u.name.split(' ')[0] + ')' : 'Sign in';
  $('navBookings').hidden = !u;
  $('navAdmin').hidden = !(u && u.role === 'ADMIN');
}

function showView() {
  const bookings = location.hash === '#bookings' && API.user;
  $('viewRooms').hidden = !!bookings;
  document.querySelector('.desk').hidden = !!bookings;
  $('viewBookings').hidden = !bookings;
  const mark = (el, on) => on ? el.setAttribute('aria-current', 'page') : el.removeAttribute('aria-current');
  mark($('navRooms'), !bookings);
  mark($('navBookings'), !!bookings);
  if (bookings) loadBookings();
}

$('accountBtn').addEventListener('click', async () => {
  if (API.user) {
    try { await API.post('/logout'); } catch (e) { /* session may already be gone */ }
    API.clear();
    renderNav();
    location.hash = '#rooms';
    showView();
  } else openAuth();
});
window.addEventListener('hashchange', showView);

/* ---------- auth dialog ---------- */
function setAuthMode(mode) {
  state.authMode = mode;
  const reg = mode === 'register';
  $('authTitle').textContent = reg ? 'Create your account' : 'Sign in';
  $('authSubmit').textContent = reg ? 'Create account' : 'Sign in';
  $('nameField').hidden = !reg;
  $('pwHint').hidden = !reg;
  $('authPassword').autocomplete = reg ? 'new-password' : 'current-password';
  $('tabLogin').setAttribute('aria-selected', String(!reg));
  $('tabRegister').setAttribute('aria-selected', String(reg));
  $('authError').hidden = true;
}
function openAuth(mode) {
  setAuthMode(mode || 'login');
  $('authDialog').showModal();
  $('authEmail').focus();
}
$('tabLogin').addEventListener('click', () => setAuthMode('login'));
$('tabRegister').addEventListener('click', () => setAuthMode('register'));

$('authForm').addEventListener('submit', async e => {
  e.preventDefault();
  const btn = $('authSubmit');
  btn.disabled = true;
  try {
    const body = { email: $('authEmail').value, password: $('authPassword').value };
    if (state.authMode === 'register') body.name = $('authName').value;
    const auth = await API.post(state.authMode === 'register' ? '/register' : '/login', body);
    API.save(auth);
    $('authDialog').close();
    $('authForm').reset();
    renderNav();
    toast('Signed in as ' + auth.user.name);
    if (state.pending) { const id = state.pending; state.pending = null; openBooking(id); }
    else showView();
  } catch (err) {
    $('authError').textContent = err.message;
    $('authError').hidden = false;
  } finally { btn.disabled = false; }
});

/* ---------- room search ---------- */
function initDates() {
  const today = new Date();
  $('checkIn').min = isoDate(today);
  $('checkIn').value = isoDate(addDays(today, 1));
  $('checkOut').value = isoDate(addDays(today, 3));
}
$('checkIn').addEventListener('change', () => {
  const ci = parseDay($('checkIn').value);
  if (!$('checkOut').value || parseDay($('checkOut').value) <= ci) $('checkOut').value = isoDate(addDays(ci, 1));
  $('checkOut').min = isoDate(addDays(ci, 1));
});

$('searchForm').addEventListener('submit', async e => {
  e.preventDefault();
  const q = new URLSearchParams({
    checkIn: $('checkIn').value, checkOut: $('checkOut').value,
    guests: $('guests').value || '1', type: $('type').value
  });
  const box = $('viewRooms');
  box.innerHTML = '<div class="notice">Checking availability...</div>';
  try {
    const data = await API.get('/rooms/search?' + q);
    state.search = { checkIn: data.checkIn, checkOut: data.checkOut, guests: Number($('guests').value || 1) };
    renderRooms(data);
  } catch (err) {
    box.innerHTML = '<div class="notice"><p class="error">' + esc(err.message) + '</p></div>';
  }
});

function renderRooms(data) {
  const box = $('viewRooms');
  if (!data.rooms.length) {
    box.innerHTML = '<div class="notice">No rooms are free for these dates. Try different dates or another room type.</div>';
    return;
  }
  const nights = data.rooms[0].quote.nights;
  let html = '<div class="results-head"><h2>' + data.rooms.length + ' rooms free</h2><span class="muted">' +
    fmtDate(data.checkIn) + ' to ' + fmtDate(data.checkOut) + ', ' + nights + (nights === 1 ? ' night' : ' nights') + '</span></div>';
  for (const r of data.rooms) {
    const q = r.quote;
    const tags = [...new Set(q.nightly.flatMap(n => n.tags))].slice(0, 4);
    const chips = tags.map(t => '<span class="chip ' + (t.includes('+') ? 'up' : 'down') + '">' + esc(t) + '</span>').join('') +
      q.discounts.map(d => '<span class="chip down">' + esc(d.label) + ' -' + d.percent + '%</span>').join('');
    html += '<article class="room">' +
      '<div class="plate" aria-hidden="true">' + esc(r.number) + '</div>' +
      '<div><h3>Room ' + esc(r.number) + ', ' + esc(r.type) + '</h3>' +
      '<p class="amen">Sleeps ' + r.capacity + '. ' + esc(r.amenities.join(', ')) + '.</p>' +
      '<div class="chips">' + chips + '</div></div>' +
      '<div class="price"><strong>' + money(q.avgRate) + '</strong><span class="muted">average per night</span>' +
      '<span class="muted">' + money(q.total) + ' total with ' + q.taxRate + '% GST</span>' +
      '<button class="btn" type="button" data-room="' + r.id + '">Book room ' + esc(r.number) + '</button></div></article>';
  }
  box.innerHTML = html;
}

/* ---------- booking dialog ---------- */
async function openBooking(roomId) {
  if (!API.user) { state.pending = roomId; openAuth('login'); return; }
  const s = state.search;
  const body = $('bookBody');
  body.innerHTML = '<p>Loading price...</p>';
  $('bookDialog').showModal();
  try {
    const data = await API.get('/rooms/' + roomId + '/quote?checkIn=' + s.checkIn + '&checkOut=' + s.checkOut);
    renderBooking(data.room, data.quote);
  } catch (err) {
    body.innerHTML = '<p class="error">' + esc(err.message) + '</p><button class="btn ghost" data-close type="button">Close</button>';
  }
}

function renderBooking(room, q) {
  const s = state.search;
  const rows = q.nightly.map(n => '<tr><td>' + esc(fmtDay(n.date)) + '</td><td>' +
    (n.tags.length ? n.tags.map(esc).join(', ') : 'Standard rate') + '</td><td class="num">' + money(n.rate) + '</td></tr>').join('');
  const disc = q.discounts.map(d => '<tr><td colspan="2">' + esc(d.label) + ' (-' + d.percent + '%)</td><td class="num">-' + money(d.amount) + '</td></tr>').join('');
  $('bookBody').innerHTML =
    '<div class="dlg-head"><div><h2 id="bookTitle">Room ' + esc(room.number) + ', ' + esc(room.type) + '</h2>' +
    '<p class="muted" style="margin:4px 0 0">' + esc(fmtDate(s.checkIn)) + ' to ' + esc(fmtDate(s.checkOut)) + '</p></div>' +
    '<button class="x" type="button" data-close aria-label="Close">&times;</button></div>' +
    '<div class="scroll"><table><thead><tr><th>Night</th><th>How the rate is set</th><th class="num">Rate</th></tr></thead><tbody>' + rows + disc +
    '<tr><td colspan="2">GST (' + q.taxRate + '%)</td><td class="num">' + money(q.tax) + '</td></tr></tbody>' +
    '<tfoot><tr><td colspan="2">Total</td><td class="num">' + money(q.total) + '</td></tr></tfoot></table></div>' +
    '<form id="payForm" class="stack" style="margin-top:18px" novalidate>' +
    '<div class="field"><label for="bkGuests">Guests (up to ' + room.capacity + ')</label><input type="number" id="bkGuests" min="1" max="' + room.capacity + '" value="' + Math.min(s.guests, room.capacity) + '"></div>' +
    '<div class="field"><span class="lbl" id="payLbl">Payment method</span><div class="pay-methods" role="radiogroup" aria-labelledby="payLbl">' +
    '<label><input type="radio" name="method" value="CARD" checked> Card</label>' +
    '<label><input type="radio" name="method" value="UPI"> UPI</label>' +
    '<label><input type="radio" name="method" value="PAY_AT_HOTEL"> Pay at hotel</label></div></div>' +
    '<div id="payCard" class="stack">' +
    '<div class="field"><label for="cardHolder">Name on card</label><input type="text" id="cardHolder" autocomplete="cc-name"></div>' +
    '<div class="field"><label for="cardNumber">Card number</label><input type="text" id="cardNumber" inputmode="numeric" autocomplete="cc-number" placeholder="4242 4242 4242 4242"></div>' +
    '<div class="row2"><div class="field"><label for="cardExp">Expiry (MM/YY)</label><input type="text" id="cardExp" inputmode="numeric" autocomplete="cc-exp" placeholder="12/30" maxlength="5"></div>' +
    '<div class="field"><label for="cardCvv">Security code</label><input type="password" id="cardCvv" inputmode="numeric" autocomplete="cc-csc" maxlength="4"></div></div>' +
    '<p class="hint">Demo mode: no real payment is taken. Use 4242 4242 4242 4242, or a number ending 0002 to see a declined card.</p></div>' +
    '<div id="payUpi" class="field" hidden><label for="upiId">UPI ID</label><input type="text" id="upiId" placeholder="name@bank"></div>' +
    '<p id="payHotel" class="hint" hidden>Your room is held now. You pay when you check out.</p>' +
    '<p class="error" id="bookError" role="alert" hidden></p>' +
    '<button class="btn brass" type="submit" id="payBtn">Confirm and pay ' + money(q.total) + '</button></form>';

  const sync = () => {
    const m = document.querySelector('input[name=method]:checked').value;
    $('payCard').hidden = m !== 'CARD';
    $('payUpi').hidden = m !== 'UPI';
    $('payHotel').hidden = m !== 'PAY_AT_HOTEL';
    $('payBtn').textContent = m === 'PAY_AT_HOTEL' ? 'Confirm booking' : 'Confirm and pay ' + money(q.total);
  };
  document.querySelectorAll('input[name=method]').forEach(r => r.addEventListener('change', sync));
  $('cardNumber').addEventListener('input', e => { e.target.value = e.target.value.replace(/\D/g, '').slice(0, 19).replace(/(.{4})/g, '$1 ').trim(); });
  $('cardExp').addEventListener('input', e => {
    let v = e.target.value.replace(/\D/g, '').slice(0, 4);
    if (v.length > 2) v = v.slice(0, 2) + '/' + v.slice(2);
    e.target.value = v;
  });
  $('payForm').addEventListener('submit', e => submitBooking(e, room.id));
}

async function submitBooking(e, roomId) {
  e.preventDefault();
  const s = state.search;
  const method = document.querySelector('input[name=method]:checked').value;
  const payment = { method };
  if (method === 'CARD') Object.assign(payment, { holder: $('cardHolder').value, cardNumber: $('cardNumber').value, expiry: $('cardExp').value, cvv: $('cardCvv').value });
  if (method === 'UPI') payment.upiId = $('upiId').value;
  const btn = $('payBtn');
  btn.disabled = true;
  $('bookError').hidden = true;
  try {
    const res = await API.post('/bookings', { roomId, guests: Number($('bkGuests').value), checkIn: s.checkIn, checkOut: s.checkOut, payment });
    const b = res.booking;
    $('bookBody').innerHTML = '<div class="done"><h2>You\'re booked</h2><div class="ref">' + esc(b.reference) + '</div>' +
      '<p>Room ' + esc(b.roomNumber) + ', ' + esc(fmtDate(b.checkIn)) + ' to ' + esc(fmtDate(b.checkOut)) + '</p>' +
      '<p><strong>' + money(b.total) + '</strong> ' + (b.paymentStatus === 'PAID' ? 'paid' : 'to pay at the hotel') + '</p>' +
      '<p><a class="btn" href="#bookings" data-close>View my bookings</a></p></div>';
    document.querySelector('#viewRooms').innerHTML = '<div class="notice">Booking confirmed. Search again to book another room.</div>';
  } catch (err) {
    $('bookError').textContent = err.message;
    $('bookError').hidden = false;
    btn.disabled = false;
  }
}

/* ---------- my bookings ---------- */
async function loadBookings() {
  const box = $('viewBookings');
  box.innerHTML = '<div class="notice">Loading your bookings...</div>';
  try {
    const { bookings } = await API.get('/bookings');
    if (!bookings.length) { box.innerHTML = '<div class="notice">You have no bookings yet. Find a room to get started.</div>'; return; }
    box.innerHTML = '<div class="results-head"><h2>My bookings</h2></div>' + bookings.map(b =>
      '<article class="booking"><div><h3>Room ' + esc(b.roomNumber) + ', ' + esc(b.roomType) + '</h3>' +
      '<p class="muted" style="margin:2px 0 8px">' + esc(fmtDate(b.checkIn)) + ' to ' + esc(fmtDate(b.checkOut)) + ', ' + b.nights + (b.nights === 1 ? ' night' : ' nights') + ', ' + b.guests + (b.guests === 1 ? ' guest' : ' guests') + '</p>' +
      '<span class="badge ' + esc(b.status) + '">' + esc(label(b.status)) + '</span> ' +
      '<span class="badge ' + esc(b.paymentStatus) + '">' + esc(label(b.paymentStatus)) + '</span> ' +
      '<span class="muted">Ref ' + esc(b.reference) + '</span></div>' +
      '<div style="text-align:right"><strong>' + money(b.total) + '</strong>' +
      (b.refundAmount ? '<div class="muted">Refunded ' + money(b.refundAmount) + '</div>' : '') +
      (b.status === 'CONFIRMED' ? '<div style="margin-top:8px"><button class="btn danger small" type="button" data-cancel="' + b.id + '">Cancel booking</button></div>' : '') +
      '</div></article>').join('');
  } catch (err) {
    box.innerHTML = '<div class="notice"><p class="error">' + esc(err.message) + '</p></div>';
  }
}

/* ---------- shared click handling ---------- */
document.addEventListener('click', async e => {
  const t = e.target.closest('[data-room],[data-cancel],[data-close]');
  if (!t) return;
  if (t.dataset.close !== undefined) { t.closest('dialog').close(); return; }
  if (t.dataset.room) { openBooking(Number(t.dataset.room)); return; }
  if (t.dataset.cancel) {
    if (!confirm('Cancel this booking? Refunds: full if check-in is 2 or more days away, half if 1 day away, none if sooner.')) return;
    try {
      const r = await API.post('/bookings/' + t.dataset.cancel + '/cancel');
      toast(r.refund ? 'Booking cancelled. ' + money(r.refund) + ' will be refunded.' : 'Booking cancelled.');
      loadBookings();
    } catch (err) { toast(err.message); }
  }
});
document.querySelectorAll('dialog').forEach(d => d.addEventListener('click', e => { if (e.target === d) d.close(); }));

initDates();
renderNav();
showView();
