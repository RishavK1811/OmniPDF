(function () {
  "use strict";

  var API_URL = "https://api.github.com/repos/RishavK1811/OmniPDF/releases/latest";
  var RELEASES_FALLBACK_URL = "https://github.com/RishavK1811/OmniPDF/releases";
  var ALLOWED_DOWNLOAD_PREFIX = "https://github.com/RishavK1811/OmniPDF/releases/download/";
  var REQUEST_TIMEOUT_MS = 8000;

  var logoImg = document.getElementById("app-logo");
  var logoWrap = document.getElementById("logo-wrap");
  if (logoImg && logoWrap) {
    logoImg.addEventListener("error", function () {
      while (logoWrap.firstChild) {
        logoWrap.removeChild(logoWrap.firstChild);
      }
      var svgNS = "http://www.w3.org/2000/svg";
      var svg = document.createElementNS(svgNS, "svg");
      svg.setAttribute("viewBox", "0 0 48 48");
      svg.setAttribute("width", "32");
      svg.setAttribute("height", "32");
      svg.setAttribute("aria-hidden", "true");
      var rect = document.createElementNS(svgNS, "rect");
      rect.setAttribute("x", "8");
      rect.setAttribute("y", "6");
      rect.setAttribute("width", "32");
      rect.setAttribute("height", "36");
      rect.setAttribute("rx", "6");
      rect.setAttribute("fill", "#d92d20");
      var line1 = document.createElementNS(svgNS, "rect");
      line1.setAttribute("x", "15");
      line1.setAttribute("y", "16");
      line1.setAttribute("width", "18");
      line1.setAttribute("height", "3");
      line1.setAttribute("rx", "1.5");
      line1.setAttribute("fill", "#ffffff");
      var line2 = document.createElementNS(svgNS, "rect");
      line2.setAttribute("x", "15");
      line2.setAttribute("y", "24");
      line2.setAttribute("width", "14");
      line2.setAttribute("height", "3");
      line2.setAttribute("rx", "1.5");
      line2.setAttribute("fill", "#ffffff");
      svg.appendChild(rect);
      svg.appendChild(line1);
      svg.appendChild(line2);
      logoWrap.appendChild(svg);
    });
  }

  var loadingCard = document.getElementById("loading-card");
  var resultCard = document.getElementById("result-card");
  var statusBadge = document.getElementById("status-badge");
  var statusTitle = document.getElementById("status-title");
  var versionRow = document.getElementById("version-row");
  var releaseMeta = document.getElementById("release-meta");
  var actionRow = document.getElementById("action-row");
  var apkMeta = document.getElementById("apk-meta");
  var verifyNote = document.getElementById("verify-note");
  var changelogCard = document.getElementById("changelog-card");
  var changelogContent = document.getElementById("changelog-content");
  var changelogCollapsibleCard = document.getElementById("changelog-collapsible-card");
  var changelogCollapsibleContent = document.getElementById("changelog-collapsible-content");
  var errorCard = document.getElementById("error-card");
  var errorTitle = document.getElementById("error-title");
  var errorMessage = document.getElementById("error-message");
  var retryBtn = document.getElementById("retry-btn");

  function clearNode(node) {
    while (node.firstChild) {
      node.removeChild(node.firstChild);
    }
  }

  function sanitizeVersion(raw) {
    if (typeof raw !== "string") {
      return null;
    }
    var trimmed = raw.trim().replace(/^[vV]/, "").trim();
    var match = /^(\d+(?:\.\d+)*)/.exec(trimmed);
    return match ? match[1] : null;
  }

  function compareSemVer(a, b) {
    var partsA = a.split(".").map(function (n) { return parseInt(n, 10) || 0; });
    var partsB = b.split(".").map(function (n) { return parseInt(n, 10) || 0; });
    var len = Math.max(partsA.length, partsB.length);
    for (var i = 0; i < len; i++) {
      var numA = i < partsA.length ? partsA[i] : 0;
      var numB = i < partsB.length ? partsB[i] : 0;
      if (numA > numB) return 1;
      if (numA < numB) return -1;
    }
    return 0;
  }

  function isSafeApkUrl(rawUrl) {
    if (typeof rawUrl !== "string") {
      return false;
    }
    if (!rawUrl.startsWith(ALLOWED_DOWNLOAD_PREFIX)) {
      return false;
    }
    if (!rawUrl.toLowerCase().endsWith(".apk")) {
      return false;
    }
    try {
      var parsed = new URL(rawUrl);
      return (
        parsed.protocol === "https:" &&
        parsed.hostname === "github.com" &&
        parsed.href.startsWith(ALLOWED_DOWNLOAD_PREFIX) &&
        parsed.pathname.toLowerCase().endsWith(".apk")
      );
    } catch (_err) {
      return false;
    }
  }

  function formatBytesToMb(bytes) {
    if (typeof bytes !== "number" || !isFinite(bytes) || bytes <= 0) {
      return "";
    }
    return (bytes / (1024 * 1024)).toFixed(1) + " MB";
  }

  function formatDate(isoString) {
    if (typeof isoString !== "string") {
      return "";
    }
    var d = new Date(isoString);
    if (isNaN(d.getTime())) {
      return "";
    }
    return d.toLocaleDateString(undefined, {
      year: "numeric",
      month: "short",
      day: "numeric"
    });
  }

  function appendInlineFormatted(parent, text) {
    var pattern = /(\*\*[^*]+\*\*|`[^`]+`)/g;
    var lastIndex = 0;
    var match;
    while ((match = pattern.exec(text)) !== null) {
      if (match.index > lastIndex) {
        parent.appendChild(document.createTextNode(text.slice(lastIndex, match.index)));
      }
      var token = match[0];
      if (token.startsWith("**") && token.endsWith("**") && token.length > 4) {
        var strong = document.createElement("strong");
        strong.textContent = token.slice(2, -2);
        parent.appendChild(strong);
      } else if (token.startsWith("`") && token.endsWith("`") && token.length > 2) {
        var code = document.createElement("code");
        code.textContent = token.slice(1, -1);
        parent.appendChild(code);
      } else {
        parent.appendChild(document.createTextNode(token));
      }
      lastIndex = pattern.lastIndex;
    }
    if (lastIndex < text.length) {
      parent.appendChild(document.createTextNode(text.slice(lastIndex)));
    }
  }

  function renderMarkdownSafe(target, markdownText) {
    clearNode(target);
    var raw = typeof markdownText === "string" ? markdownText.trim() : "";
    if (!raw) {
      var emptyP = document.createElement("p");
      emptyP.textContent = "No release notes provided for this version.";
      target.appendChild(emptyP);
      return;
    }

    var lines = raw.split(/\r?\n/);
    var currentList = null;

    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line) {
        currentList = null;
        continue;
      }

      var headingMatch = /^#{2,3}\s+(.*)$/.exec(line);
      if (headingMatch) {
        currentList = null;
        var h3 = document.createElement("h3");
        appendInlineFormatted(h3, headingMatch[1].trim());
        target.appendChild(h3);
        continue;
      }

      var bulletMatch = /^[-*]\s+(.*)$/.exec(line);
      if (bulletMatch) {
        if (!currentList) {
          currentList = document.createElement("ul");
          target.appendChild(currentList);
        }
        var li = document.createElement("li");
        appendInlineFormatted(li, bulletMatch[1].trim());
        currentList.appendChild(li);
        continue;
      }

      currentList = null;
      var p = document.createElement("p");
      appendInlineFormatted(p, line);
      target.appendChild(p);
    }
  }

  function makePill(text, isAccent) {
    var span = document.createElement("span");
    span.className = isAccent ? "version-pill accent" : "version-pill";
    span.textContent = text;
    return span;
  }

  function findBestApkAsset(assets) {
    if (!Array.isArray(assets)) {
      return null;
    }
    var apkAssets = assets.filter(function (asset) {
      return (
        asset &&
        typeof asset.name === "string" &&
        asset.name.toLowerCase().endsWith(".apk") &&
        isSafeApkUrl(asset.browser_download_url)
      );
    });
    if (apkAssets.length === 0) {
      return null;
    }
    var preferred = apkAssets.find(function (asset) {
      return asset.name.toLowerCase().indexOf("release") !== -1;
    });
    return preferred || apkAssets[0];
  }

  function hideAll() {
    loadingCard.classList.add("hidden");
    resultCard.classList.add("hidden");
    changelogCard.classList.add("hidden");
    changelogCollapsibleCard.classList.add("hidden");
    errorCard.classList.add("hidden");
    apkMeta.classList.add("hidden");
    verifyNote.classList.add("hidden");
  }

  function showError(title, message) {
    hideAll();
    errorTitle.textContent = title;
    errorMessage.textContent = message;
    errorCard.classList.remove("hidden");
  }

  function renderRelease(release) {
    hideAll();

    var params = new URLSearchParams(window.location.search);
    var installedVersion = sanitizeVersion(params.get("v"));
    var latestVersion = sanitizeVersion(release.tag_name) || sanitizeVersion(release.name);

    if (!latestVersion) {
      showError(
        "Release data incomplete",
        "GitHub returned a release without a valid semantic version tag. You can check the releases page directly."
      );
      return;
    }

    var releaseDate = formatDate(release.published_at);
    var releaseTitle = typeof release.name === "string" && release.name.trim()
      ? release.name.trim()
      : "v" + latestVersion;
    var apkAsset = findBestApkAsset(release.assets);
    var downloadUrl = apkAsset ? apkAsset.browser_download_url : RELEASES_FALLBACK_URL;

    clearNode(versionRow);
    clearNode(actionRow);

    var cmp = installedVersion ? compareSemVer(latestVersion, installedVersion) : null;

    if (installedVersion && cmp > 0) {
      statusBadge.className = "badge badge-update";
      statusBadge.textContent = "Update Available";
      statusTitle.textContent = "A new version of OmniPDF is ready";
      versionRow.appendChild(makePill("Installed v" + installedVersion, false));
      versionRow.appendChild(document.createTextNode("\u2192"));
      versionRow.appendChild(makePill("Latest v" + latestVersion, true));

      var dlBtn = document.createElement("a");
      dlBtn.className = "btn btn-accent";
      dlBtn.href = downloadUrl;
      dlBtn.rel = "noopener noreferrer";
      dlBtn.textContent = apkAsset ? "Download Signed APK" : "View Release on GitHub";
      actionRow.appendChild(dlBtn);

      if (apkAsset) {
        var sizeStr = formatBytesToMb(apkAsset.size);
        apkMeta.textContent = sizeStr ? apkAsset.name + " \u00b7 " + sizeStr : apkAsset.name;
        apkMeta.classList.remove("hidden");
        verifyNote.classList.remove("hidden");
      }

      renderMarkdownSafe(changelogContent, release.body);
      changelogCard.classList.remove("hidden");
    } else if (installedVersion && cmp <= 0) {
      statusBadge.className = "badge badge-ok";
      statusBadge.textContent = "You're up to date!";
      statusTitle.textContent = "OmniPDF v" + installedVersion + " is the latest version";
      versionRow.appendChild(makePill("Installed v" + installedVersion, false));
      versionRow.appendChild(document.createTextNode("\u00b7"));
      versionRow.appendChild(makePill("Latest v" + latestVersion, false));

      var viewBtn = document.createElement("a");
      viewBtn.className = "btn btn-secondary";
      viewBtn.href = RELEASES_FALLBACK_URL;
      viewBtn.rel = "noopener noreferrer";
      viewBtn.textContent = "View Releases on GitHub";
      actionRow.appendChild(viewBtn);

      renderMarkdownSafe(changelogCollapsibleContent, release.body);
      changelogCollapsibleCard.classList.remove("hidden");
    } else {
      statusBadge.className = "badge badge-neutral";
      statusBadge.textContent = "Latest Official Release";
      statusTitle.textContent = releaseTitle;
      versionRow.appendChild(makePill("v" + latestVersion, true));

      var latestDlBtn = document.createElement("a");
      latestDlBtn.className = "btn btn-accent";
      latestDlBtn.href = downloadUrl;
      latestDlBtn.rel = "noopener noreferrer";
      latestDlBtn.textContent = apkAsset ? "Download Signed APK" : "View Release on GitHub";
      actionRow.appendChild(latestDlBtn);

      if (apkAsset) {
        var latestSizeStr = formatBytesToMb(apkAsset.size);
        apkMeta.textContent = latestSizeStr ? apkAsset.name + " \u00b7 " + latestSizeStr : apkAsset.name;
        apkMeta.classList.remove("hidden");
        verifyNote.classList.remove("hidden");
      }

      renderMarkdownSafe(changelogContent, release.body);
      changelogCard.classList.remove("hidden");
    }

    releaseMeta.textContent = releaseDate
      ? releaseTitle + " \u00b7 Published " + releaseDate
      : releaseTitle;
    resultCard.classList.remove("hidden");
  }

  function checkForUpdates() {
    hideAll();
    loadingCard.classList.remove("hidden");

    var controller = typeof AbortController === "function" ? new AbortController() : null;
    var timeoutId = controller
      ? setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS)
      : null;

    fetch(API_URL, {
      method: "GET",
      headers: { "Accept": "application/vnd.github+json" },
      signal: controller ? controller.signal : undefined
    })
      .then(function (response) {
        if (response.status === 404) {
          throw { kind: "not_found" };
        }
        if (response.status === 403 || response.status === 429) {
          throw { kind: "rate_limit" };
        }
        if (!response.ok) {
          throw { kind: "http", status: response.status };
        }
        return response.json();
      })
      .then(function (data) {
        if (timeoutId) clearTimeout(timeoutId);
        renderRelease(data);
      })
      .catch(function (err) {
        if (timeoutId) clearTimeout(timeoutId);
        if (err && err.name === "AbortError") {
          showError(
            "Request timed out",
            "Checking GitHub Releases took longer than 8 seconds. Please try again or visit the releases page directly."
          );
        } else if (err && err.kind === "not_found") {
          showError(
            "No published release found",
            "No release is currently published under Releases/Latest. Open GitHub Releases directly to browse available builds."
          );
        } else if (err && err.kind === "rate_limit") {
          showError(
            "GitHub API rate limit reached",
            "Too many anonymous checks from this network right now. You can open GitHub Releases directly instead."
          );
        } else {
          showError(
            "Unable to check for updates",
            "You appear to be offline or GitHub could not be reached. Reconnect and retry, or open the releases page directly."
          );
        }
      });
  }

  if (retryBtn) {
    retryBtn.addEventListener("click", checkForUpdates);
  }

  checkForUpdates();
})();
