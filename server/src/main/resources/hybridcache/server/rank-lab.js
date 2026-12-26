// Rank Lab. Every number on the page comes from the server: /api/explain reads the cache and makes a fresh search
// under one lock. Text from the server is set with textContent only, never as HTML.
"use strict";

const SHOWN = 15; // rows of each list before "Show all"
const state = { params: null, data: null, picked: null, showAll: { text: false, vector: false } };
const $ = (id) => document.getElementById(id);

function el(tag, props, ...children) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (k === "class") node.className = v;
    else if (k === "text") node.textContent = v;
    else if (k.startsWith("on")) node.addEventListener(k.slice(2), v);
    else if (v !== null && v !== undefined && v !== false) node.setAttribute(k, v === true ? "" : v);
  }
  for (const c of children) if (c !== null && c !== undefined) node.append(c);
  return node;
}

async function api(path, options) {
  const res = await fetch(path, options);
  const body = await res.json();
  if (!res.ok) throw new Error(body.error || "the server answered " + res.status);
  return body;
}

function change(path, method, fields) {
  const options = { method };
  if (fields) {
    options.body = new URLSearchParams(fields);
    options.headers = { "Content-Type": "application/x-www-form-urlencoded" };
  }
  return api(path, options); // the browser adds Origin, which the server checks
}

const dollars = (cents) => "$" + (cents / 100).toFixed(2);

function showMessage(text) {
  const m = $("message");
  m.textContent = text || "";
  m.hidden = !text;
}

// ---- Query suggestions: a combobox with a listbox, usable by keyboard ----
let suggestTimer = null;
let active = -1;

function suggestions() { return Array.from($("suggestions").children); }

function closeSuggestions() {
  $("suggestions").hidden = true;
  $("q").setAttribute("aria-expanded", "false");
  $("q").removeAttribute("aria-activedescendant");
  active = -1;
}

function setActive(i) {
  const items = suggestions();
  items.forEach((li, j) => li.setAttribute("aria-selected", String(j === i)));
  active = i;
  if (i >= 0) {
    $("q").setAttribute("aria-activedescendant", items[i].id);
    items[i].scrollIntoView({ block: "nearest" });
  }
}

function choose(text) {
  $("q").value = text;
  closeSuggestions();
}

$("q").addEventListener("input", () => {
  clearTimeout(suggestTimer);
  suggestTimer = setTimeout(async () => {
    const prefix = $("q").value;
    if (!prefix.trim() || document.activeElement !== $("q")) return closeSuggestions();
    try {
      const { queries } = await api("/api/suggest?prefix=" + encodeURIComponent(prefix));
      if ($("q").value !== prefix || document.activeElement !== $("q")) return; // typed on, or left the box meanwhile
      const list = $("suggestions");
      list.replaceChildren(...queries.map((q, i) =>
        el("li", { id: "suggestion-" + i, role: "option", "aria-selected": "false", text: q,
          onmousedown: (e) => { e.preventDefault(); choose(q); } })));
      list.hidden = queries.length === 0;
      $("q").setAttribute("aria-expanded", String(queries.length > 0));
      active = -1;
    } catch (e) {
      showMessage(e.message);
    }
  }, 120);
});

$("q").addEventListener("keydown", (e) => {
  const items = suggestions();
  if ($("suggestions").hidden || items.length === 0) return;
  if (e.key === "ArrowDown") { e.preventDefault(); setActive((active + 1) % items.length); }
  else if (e.key === "ArrowUp") { e.preventDefault(); setActive((active - 1 + items.length) % items.length); }
  else if (e.key === "Enter" && active >= 0) { e.preventDefault(); choose(items[active].textContent); }
  else if (e.key === "Escape") { closeSuggestions(); }
});
$("q").addEventListener("blur", () => setTimeout(closeSuggestions, 100));

$("brand").addEventListener("input", async () => {
  try {
    const { brands } = await api("/api/brands?prefix=" + encodeURIComponent($("brand").value));
    $("brand-list").replaceChildren(...brands.map((b) => el("option", { value: b })));
  } catch (e) { /* the search will report a wrong brand */ }
});

// ---- Search and drawing ----
$("search").addEventListener("submit", async (e) => {
  e.preventDefault();
  clearTimeout(suggestTimer);
  closeSuggestions();
  state.params = new URLSearchParams({
    q: $("q").value, brand: $("brand").value.trim(), minPrice: $("minPrice").value.trim(), maxPrice: $("maxPrice").value.trim(),
  });
  state.picked = null;
  state.showAll = { text: false, vector: false };
  await search();
});

async function search() {
  try {
    state.data = await api("/api/explain?" + state.params);
    showMessage("");
    await draw();
    return state.data;
  } catch (err) {
    showMessage(err.message);
    return null;
  }
}

