// An explicit offer, not a player source. Leave cookies, site scripts and requests alone.
(() => {
    const docUrl = location.href;
    const find = () => {
        const offers = new Set();
        for (const link of document.head.querySelectorAll("link[rel~='enclosure'][href][type]")) {
            if (!["video/mp4", "video/webm"].includes(link.type.toLowerCase().trim())) continue;
            try {
                const url = new URL(link.getAttribute("href"), docUrl);
                if (url.protocol === "https:" && url.origin === location.origin && !url.username &&
                    !url.password && !url.hash && /\.(mp4|webm)$/i.test(url.pathname)) offers.add(url.href);
            } catch (_) {}
        }
        if (offers.size !== 1 || docUrl !== location.href) return;
        return Array.from(offers)[0];
    };
    const offer = find();
    browser.runtime.sendNativeMessage("fgmFileOffer", { offer: offer || "" }).catch(() => {});
})();
