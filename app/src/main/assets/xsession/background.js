// Respond only to requests from the embedding Android application.
browser.runtime.onConnect.addListener(port => {
  if (port.name !== "fgm-x-session") return;
  port.onMessage.addListener(async message => {
    if (message.type !== "session-status") return;
    try {
      const cookies = await browser.cookies.getAll({domain: "x.com"});
      port.postMessage({type: "session-status", authenticated: cookies.some(c => c.name === "auth_token")});
    } catch (_) {
      port.postMessage({type: "session-status", authenticated: false});
    }
  });
});
