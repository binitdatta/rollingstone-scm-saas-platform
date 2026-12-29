/* Live view of a run: polls /ui/runs/<id>/live.json every 1.5 s (every 5 s while the run waits for a person) and appends
   the new timeline entries, which the server renders with the same template as the page. Stops when the run has ended. */
(function () {
    "use strict";
    var root = document.getElementById("runLive");
    if (!root) { return; }
    var runId = root.getAttribute("data-run");
    var last = parseInt(root.getAttribute("data-last") || "0", 10);
    var done = root.getAttribute("data-final") === "true";
    var timeline = document.getElementById("timeline");
    var failures = 0;

    function set(id, html, isText) {
        var el = document.getElementById(id);
        if (!el) { return; }
        if (isText) { el.textContent = html; } else { el.innerHTML = html; }
    }

    function poll() {
        if (done) { return; }
        fetch("/ui/runs/" + encodeURIComponent(runId) + "/live.json?after=" + last, { credentials: "same-origin", cache: "no-store" })
            .then(function (r) {
                if (r.status === 401) { window.location.reload(); throw new Error("signed out"); }
                if (!r.ok) { throw new Error("HTTP " + r.status); }
                return r.json();
            })
            .then(function (d) {
                failures = 0;
                if (d.eventsHtml) {
                    var nearBottom = (window.innerHeight + window.scrollY) >= (document.body.scrollHeight - 160);
                    timeline.insertAdjacentHTML("beforeend", d.eventsHtml);
                    if (nearBottom) { window.scrollTo({ top: document.body.scrollHeight, behavior: "smooth" }); }
                }
                last = d.lastSeq || last;
                set("runStatus", d.statusHtml);
                set("runStatus2", d.statusHtml);
                set("runSteps", String(d.steps || 0), true);
                set("runTokens", d.tokens, true);
                if (d.checkpoints !== undefined) { set("runCheckpoints", String(d.checkpoints), true); set("runAttempts", String(d.attempts), true); }
                if (d.toolsHtml) { set("toolCalls", d.toolsHtml); }
                if (d.infoHtml) { set("runInfo", d.infoHtml); }
                if (d.childrenHtml) { set("children", d.childrenHtml); }
                var spinner = document.getElementById("runSpinner");
                if (spinner) { spinner.classList.toggle("d-none", d.final || d.waiting); }
                if (d.final) {
                    done = true;
                    var note = document.getElementById("liveNote");
                    if (note) { note.classList.add("d-none"); }
                    return;
                }
                setTimeout(poll, d.waiting ? 5000 : 1500);
            })
            .catch(function () {
                failures += 1;
                if (!done) { setTimeout(poll, Math.min(30000, 2000 * failures)); }
            });
    }
    setTimeout(poll, 1000);
}());
