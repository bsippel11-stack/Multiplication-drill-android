#pragma once
// The phone page shown by the setup hotspot. Big text, one choice per screen.
// Network names are inserted with textContent (never innerHTML) so an odd
// Wi-Fi name can't break the page.

static const char SETUP_PAGE[] PROGMEM = R"HTML(<!DOCTYPE html>
<html lang="en"><head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Walkie-talkie setup</title>
<style>
 body{font-family:system-ui,sans-serif;margin:0;padding:20px;background:#f4f4f2;color:#222;font-size:19px}
 h1{font-size:26px;margin:4px 0 6px}
 p{margin:6px 0 16px;color:#555}
 .net{display:flex;justify-content:space-between;align-items:center;width:100%;box-sizing:border-box;
      padding:18px 16px;margin:0 0 10px;font-size:20px;border:1px solid #ddd;border-radius:12px;background:#fff;text-align:left}
 .bars{color:#2a7a52;font-size:16px;letter-spacing:-2px}
 input{width:100%;box-sizing:border-box;font-size:20px;padding:14px;border:1px solid #bbb;border-radius:10px;margin:6px 0 12px}
 button.main{width:100%;padding:18px;font-size:21px;border:0;border-radius:12px;background:#2a7a52;color:#fff;margin-top:6px}
 button.link{display:block;background:none;border:0;color:#2a6db0;font-size:18px;padding:12px 0}
 label{font-size:17px;color:#444}
 .hide{display:none}
 .big{font-size:60px;text-align:center;margin:20px 0 0}
 .center{text-align:center}
</style></head><body>

<div id="pick">
 <h1>Pick your Wi-Fi</h1>
 <p>Tap the Wi-Fi network for this house.</p>
 <div id="list"><p>Looking for networks…</p></div>
 <button class="link" onclick="other()">My network isn't listed</button>
 <button class="link" onclick="load(true)">Look again</button>
</div>

<div id="pw" class="hide">
 <h1 id="pwTitle"></h1>
 <div id="nameBox" class="hide">
  <label for="ssid">Network name</label>
  <input id="ssid" autocapitalize="none" autocorrect="off">
 </div>
 <label for="pass">Wi-Fi password</label>
 <input id="pass" type="password" autocapitalize="none" autocorrect="off">
 <label><input type="checkbox" style="width:auto" onchange="pass.type=this.checked?'text':'password'"> Show password</label>
 <button class="main" onclick="connect()">Connect</button>
 <button class="link" onclick="show('pick')">Back</button>
</div>

<div id="wait" class="hide center">
 <div class="big">⏳</div><h1>Connecting…</h1><p>This takes up to 20 seconds.</p>
</div>

<div id="ok" class="hide center">
 <div class="big">✅</div><h1>All set!</h1>
 <p>The walkie-talkie is connected. Its button light flashed 3 times.<br>You can close this page.</p>
</div>

<div id="lost" class="hide center">
 <div class="big">📶</div><h1>Lost contact with the walkie-talkie</h1>
 <p>Look at its button light: <b>3 quick flashes</b> means it worked.<br>
 Still blinking slowly? Scan the code again and retry.</p>
</div>

<div id="bad" class="hide center">
 <div class="big">❌</div><h1>That didn't work</h1>
 <p>The password may be wrong. Please try again.</p>
 <button class="main" onclick="show('pw')">Try again</button>
</div>

<script>
var chosen='';
function $(i){return document.getElementById(i)}
function show(id){['pick','pw','wait','ok','bad','lost'].forEach(function(s){$(s).classList.toggle('hide',s!=id)})}
function bars(r){return r>-60?'▂▄▆█':r>-70?'▂▄▆':r>-80?'▂▄':'▂'}
function choose(name,open){
  chosen=name; $('pwTitle').textContent=name; $('nameBox').classList.add('hide');
  $('pass').value=''; if(open){connect();return} show('pw'); setTimeout(function(){$('pass').focus()},50);
}
function other(){chosen=''; $('pwTitle').textContent='Other network'; $('nameBox').classList.remove('hide'); show('pw')}
function load(rescan){
  fetch('/networks'+(rescan?'?rescan=1':'')).then(function(r){return r.json()}).then(function(d){
    var l=$('list'); l.innerHTML='';
    if(d.scanning&&!d.networks.length){l.innerHTML='<p>Looking for networks…</p>'; setTimeout(load,1500); return}
    if(!d.networks.length){l.innerHTML='<p>No networks found. Tap “Look again”.</p>'; return}
    d.networks.forEach(function(n){
      var b=document.createElement('button'); b.className='net';
      var s=document.createElement('span'); s.textContent=n.ssid+(n.open?'':' 🔒');
      var q=document.createElement('span'); q.className='bars'; q.textContent=bars(n.rssi);
      b.appendChild(s); b.appendChild(q); b.onclick=function(){choose(n.ssid,n.open)}; l.appendChild(b);
    });
    if(d.scanning) setTimeout(load,1500);
  }).catch(function(){setTimeout(load,2000)});
}
function connect(){
  var name=chosen||$('ssid').value.trim(); if(!name) return;
  var body='ssid='+encodeURIComponent(name)+'&pass='+encodeURIComponent($('pass').value);
  show('wait');
  fetch('/connect',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:body})
    .then(function(){poll(0)}).catch(function(){poll(0)});
}
function poll(n){
  // The phone may lose the hotspot for a moment while the unit switches
  // channel to join the router, so failed requests are simply retried.
  fetch('/status').then(function(r){return r.json()}).then(function(d){
    if(d.state=='connected') show('ok');
    else if(d.state=='failed') show('bad');
    else if(n<40) setTimeout(function(){poll(n+1)},1000);
    else show('bad');
  }).catch(function(){ if(n<40) setTimeout(function(){poll(n+1)},1000); else show('lost') });
}
load(false);
</script>
</body></html>)HTML";
