// @ts-check
// Figures: diagrams attached to a review. A figure has one or more views, and each output uses
// the best one it can show:
//
//   demo     a live rendering of a graphics feature: built-in meshes drawn with GLSL materials
//            (multi-pass, depth test, blending, culling) and parameters with sliders
//   scene    a declarative 3D diagram (nodes, edges, layers) drawn by the built-in WebGL viewer
//   html     free-form HTML and script, shown in a sandboxed frame
//   svg      a static vector picture
//   mermaid  diagram source, for Markdown targets that render it (GitHub, many wikis and docs)
//
// Nodes and edges of a scene, and the figure itself, can carry anchors. They are checked like the
// anchors of entries, but do not count towards coverage: a picture never replaces the text.
import { escapeHtml as e, markdownToHtml } from "./markdown.mjs";

export const VIEWS = ["demo", "scene", "html", "svg", "mermaid"];
export const MESHES = ["cube", "sphere", "plane", "quad", "cylinder", "capsule", "torus"];
const DEPTH_TESTS = ["less", "lequal", "greater", "gequal", "equal", "always"];
const BLENDS = ["none", "alpha", "additive"];
const CULLS = ["back", "front", "none"];
/** Names the demo runtime declares itself; parameters must not reuse them. */
const BUILTINS = ["uModel", "uView", "uProj", "uCameraPos", "uLightDir", "uColor", "uTime", "uResolution"];
export const SHAPES = ["box", "sphere", "cylinder", "plane"];
/** Named colours an agent can use instead of hex values; they read on light and dark pages. */
export const PALETTE = {
  blue: "#3b82f6", green: "#10b981", amber: "#f59e0b", purple: "#a855f7", red: "#ef4444",
  cyan: "#06b6d4", pink: "#ec4899", slate: "#64748b", gray: "#94a3b8",
};
const COLOR = /^#[0-9a-fA-F]{6}$/;
const MAX_INLINE = 400_000;

/** Resolves a palette name or #rrggbb; anything else becomes the fallback. */
export function color(value, fallback = PALETTE.slate) {
  if (typeof value !== "string") return fallback;
  if (COLOR.test(value)) return value.toLowerCase();
  return PALETTE[/** @type {keyof typeof PALETTE} */ (value)] ?? fallback;
}