async function draw() {
  const d = state.data;
  $("answer").hidden = false;
  $("bench").hidden = false;
  const source = $("source");
  source.textContent = d.fromCache ? "Answer from the cache" : "Fresh search, now kept in the cache";
  source.className = "stamp" + (d.fromCache ? "" : " fresh");
  $("agreement").textContent = d.same
    ? "The cached answer equals a fresh search made at the same moment."
    : "The cached answer is DIFFERENT from a fresh search. This is a bug.";
  const m = await api("/api/metrics");
  $("counts").replaceChildren(...[["hits", m.hits], ["misses", m.misses], ["lag", m.lag], ["epoch", m.epoch]]
    .map(([k, v]) => el("div", null, el("dt", { text: k }), el("dd", { text: String(v) }))));
  drawList("text", d.text, "text rank", "BM25");
  drawList("vector", d.vector, "vector rank", "cosine");
  drawFused(d);
  drawTtl(d.ttl);
  drawPicked();
  await refreshSetAside();
}

function itemButton(id, children, label) {
  return el("button", { type: "button", class: "item" + (id === state.picked ? " picked" : ""), "data-id": String(id),
    "aria-pressed": String(id === state.picked), "aria-label": label, onclick: () => pick(id) }, ...children);
}

function drawList(name, list, rankWord, scoreWord) {
  const rows = state.showAll[name] ? list : list.slice(0, SHOWN);
  $(name).replaceChildren(...rows.map((p) => el("li", null, itemButton(p.id, [
    el("span", { class: "rank", text: String(p.rank) }),
    el("span", { class: "title", text: p.title }),
    el("span", { class: "score", text: p.score.toFixed(4) }),
  ], `${rankWord} ${p.rank}, ${scoreWord} ${p.score.toFixed(4)}: ${p.title}`))));
  if (list.length === 0) $(name).replaceChildren(el("li", { class: "hint", text: "No product matches." }));
  const more = document.querySelector(`.more[data-list="${name}"]`);
  more.hidden = list.length <= SHOWN;
  more.textContent = state.showAll[name] ? `Show the first ${SHOWN}` : `Show all ${list.length}`;
}

document.querySelectorAll(".more").forEach((b) => b.addEventListener("click", () => {
  state.showAll[b.dataset.list] = !state.showAll[b.dataset.list];
  draw();
}));

function fraction(kind, rank, k) {
  return el("span", { class: "frac " + kind, "aria-hidden": "true" },
    el("span", { class: "num", text: "1" }), el("span", { text: `${k} + ${rank}` }),
    el("span", { class: "who", text: kind === "t" ? "text" : "vector" }));
}

function drawFused(d) {
  const rows = d.fused.map((p) => {
    const sum = el("span", { class: "sum" });
    const parts = [];
    if (p.textRank !== null) parts.push(fraction("t", p.textRank, d.rrfConstant));
    else parts.push(el("span", { class: "missing", text: "not in the text list" }));
    parts.push(el("span", { class: "plus", text: "+", "aria-hidden": "true" }));
    if (p.vectorRank !== null) parts.push(fraction("v", p.vectorRank, d.rrfConstant));
    else parts.push(el("span", { class: "missing", text: "not in the vector list" }));
    parts.push(el("span", { class: "equals", text: "=", "aria-hidden": "true" }), el("span", { class: "total", text: p.sum.toFixed(5) }));
    sum.append(...parts);
    const label = `fused rank ${p.rank}: ${p.title}. ${p.arithmetic} = ${p.sum.toFixed(5)}`;
    return el("li", null, itemButton(p.id, [
      el("span", { class: "rank", text: String(p.rank) }),
      el("span", { class: "title", text: p.title }),
      el("span", { class: "meta" }, el("span", { text: p.brand ? "brand " + p.brand : "no brand" }), el("span", { text: dollars(p.priceCents) })),
      sum,
    ], label));
  });
  $("fused").replaceChildren(...rows);
  if (rows.length === 0) $("fused").replaceChildren(el("li", { class: "hint", text: "No product passes the filter." }));
}

// D20: the TTL cache's answer, for comparison only. It never replaces the exact answer above.
function drawTtl(t) {
  const verdict = $("ttl-verdict");
  const age = t.fromTtlCache ? `kept ${t.age} request${t.age === 1 ? "" : "s"} ago` : "kept now, from the fresh search";
  if (t.stale) {
    verdict.textContent = `Stale: this answer was ${age} and differs from a fresh search now.`;
    verdict.className = "ttl-verdict stale";
  } else {
    verdict.textContent = `Equal to a fresh search now; ${age}.`;
    verdict.className = "ttl-verdict";
  }
  $("ttl-list").replaceChildren(...t.results.map((p) => {
    const title = p.title === null ? `product ${p.id} (deleted)` : p.title;
    const price = p.priceCents === null ? "" : " " + dollars(p.priceCents);
    return el("li", { class: p.inFresh ? "" : "gone", text: title + price });
  }));
  if (t.results.length === 0) $("ttl-list").replaceChildren(el("li", { text: "No product." }));
  $("ttl-counts").replaceChildren(...[["TTL answers since the start", t.answers], ["stale", t.staleAnswers]]
    .map(([k, v]) => el("div", null, el("dt", { text: k }), el("dd", { text: String(v) }))));
}

