/**
 * Sippel Plumbing app → Google Sheet.
 *
 * Paste this into the sheet's Extensions › Apps Script, then Deploy › New deployment ›
 * Web app, Execute as: Me, Who has access: Anyone. Put the Web app URL in the app's Settings.
 *
 * Updates come from the app from now on (Settings › Update the sheet script): the app sends the
 * new script, it's kept in this script's properties and run instead of the code below, so there's
 * no pasting or deploying again. Only the phone that first talked to this sheet can send one
 * (its key is kept in Project Settings › Script properties: appKey).
 *
 * The app sends rows as { tab, id, values: { column: value } }. Tabs and columns are made as
 * needed; a row with the same ID is updated instead of added twice. Invoice PDFs are saved to
 * a Drive folder named "Sippel Invoices" and linked in the PDF column.
 */

var SCRIPT_VERSION = 5;

function doGet(e) {
  loadUpdate_();
  return appGet(e);
}

function doPost(e) {
  var body = {};
  try { body = JSON.parse(e.postData.contents); } catch (err) {}
  // Updating never runs the stored code first, so a broken update can always be replaced.
  if (body.action === 'update') return update_(body);
  loadUpdate_();
  return appPost(e);
}

function appGet(e) {
  try {
    if (e && e.parameter && e.parameter.action === 'customers') return oldCustomers(e.parameter.source);
    if (e && e.parameter && e.parameter.action === 'mail') return shippingMail(e.parameter);
    var p = PropertiesService.getScriptProperties();
    return json({ ok: true, sheet: SpreadsheetApp.getActive().getName(), version: SCRIPT_VERSION, updatable: true,
      codeError: p.getProperty('codeError') || '', access: access_() });
  } catch (err) {
    // Errors go back to the app as JSON (Google's own error page says nothing to the app).
    return json({ ok: false, error: String(err), needsAccess: needsAccess_(err) });
  }
}

/** True when Google hasn't let the script use a service yet (it needs one Run in the script editor). */
function needsAccess_(err) {
  return /permission|authori[sz]/i.test(String(err));
}

/** Which Google services the script is allowed to use right now. */
function access_() {
  var out = {};
  try { GmailApp.getAliases(); out.gmail = true; } catch (err) { out.gmail = false; }
  try { DriveApp.getRootFolder(); out.drive = true; } catch (err) { out.drive = false; }
  return out;
}

// ---- Updates from the app ----

/** The phone's key: the first one seen is kept (appKey, or mailKey from before). */
function keyOk_(key) {
  if (!key || String(key).length < 16) return false;
  var p = PropertiesService.getScriptProperties();
  var saved = p.getProperty('appKey') || p.getProperty('mailKey');
  if (!saved) { p.setProperty('appKey', key); return true; }
  return saved === key;
}

/** Keeps the script the app sent (in pieces: a property holds at most 9 KB). */
function update_(b) {
  if (!keyOk_(b.key)) return json({ ok: false, error: 'Wrong key: this sheet takes updates from another phone. Delete appKey in the script\'s Project Settings › Script properties to reset.' });
  var code = String(b.code || '');
  var version = parseInt(b.version, 10) || 0;
  if (!code || !version) return json({ ok: false, error: 'No script in the update' });
  try { new Function(code); } catch (err) { return json({ ok: false, error: 'The new script has a mistake: ' + err }); }
  var p = PropertiesService.getScriptProperties();
  var old = parseInt(p.getProperty('codeParts') || '0', 10);
  for (var i = 0; i < old; i++) p.deleteProperty('code.' + i);
  var parts = [];
  for (var j = 0; j < code.length; j += 8000) parts.push(code.substring(j, j + 8000));
  parts.forEach(function (c, k) { p.setProperty('code.' + k, c); });
  p.setProperty('codeParts', String(parts.length));
  p.setProperty('codeVersion', String(version));
  p.deleteProperty('codeError');
  return json({ ok: true, version: version });
}

/** Runs the script the app sent, if it's newer than the code here. */
function loadUpdate_() {
  if (globalThis.__appLoaded) return;
  globalThis.__appLoaded = true;
  var p = PropertiesService.getScriptProperties();
  var v = parseInt(p.getProperty('codeVersion') || '0', 10);
  if (v <= SCRIPT_VERSION) return;
  var n = parseInt(p.getProperty('codeParts') || '0', 10);
  var code = '';
  for (var i = 0; i < n; i++) code += p.getProperty('code.' + i) || '';
  try {
    (0, eval)(code);
  } catch (err) {
    p.setProperty('codeError', String(err));
  }
}

/**
 * Run this once in the script editor (pick allowAccess at the top, then ▷ Run) so Google asks you to allow
 * everything the app uses: the sheet, Drive (photos, PDFs), Gmail (delivery emails) and the rest. An update from
 * the app can't ask for new permissions, so they're all named here. Safe to run any time.
 */