/** Problems that make an SVG unsafe to inline; empty when it is fine. */
export function svgProblems(svg) {
  const out = [];
  if (!/^\s*<svg[\s>]/i.test(svg)) out.push("must start with <svg");
  if (/<script[\s>]/i.test(svg)) out.push("must not contain <script>");
  if (/<foreignObject[\s>]/i.test(svg)) out.push("must not contain <foreignObject>");
  if (/\son[a-z]+\s*=/i.test(svg)) out.push("must not contain event handler attributes (on…=)");
  if (/(?:href|src)\s*=\s*["']?\s*(?:javascript:|https?:)/i.test(svg)) out.push("must not link to scripts or external resources");
  return out;
}

/** Removes what [svgProblems] reports, as a last line of defence when rendering. */
export function sanitizeSvg(svg) {
  return String(svg)
    .replace(/<script[\s\S]*?<\/script\s*>/gi, "")
    .replace(/<foreignObject[\s\S]*?<\/foreignObject\s*>/gi, "")
    .replace(/\son[a-z]+\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)/gi, "")
    .replace(/((?:xlink:)?href|src)\s*=\s*("|')\s*(?:javascript:|https?:)[^"']*\2/gi, "");
}

const vec3 = (v) => Array.isArray(v) && v.length === 3 && v.every((n) => typeof n === "number" && Number.isFinite(n));

/**
 * Checks review.figures. [checkAnchors] is the validator's anchor check (it reports errors itself);
 * [placeIds] are the chapter, item and finding ids a figure can be placed at.
 * @param {any} review
 * @param {{ err: (where: string, msg: string) => void, warn: (msg: string) => void,
 *   seen: (id: any, where: string) => void, checkAnchors: (anchors: any, where: string) => number,
 *   placeIds: Set<string>, evidence: string[] }} ctx
 */
export function validateFigures(review, ctx) {
  const figures = review?.figures;
  if (figures === undefined) return;
  if (!Array.isArray(figures)) return ctx.err("review.figures", "must be an array");
  figures.forEach((fig, fi) => {
    const where = `figures[${fi}]`;
    ctx.seen(fig?.id, where);
    if (!fig?.title) ctx.err(where + ".title", "is required");
    if (!ctx.evidence.includes(fig?.evidence)) ctx.err(where + ".evidence", `must be one of ${ctx.evidence.join(", ")}`);
    if (fig?.at !== undefined && !ctx.placeIds.has(fig.at)) ctx.err(where + ".at", `"${fig.at}" is not the id of a chapter, item or finding`);
    const views = VIEWS.filter((v) => fig?.[v] !== undefined);
    if (!views.length) ctx.err(where, `needs at least one view: ${VIEWS.join(", ")}`);

    let anchored = fig?.anchors !== undefined ? ctx.checkAnchors(fig.anchors, where) : 0;
    for (const v of ["html", "svg", "mermaid"]) {
      if (fig?.[v] === undefined) continue;
      if (typeof fig[v] !== "string" || !fig[v].trim()) ctx.err(`${where}.${v}`, "must be a non-empty string");
      else if (fig[v].length > MAX_INLINE) ctx.warn(`${where}.${v} is ${Math.round(fig[v].length / 1024)} KB; keep figures small`);
    }
    if (typeof fig?.svg === "string") for (const p of svgProblems(fig.svg)) ctx.err(where + ".svg", p);
    if (typeof fig?.html === "string" && /\b(?:src|href)\s*=\s*["']?https?:/i.test(fig.html)) {
      ctx.warn(`${where}.html loads external resources; the page is no longer self-contained and needs a network`);
    }
    if (fig?.height !== undefined && !(Number.isInteger(fig.height) && fig.height >= 160 && fig.height <= 1600)) {
      ctx.err(where + ".height", "must be an integer between 160 and 1600 (pixels)");
    }
    if (fig?.scene !== undefined) anchored += validateScene(fig.scene, `${where}.scene`, ctx);
    if (fig?.demo !== undefined) validateDemo(fig.demo, `${where}.demo`, ctx);
    if (!anchored && views.length) {
      ctx.warn(`${where} (${fig?.id}) has no anchors; tie the figure or its nodes to the code they show`);
    }
  });
}

/** @returns {number} how many anchors resolved */
function validateScene(scene, where, ctx) {
  if (!scene || typeof scene !== "object") { ctx.err(where, "must be an object"); return 0; }
  let anchored = 0;
  const nodes = new Set();
  if (!Array.isArray(scene.nodes) || !scene.nodes.length) ctx.err(where + ".nodes", "needs at least one node");
  (Array.isArray(scene.nodes) ? scene.nodes : []).forEach((n, i) => {
    const at = `${where}.nodes[${i}]`;
    if (typeof n?.id !== "string" || !n.id) ctx.err(at, "needs an id");
    else if (nodes.has(n.id)) ctx.err(at, `node id "${n.id}" is used twice`);
    else nodes.add(n.id);
    if (typeof n?.label !== "string" || !n.label) ctx.err(at + ".label", "is required");
    if (!vec3(n?.position)) ctx.err(at + ".position", "must be [x, y, z]");
    if (n?.size !== undefined && !(vec3(n.size) && n.size.every((s) => s > 0))) ctx.err(at + ".size", "must be [width, height, depth], all > 0");
    if (n?.shape !== undefined && !SHAPES.includes(n.shape)) ctx.err(at + ".shape", `must be one of ${SHAPES.join(", ")}`);
    if (n?.color !== undefined && color(n.color, "") === "") ctx.err(at + ".color", `must be #rrggbb or one of ${Object.keys(PALETTE).join(", ")}`);
    if (n?.opacity !== undefined && !(typeof n.opacity === "number" && n.opacity >= 0.05 && n.opacity <= 1)) ctx.err(at + ".opacity", "must be a number from 0.05 to 1");
    if (n?.anchors !== undefined) anchored += ctx.checkAnchors(n.anchors, at);
  });
  (Array.isArray(scene.edges) ? scene.edges : []).forEach((ed, i) => {
    const at = `${where}.edges[${i}]`;
    for (const end of ["from", "to"]) if (!nodes.has(ed?.[end])) ctx.err(`${at}.${end}`, `"${ed?.[end]}" is not a node of this scene`);
    if (ed?.style !== undefined && !["solid", "dashed"].includes(ed.style)) ctx.err(at + ".style", 'must be "solid" or "dashed"');
    if (ed?.color !== undefined && color(ed.color, "") === "") ctx.err(at + ".color", `must be #rrggbb or one of ${Object.keys(PALETTE).join(", ")}`);
    if (ed?.anchors !== undefined) anchored += ctx.checkAnchors(ed.anchors, at);
  });
  if (scene.edges !== undefined && !Array.isArray(scene.edges)) ctx.err(where + ".edges", "must be an array");
  (Array.isArray(scene.layers) ? scene.layers : []).forEach((l, i) => {
    const at = `${where}.layers[${i}]`;
    if (typeof l?.label !== "string" || !l.label) ctx.err(at + ".label", "is required");
    if (typeof l?.y !== "number" || !Number.isFinite(l.y)) ctx.err(at + ".y", "must be a number (height of the layer plane)");
  });
  if (scene.camera !== undefined && !(vec3(scene.camera?.position) && (scene.camera.target === undefined || vec3(scene.camera.target)))) {
    ctx.err(where + ".camera", "needs position [x, y, z] and optionally target [x, y, z]");
  }
  return anchored;
}

const colorOk = (v) => color(v, "") !== "";
const SHADER_MAIN = /void\s+main\s*\(/;

function validateDemo(demo, where, ctx) {
  if (!demo || typeof demo !== "object") return ctx.err(where, "must be an object");
  const materials = demo.materials && typeof demo.materials === "object" && !Array.isArray(demo.materials) ? demo.materials : null;
  if (!materials || !Object.keys(materials).length) ctx.err(where + ".materials", "needs at least one material: { name: { fragment, … } }");
  for (const [name, m] of Object.entries(materials ?? {})) {
    const at = `${where}.materials.${name}`;
    if (typeof m?.fragment !== "string" || !SHADER_MAIN.test(m.fragment)) ctx.err(at + ".fragment", "must be a GLSL fragment shader body with void main()");
    if (m?.vertex !== undefined && (typeof m.vertex !== "string" || !SHADER_MAIN.test(m.vertex))) ctx.err(at + ".vertex", "must be a GLSL vertex shader body with void main()");
    if (/^\s*#version/m.test(`${m?.fragment ?? ""}\n${m?.vertex ?? ""}`)) ctx.err(at, "must not contain #version (shaders are GLSL ES 1.0 and get a prelude)");
    if (m?.depthTest !== undefined && !DEPTH_TESTS.includes(m.depthTest)) ctx.err(at + ".depthTest", `must be one of ${DEPTH_TESTS.join(", ")}`);
    if (m?.depthWrite !== undefined && typeof m.depthWrite !== "boolean") ctx.err(at + ".depthWrite", "must be true or false");
    if (m?.blend !== undefined && !BLENDS.includes(m.blend)) ctx.err(at + ".blend", `must be one of ${BLENDS.join(", ")}`);
    if (m?.cull !== undefined && !CULLS.includes(m.cull)) ctx.err(at + ".cull", `must be one of ${CULLS.join(", ")}`);
  }
  const ids = new Set();
  if (!Array.isArray(demo.objects) || !demo.objects.length) ctx.err(where + ".objects", "needs at least one object");
  (Array.isArray(demo.objects) ? demo.objects : []).forEach((o, i) => {
    const at = `${where}.objects[${i}]`;
    if (typeof o?.id !== "string" || !o.id) ctx.err(at, "needs an id");
    else if (ids.has(o.id)) ctx.err(at, `object id "${o.id}" is used twice`);
    else ids.add(o.id);
    if (!MESHES.includes(o?.mesh)) ctx.err(at + ".mesh", `must be one of ${MESHES.join(", ")}`);
    if (o?.position !== undefined && !vec3(o.position)) ctx.err(at + ".position", "must be [x, y, z]");
    if (o?.rotation !== undefined && !vec3(o.rotation)) ctx.err(at + ".rotation", "must be [x, y, z] in degrees");
    if (o?.scale !== undefined && !((typeof o.scale === "number" && o.scale > 0) || (vec3(o.scale) && o.scale.every((v) => v > 0)))) ctx.err(at + ".scale", "must be a number or [x, y, z], all > 0");
    if (o?.color !== undefined && !colorOk(o.color)) ctx.err(at + ".color", `must be #rrggbb or one of ${Object.keys(PALETTE).join(", ")}`);
    if (!Array.isArray(o?.passes) || !o.passes.length) ctx.err(at + ".passes", "needs at least one material name");
    else for (const p of o.passes) if (!materials || !Object.hasOwn(materials, p)) ctx.err(at + ".passes", `"${p}" is not a material of this demo`);
  });
  const names = new Set();
  if (demo.params !== undefined && !Array.isArray(demo.params)) ctx.err(where + ".params", "must be an array");
  (Array.isArray(demo.params) ? demo.params : []).forEach((p, i) => {
    const at = `${where}.params[${i}]`;
    if (typeof p?.name !== "string" || !/^u[A-Za-z0-9_]+$/.test(p.name)) return ctx.err(at + ".name", "must be a uniform name like uIntensity");
    if (BUILTINS.includes(p.name)) ctx.err(at + ".name", `"${p.name}" is declared by the runtime`);
    if (names.has(p.name)) ctx.err(at + ".name", `"${p.name}" is used twice`);
    names.add(p.name);
    const type = p.type ?? "float";
    if (type === "float") {
      if (![p.min, p.max, p.value].every((n) => typeof n === "number" && Number.isFinite(n)) || !(p.min < p.max) || p.value < p.min || p.value > p.max) {
        ctx.err(at, "a float parameter needs numbers min < max and value between them");
      }
      if (p.animate !== undefined && !(typeof p.animate === "number" && p.animate > 0)) ctx.err(at + ".animate", "must be a period in seconds > 0");
    } else if (type === "bool") {
      if (typeof p.value !== "boolean") ctx.err(at + ".value", "must be true or false");
    } else if (type === "color") {
      if (!colorOk(p.value)) ctx.err(at + ".value", `must be #rrggbb or one of ${Object.keys(PALETTE).join(", ")}`);
    } else ctx.err(at + ".type", 'must be "float", "bool" or "color"');
  });
  if (demo.camera !== undefined && !(vec3(demo.camera?.position) && (demo.camera.target === undefined || vec3(demo.camera.target)))) {
    ctx.err(where + ".camera", "needs position [x, y, z] and optionally target [x, y, z]");
  }
  if (demo.camera?.fov !== undefined && !(typeof demo.camera.fov === "number" && demo.camera.fov >= 10 && demo.camera.fov <= 120)) ctx.err(where + ".camera.fov", "must be degrees from 10 to 120");
  if (demo.light !== undefined && !vec3(demo.light)) ctx.err(where + ".light", "must be a direction [x, y, z]");
  if (demo.background !== undefined && !colorOk(demo.background)) ctx.err(where + ".background", "must be #rrggbb or a palette name");
}

/** The data the demo runtime runs: colours resolved to #rrggbb. */
export function demoData(demo) {
  return {
    objects: demo.objects.map((o) => ({ ...o, color: color(o.color, PALETTE.gray) })),
    materials: demo.materials,
    params: (demo.params ?? []).map((p) => (p.type === "color" ? { ...p, value: color(p.value) } : { ...p })),
    camera: demo.camera ?? null,
    light: demo.light ?? null,
    background: demo.background === undefined ? null : color(demo.background),
  };
}

/**
 * The data the 3D viewer draws: colours resolved and the info panel of every node and edge
 * pre-rendered (escaped) here, so the page script only places strings it was given.
 * @param {any} scene
 * @param {(anchors: any[]) => string} anchorLinks  HTML for a list of anchors
 */
export function sceneData(scene, anchorLinks) {
  const info = (title, note, anchors) =>
    `<div class="si-title">${e(title)}</div>${note ? `<div class="si-note">${markdownToHtml(note)}</div>` : ""}${anchors?.length ? anchorLinks(anchors) : ""}`;
  return {
    nodes: scene.nodes.map((n) => ({
      id: n.id, label: n.label, position: n.position, size: n.size ?? [2, 0.6, 1],
      shape: n.shape ?? "box", color: color(n.color, PALETTE.blue), opacity: n.opacity ?? (n.shape === "plane" ? 0.55 : 1), info: info(n.label, n.note, n.anchors),
    })),
    edges: (scene.edges ?? []).map((ed) => ({
      from: ed.from, to: ed.to, label: ed.label ?? "", dashed: ed.style === "dashed",
      color: color(ed.color, PALETTE.gray),
      info: ed.label || ed.note || ed.anchors?.length ? info(ed.label || `${ed.from} → ${ed.to}`, ed.note, ed.anchors) : "",
    })),
    layers: (scene.layers ?? []).map((l) => ({ label: l.label, y: l.y, color: color(l.color, PALETTE.slate) })),
    camera: scene.camera ?? null,
  };
}

/** Figures by where they are placed: "" (overview), or a chapter, item or finding id. */
export function figuresByPlace(review) {
  /** @type {Map<string, any[]>} */
  const map = new Map();
  for (const fig of review.figures ?? []) {
    const at = typeof fig.at === "string" ? fig.at : "";
    map.set(at, [...(map.get(at) ?? []), fig]);
  }
  return map;
}