function find(id) {
  const d = state.data;
  const f = d.fused.find((p) => p.id === id);
  const t = d.text.find((p) => p.id === id);
  const v = d.vector.find((p) => p.id === id);
  return { product: f || t || v, fused: f, text: t, vector: v };
}

function pick(id) {
  state.picked = id;
  document.querySelectorAll(".item").forEach((b) => {
    const on = b.dataset.id === String(id);
    b.classList.toggle("picked", on);
    b.setAttribute("aria-pressed", String(on));
  });
  drawPicked();
}

function drawPicked() {
  const box = $("selected");
  if (state.picked === null || !find(state.picked).product) {
    box.replaceChildren(el("p", { class: "hint", text: "Choose a product in any list to see its arithmetic and change it." }));
    return;
  }
  const { product, fused, text, vector } = find(state.picked);
  const k = state.data.rrfConstant;
  const textRank = text ? text.rank : null;
  const vectorRank = vector ? vector.rank : null;
  let sum = 0;
  const terms = [];
  if (textRank) { terms.push(`1/(${k}+${textRank})`); sum += 1 / (k + textRank); }
  if (vectorRank) { terms.push(`1/(${k}+${vectorRank})`); sum += 1 / (k + vectorRank); }
  const price = el("input", { id: "newPrice", type: "text", inputmode: "decimal", value: (product.priceCents / 100).toFixed(2) });
  box.replaceChildren(
    el("h3", { text: product.title }),
    el("dl", null,
      el("dt", { text: "Product" }), el("dd", { text: String(product.id) }),
      el("dt", { text: "Brand" }), el("dd", { text: product.brand || "none" }),
      el("dt", { text: "Price" }), el("dd", { text: dollars(product.priceCents) }),
      el("dt", { text: "Text rank" }), el("dd", { text: textRank ? String(textRank) : "not in the top " + state.data.depth }),
      el("dt", { text: "Vector rank" }), el("dd", { text: vectorRank ? String(vectorRank) : "not in the top " + state.data.depth }),
      el("dt", { text: "RRF" }), el("dd", { text: terms.length ? `${terms.join(" + ")} = ${sum.toFixed(5)}` : "0" }),
      el("dt", { text: "Fused rank" }), el("dd", { text: fused ? String(fused.rank) : "not in the top " + state.data.topK })),
    el("div", { class: "actions" },
      el("div", { class: "field" }, el("label", { for: "newPrice", text: "New price ($)" }), price),
      el("button", { type: "button", text: "Change price", onclick: () => run(`Price of product ${product.id} to $${price.value}`,
        () => change(`/api/products/${product.id}/price`, "POST", { price: price.value })) }),
      el("button", { type: "button", class: "danger", text: "Delete product",
        onclick: () => run(`Delete product ${product.id}`, () => change(`/api/products/${product.id}`, "DELETE")) })));
}

async function refreshSetAside() {
  try {
    const { products } = await api("/api/products/set-aside");
    const select = $("setAside");
    const keep = select.value;
    select.replaceChildren(...products.map((p) => el("option", { value: String(p.id), text: `${p.title} (${dollars(p.priceCents)})` })));
    if (keep) select.value = keep;
    $("addButton").disabled = products.length === 0;
  } catch (e) {
    showMessage(e.message);
  }
}

$("addButton").addEventListener("click", () => {
  const id = $("setAside").value;
  if (id) run(`Add product ${id}`, () => change("/api/products/add", "POST", { id }));
});

// ---- A change, step by step: database, relay, cache, then the same search again ----
function log(text, step) {
  $("log").prepend(el("li", { class: step ? "step" : null, text }));
}

async function run(what, call) {
  let written;
  try {
    written = await call();
  } catch (e) {
    showMessage(e.message);
    return;
  }
  showMessage("");
  log(`Change ${written.seq}: ${what}. Written to PostgreSQL together with its outbox row.`);
  const end = Date.now() + 15000;
  let m;
  do {
    m = await api("/api/metrics");
    if (m.appliedSeq >= written.seq) break;
    await new Promise((r) => setTimeout(r, 50));
  } while (Date.now() < end);
  if (m.appliedSeq < written.seq) {
    log(`Change ${written.seq} is not applied after 15 seconds (lag ${m.lag}).`, true);
    return;
  }
  const { changes } = await api("/api/changes/recent");
  const c = changes.find((x) => x.seq === written.seq);
  if (c) {
    log(c.cacheEmptied
      ? `The relay applied it to the index. Scoring failed, so the cache emptied itself.`
      : `The relay applied it to the index and the cache: ${c.deletedFromCache} cached answer${c.deletedFromCache === 1 ? "" : "s"} deleted.`, true);
  }
  if (state.params) {
    const d = await search();
    if (d) {
      log((d.fromCache
        ? "Searched again: still the cached answer, because this change did not touch it."
        : "Searched again: a fresh search, and its answer is kept in the cache.")
        + (d.same ? " It equals a fresh search." : " It is DIFFERENT from a fresh search: a bug."), true);
    }
  }
}
