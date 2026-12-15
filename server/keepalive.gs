/**
 * Keep-alive pinger for the OpenTV recorder on Render's free plan.
 *
 * Render spins a free web service down after 15 minutes without inbound
 * traffic. This script calls GET /ping every 5 minutes so it stays awake.
 *
 * IMPORTANT: put this file in its OWN Google Apps Script project
 * (script.google.com > New project). Do not paste it into another project:
 * installTrigger() only touches triggers of keepAlive, but a separate project
 * keeps this pinger independent from anything else you run.
 *
 * Setup: 1) set SERVER_URL below (no trailing slash)
 *        2) run installTrigger() once and accept the permission prompt
 *        3) optionally run keepAlive() once and check View > Logs
 */
const SERVER_URL = 'https://YOUR-SERVICE.onrender.com';

function keepAlive() {
  try {
    const response = UrlFetchApp.fetch(SERVER_URL + '/ping', { muteHttpExceptions: true });
    console.log('ping -> HTTP ' + response.getResponseCode());
  } catch (err) {
    console.error('ping failed: ' + err);
  }
}

function installTrigger() {
  // Remove only existing keepAlive triggers so running this twice never duplicates them.
  ScriptApp.getProjectTriggers().forEach(function (trigger) {
    if (trigger.getHandlerFunction() === 'keepAlive') {
      ScriptApp.deleteTrigger(trigger);
    }
  });
  ScriptApp.newTrigger('keepAlive').timeBased().everyMinutes(5).create();
}
