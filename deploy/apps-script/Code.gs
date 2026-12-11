/**
 * OpenTV - install statistics (Google Apps Script web app + Google Sheet).
 *
 * The app sends one small anonymous record per phone per day (random id, phone model, Android version,
 * app version, first-install time). This script keeps one row per phone in a Sheet and, when asked with the
 * ADMIN_KEY, returns the list to the app's hidden admin screen.
 *
 * Setup: see README, "Install statistics". In short: Google Sheet -> Extensions -> Apps Script -> paste this
 * file -> change ADMIN_KEY -> Deploy -> New deployment -> Web app (Execute as: Me, Who has access: Anyone)
 * -> copy the /exec address into stats-url.txt.
 */

// Choose a long secret of your own (20+ random characters). Anyone who knows it can read the list, so it
// lives ONLY here and in your head - it is never put into the app. Re-deploy after changing it.
var ADMIN_KEY = 'CHANGE-ME';

var SHEET_NAME = 'devices';
// Use the explicit Sheet ID because this standalone web app is not reliably bound to the Sheet at runtime.
var SHEET_ID = '1gtIMLNpAuBmltOMTCXOmPYIUgl3yLpAfD7FKb_bKqek';
var HEADERS = ['id', 'model', 'android', 'appVersion', 'installedAt', 'firstSeen', 'lastSeen'];
// Stop adding new phones beyond this (protects the Sheet if somebody floods the address).
var MAX_DEVICES = 50000;

/** Both the phone's daily report and the admin's list request arrive here as a POST with a JSON body. */
function doPost(e) {
  var data;
  try {
    data = JSON.parse(e.postData.contents);
  } catch (err) {
    return json_({ ok: false, error: 'bad-request' });
  }
  if (data.action === 'list') return list_(data.key);
  if (data.action === 'register') return register_(data);
  return json_({ ok: false, error: 'bad-request' });
}

/** Opening the address in a browser only shows that the service is alive; it never reveals any data. */
function doGet() {
  return json_({ ok: true, service: 'OpenTV statistics' });
}

function register_(d) {
  var id = String(d.id || '');
  if (!/^[0-9a-fA-F-]{32,40}$/.test(id)) return json_({ ok: false, error: 'bad-id' });

  var lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    var sheet = sheet_();
    var now = new Date().toISOString();
    var row = findRow_(sheet, id);
    var record = [
      id,
      clip_(d.model, 60),
      clip_(d.android, 20),
      clip_(d.appVersion, 30),
      isoOrEmpty_(d.installedAt),
      now,
      now
    ];
    if (row > 0) {
      // Known phone: keep when it first appeared, refresh the rest.
      var old = sheet.getRange(row, 1, 1, HEADERS.length).getValues()[0];
      record[5] = text_(old[5]) || now;
      sheet.getRange(row, 1, 1, HEADERS.length).setValues([record]);
    } else {
      if (sheet.getLastRow() - 1 >= MAX_DEVICES) return json_({ ok: false, error: 'full' });
      sheet.appendRow(record);
    }
  } finally {
    lock.releaseLock();
  }
  return json_({ ok: true });
}

function list_(key) {
  if (ADMIN_KEY === 'CHANGE-ME') return json_({ ok: false, error: 'key-not-set' });
  if (!sameText_(String(key || ''), ADMIN_KEY)) return json_({ ok: false, error: 'forbidden' });

  var sheet = sheet_();
  var last = sheet.getLastRow();
  var rows = last > 1 ? sheet.getRange(2, 1, last - 1, HEADERS.length).getValues() : [];
  var weekAgo = Date.now() - 7 * 24 * 3600 * 1000;
  var active = 0;
  var devices = rows.map(function (r) {
    var seen = text_(r[6]);
    if (seen && new Date(seen).getTime() >= weekAgo) active++;
    return {
      model: String(r[1]),
      android: String(r[2]),
      appVersion: String(r[3]),
      installedAt: text_(r[4]),
      lastSeen: seen
    };
  });
  // Newest installs first (ISO-8601 text sorts correctly).
  devices.sort(function (a, b) { return a.installedAt < b.installedAt ? 1 : a.installedAt > b.installedAt ? -1 : 0; });
  return json_({ ok: true, count: devices.length, active7d: active, devices: devices });
}

// ---- helpers ---------------------------------------------------------------------------------

function sheet_() {
  var book = SpreadsheetApp.openById(SHEET_ID);
  var sheet = book.getSheetByName(SHEET_NAME);
  if (!sheet) {
    sheet = book.insertSheet(SHEET_NAME);
    sheet.appendRow(HEADERS);
    sheet.setFrozenRows(1);
    // Keep the time columns as plain text so Sheets does not turn them into dates.
    sheet.getRange(2, 5, sheet.getMaxRows() - 1, 3).setNumberFormat('@');
  }
  return sheet;
}

function findRow_(sheet, id) {
  var last = sheet.getLastRow();
  if (last < 2) return -1;
  var ids = sheet.getRange(2, 1, last - 1, 1).getValues();
  for (var i = 0; i < ids.length; i++) {
    if (ids[i][0] === id) return i + 2;
  }
  return -1;
}

function clip_(value, max) {
  return String(value === undefined || value === null ? '' : value).replace(/[\r\n\t]+/g, ' ').substring(0, max);
}

function isoOrEmpty_(value) {
  var t = new Date(String(value || '')).getTime();
  return isNaN(t) ? '' : new Date(t).toISOString();
}

/** A cell as text: Sheets may hand back a Date even for text-looking cells. */
function text_(cell) {
  if (cell instanceof Date) return cell.toISOString();
  return cell === undefined || cell === null ? '' : String(cell);
}

/** Compare without stopping at the first difference. */
function sameText_(a, b) {
  if (a.length !== b.length) return false;
  var diff = 0;
  for (var i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function json_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