function allowAccess() {
  SpreadsheetApp.getActive().getName();
  DriveApp.getRootFolder().getName();
  GmailApp.getAliases();
  UrlFetchApp.getRequest('https://www.google.com');
  PropertiesService.getScriptProperties().getKeys();
  LockService.getScriptLock();
  CacheService.getScriptCache();
  Logger.log('All set: the app can use the sheet, Drive and Gmail.');
  return 'All set';
}

/**
 * Customer rows from every tab of the old tracker (its link in "source"), or from this sheet's
 * other tabs if no link. Each tab's header row is found by itself (first row with a name-like
 * heading in the first 10), so 2023, 2024… tabs can have different layouts.
 */
function oldCustomers(source) {
  var ss;
  try {
    ss = source ? SpreadsheetApp.openByUrl(source) : SpreadsheetApp.getActive();
  } catch (err) {
    return json({ ok: false, error: 'Could not open the old tracker: ' + err });
  }
  var skip = ['Invoices', 'Trips', 'Gas', 'Receipts', 'Gas & Receipts', 'Car repairs', 'Expenses'];
  var rows = [];
  var tabs = [];
  ss.getSheets().forEach(function (sh) {
    if (!source && skip.indexOf(sh.getName()) >= 0) return;
    var values = sh.getDataRange().getDisplayValues();
    var headRow = -1;
    for (var i = 0; i < Math.min(values.length, 10) && headRow < 0; i++) {
      if (values[i].some(function (c) { return /name|customer|client/i.test(c); })) headRow = i;
    }
    if (headRow < 0) return;
    var head = values[headRow];
    var n = 0;
    values.slice(headRow + 1).forEach(function (r) {
      var o = {};
      var any = false;
      head.forEach(function (h, k) { if (h && r[k] !== '') { o[h] = r[k]; any = true; } });
      if (any) { o['_tab'] = sh.getName(); rows.push(o); n++; }
    });
    tabs.push(sh.getName() + ' (' + n + ')');
  });
  return json({ ok: true, rows: rows, tabs: tabs });
}

function appPost(e) {
  var lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try {
    var body = JSON.parse(e.postData.contents);
    var links = {};
    (body.rows || []).forEach(function (r) {
      var values = r.values || {};
      if (r.pdf) {
        var link = savePdf(r.pdfName || (r.id + '.pdf'), r.pdf, r.oldLink);
        values['PDF'] = link;
        links[r.id] = link;
      }
      if (r.image) {
        var photo = saveFile('Sippel Receipts', r.imageName || (r.id + '.jpg'), r.image, 'image/jpeg');
        values['Photo'] = photo;
        links[r.id] = photo;
      } else if (r.renameLink && r.imageName) {
        // Already in Drive: give it the name the sheet's row uses.
        var fid = String(r.renameLink).match(/[-\w]{25,}/);
        if (fid) { try { var f = DriveApp.getFileById(fid[0]); if (f.getName() !== r.imageName) f.setName(r.imageName); } catch (err) {} }
      }
      upsert(tab(r.tab), r.id, values);
    });
    // Job photos: Google Drive › Sippel Job Photos › address › "#number name".
    (body.photos || []).forEach(function (ph) {
      links[ph.id] = savePhoto(ph.path || [ph.folder || 'Other'], ph.name || (ph.id + '.jpg'), ph.image, ph.link);
    });
    (body['delete'] || []).forEach(function (d) {
      var sh = SpreadsheetApp.getActive().getSheetByName(d.tab);
      if (!sh) return;
      var row = findRow(sh, d.id);
      if (row > 0) sh.deleteRow(row);
    });
    return json({ ok: true, links: links });
  } catch (err) {
    return json({ ok: false, error: String(err), needsAccess: needsAccess_(err) });
  } finally {
    lock.releaseLock();
  }
}

function tab(name) {
  var ss = SpreadsheetApp.getActive();
  var sh = ss.getSheetByName(name);
  if (!sh) {
    // Use the blank first tab for the first one made.
    var first = ss.getSheets()[0];
    if (ss.getSheets().length === 1 && first.getLastRow() === 0 && /^(Sheet1|Sheet 1)$/.test(first.getName())) {
      sh = first.setName(name);
    } else {
      sh = ss.insertSheet(name);
    }
    sh.getRange(1, 1).setValue('ID');
    sh.setFrozenRows(1);
    sh.getRange(1, 1, 1, sh.getMaxColumns()).setFontWeight('bold');
  }
  return sh;
}

function headers(sh) {
  var n = Math.max(sh.getLastColumn(), 1);
  return sh.getRange(1, 1, 1, n).getValues()[0].map(String);
}

function findRow(sh, id) {
  var h = headers(sh);
  var col = h.indexOf('ID') + 1;
  var last = sh.getLastRow();
  if (col < 1 || last < 2) return -1;
  var ids = sh.getRange(2, col, last - 1, 1).getValues();
  for (var i = 0; i < ids.length; i++) if (String(ids[i][0]) === String(id)) return i + 2;
  return -1;
}

