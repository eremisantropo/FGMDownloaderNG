async function reportStatus() {
  try {
    const cookies = await browser.cookies.getAll({domain: "x.com"});
    await browser.runtime.sendNativeMessage("fgm_x_session", {
      type: "session-status",
      authenticated: cookies.some(c => c.name === "auth_token" && !!c.value)
    });
  } catch (_) {}
}
browser.cookies.onChanged.addListener(change => {
  if (change.cookie.name === "auth_token" && change.cookie.domain.replace(/^\./, "") === "x.com") reportStatus();
});
setInterval(reportStatus, 3000);
reportStatus();