function upsert(sh, id, values) {
  var h = headers(sh);
  // The ID column stays last, out of the way: new columns go in front of it.
  Object.keys(values).forEach(function (k) {
    if (h.indexOf(k) < 0) {
      var idCol = h.indexOf('ID') + 1;
      sh.insertColumnBefore(idCol);
      sh.getRange(1, idCol).setValue(k).setFontWeight('bold');
      h = headers(sh);
    }
  });
  var row = findRow(sh, id);
  if (row < 0) row = sh.getLastRow() + 1;
  var out = h.map(function (k) {
    if (k === 'ID') return id;
    return values.hasOwnProperty(k) ? values[k] : sh.getRange(row, h.indexOf(k) + 1).getValue();
  });
  sh.getRange(row, 1, 1, out.length).setValues([out]);
  // Newest first is easier to read: keep rows sorted by Date, newest at the top.
  var dateCol = h.indexOf('Date') + 1;
  if (dateCol > 0 && sh.getLastRow() > 2) {
    sh.getRange(2, 1, sh.getLastRow() - 1, h.length).sort({ column: dateCol, ascending: false });
  }
}

function savePdf(name, base64, oldLink) {
  var it = DriveApp.getFoldersByName('Sippel Invoices');
  var folder = it.hasNext() ? it.next() : DriveApp.createFolder('Sippel Invoices');
  if (oldLink) {
    var m = String(oldLink).match(/[-\w]{25,}/);
    if (m) { try { DriveApp.getFileById(m[0]).setTrashed(true); } catch (e) {} }
  }
  var blob = Utilities.newBlob(Utilities.base64Decode(base64), 'application/pdf', name);
  return folder.createFile(blob).getUrl();
}

/** Receipt photos (and anything else) go to a Drive folder of their own. */
function saveFile(folderName, name, base64, type) {
  var it = DriveApp.getFoldersByName(folderName);
  var folder = it.hasNext() ? it.next() : DriveApp.createFolder(folderName);
  return folder.createFile(Utilities.newBlob(Utilities.base64Decode(base64), type, name)).getUrl();
}

/**
 * Shipping and delivery emails from the last few days, for the app's "parts on order".
 * Only emails that look like order/shipping news are read, and only by the phone that set
 * the key first (the app sends its own random key; the first one seen is kept).
 */
function shippingMail(p) {
  if (!keyOk_(p.key)) return json({ ok: false, error: 'This sheet already reads mail for another phone. Delete appKey (or mailKey) in the script\'s Project Settings › Script properties to reset.' });
  var days = Math.min(Math.max(parseInt(p.days, 10) || 14, 1), 30);
  var q = 'newer_than:' + days + 'd -in:chats -in:spam -in:trash ' +
    '{subject:shipped subject:shipping subject:delivered subject:delivery subject:"out for delivery" ' +
    'subject:delayed subject:delay subject:"on its way" subject:"on the way" subject:arriving subject:shipment ' +
    'subject:tracking subject:"order update" subject:"has shipped"}';
  var out = [];
  GmailApp.search(q, 0, 40).forEach(function (t) {
    t.getMessages().forEach(function (m) {
      if (out.length >= 60) return;
      if (m.getDate().getTime() < Date.now() - days * 86400000) return;
      out.push({
        id: m.getId(),
        date: Utilities.formatDate(m.getDate(), Session.getScriptTimeZone(), 'yyyy-MM-dd HH:mm'),
        from: m.getFrom(),
        subject: m.getSubject(),
        body: m.getPlainBody().replace(/\s+/g, ' ').substring(0, 2500)
      });
    });
  });
  return json({ ok: true, mail: out });
}

/** Saves a job photo in Sippel Job Photos › each folder of path (address, then job); or moves one already in Drive (link). */
function savePhoto(path, name, base64, link) {
  var it = DriveApp.getFoldersByName('Sippel Job Photos');
  var folder = it.hasNext() ? it.next() : DriveApp.createFolder('Sippel Job Photos');
  [].concat(path).forEach(function (sub) {
    sub = String(sub || 'Other');
    var s = folder.getFoldersByName(sub);
    folder = s.hasNext() ? s.next() : folder.createFolder(sub);
  });
  if (link && !base64) {
    var id = String(link).match(/[-\w]{25,}/);
    var f = DriveApp.getFileById(id[0]);
    var from = f.getParents();
    f.moveTo(folder);
    // The old job folder goes if that was its last photo.
    while (from.hasNext()) {
      var old = from.next();
      if (old.getId() !== folder.getId() && !old.getFiles().hasNext() && !old.getFolders().hasNext()) old.setTrashed(true);
    }
    return f.getUrl();
  }
  return folder.createFile(Utilities.newBlob(Utilities.base64Decode(base64), 'image/jpeg', name)).getUrl();
}

function json(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}
