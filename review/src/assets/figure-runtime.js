/*
 * p4review figure runtime, plain WebGL 1: draws the `scene` view (3D diagrams) and runs the `demo`
 * view (GLSL materials on built-in meshes, with parameters) of review figures.
 * No dependencies and no network. Every element `.scene[data-scene]` gets a viewer for the JSON in
 * `script#scene-data-<id>` (written by render-html.mjs; info panels are already escaped HTML).
 *
 * Drag to orbit, right-drag or Shift+drag to pan, wheel to zoom, click a node or label for its
 * details, double-click to focus it.
 */
(function () {
  "use strict";

  // ---- small vector and matrix helpers (column-major 4x4) ----
  function sub(a, b) { return [a[0] - b[0], a[1] - b[1], a[2] - b[2]]; }
  function add(a, b) { return [a[0] + b[0], a[1] + b[1], a[2] + b[2]]; }
  function scale(a, s) { return [a[0] * s, a[1] * s, a[2] * s]; }
  function dot(a, b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
  function cross(a, b) { return [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]; }
  function len(a) { return Math.sqrt(dot(a, a)); }
  function norm(a) { var l = len(a) || 1; return [a[0] / l, a[1] / l, a[2] / l]; }
  function mul(a, b) {
    var o = new Array(16);
    for (var i = 0; i < 4; i++) for (var j = 0; j < 4; j++) {
      var s = 0;
      for (var k = 0; k < 4; k++) s += a[k * 4 + j] * b[i * 4 + k];
      o[i * 4 + j] = s;
    }
    return o;
  }
  function perspective(fovy, aspect, near, far) {
    var f = 1 / Math.tan(fovy / 2), nf = 1 / (near - far);
    return [f / aspect, 0, 0, 0, 0, f, 0, 0, 0, 0, (far + near) * nf, -1, 0, 0, 2 * far * near * nf, 0];
  }
  function lookAt(eye, center, up) {
    var z = norm(sub(eye, center)), x = norm(cross(up, z)), y = cross(z, x);
    return [x[0], y[0], z[0], 0, x[1], y[1], z[1], 0, x[2], y[2], z[2], 0, -dot(x, eye), -dot(y, eye), -dot(z, eye), 1];
  }
  /** Model matrix from three basis vectors (already scaled) and a translation. */
  function basis(bx, by, bz, t) {
    return [bx[0], bx[1], bx[2], 0, by[0], by[1], by[2], 0, bz[0], bz[1], bz[2], 0, t[0], t[1], t[2], 1];
  }
  function rgb(hex) {
    var n = parseInt(hex.slice(1), 16);
    return [(n >> 16 & 255) / 255, (n >> 8 & 255) / 255, (n & 255) / 255];
  }

  // ---- geometry: interleaved position + normal ----
  function cube() {
    var v = [], faces = [
      [[1, 0, 0], [0, 1, 0], [0, 0, 1]], [[-1, 0, 0], [0, 1, 0], [0, 0, -1]],
      [[0, 1, 0], [0, 0, 1], [1, 0, 0]], [[0, -1, 0], [0, 0, -1], [1, 0, 0]],
      [[0, 0, 1], [1, 0, 0], [0, 1, 0]], [[0, 0, -1], [-1, 0, 0], [0, 1, 0]],
    ];
    faces.forEach(function (f) {
      var n = f[0], u = f[1], w = f[2];
      var c = function (su, sw) { return add(add(scale(n, 0.5), scale(u, su * 0.5)), scale(w, sw * 0.5)); };
      [c(-1, -1), c(1, -1), c(1, 1), c(-1, -1), c(1, 1), c(-1, 1)].forEach(function (p) { v.push(p[0], p[1], p[2], n[0], n[1], n[2]); });
    });
    return v;
  }
  function sphere(rings, segs) {
    var v = [];
    function pt(r, s) {
      var th = Math.PI * r / rings, ph = 2 * Math.PI * s / segs;
      return [Math.sin(th) * Math.cos(ph), Math.cos(th), Math.sin(th) * Math.sin(ph)];
    }
    for (var r = 0; r < rings; r++) for (var s = 0; s < segs; s++) {
      var a = pt(r, s), b = pt(r + 1, s), c = pt(r + 1, s + 1), d = pt(r, s + 1);
      [a, b, c, a, c, d].forEach(function (p) { v.push(p[0] * 0.5, p[1] * 0.5, p[2] * 0.5, p[0], p[1], p[2]); });
    }
    return v;
  }
  /** Along +Y from 0 to 1; radius 1 at the bottom, [top] at the top (0 for a cone). */
  function tube(segs, top, caps) {
    var v = [];
    for (var s = 0; s < segs; s++) {
      var a0 = 2 * Math.PI * s / segs, a1 = 2 * Math.PI * (s + 1) / segs;
      var p0 = [Math.cos(a0), 0, Math.sin(a0)], p1 = [Math.cos(a1), 0, Math.sin(a1)];
      var q0 = [p0[0] * top, 1, p0[2] * top], q1 = [p1[0] * top, 1, p1[2] * top];
      var slope = 1 - top, n0 = norm([p0[0], slope, p0[2]]), n1 = norm([p1[0], slope, p1[2]]);
      [[p0, n0], [q0, n0], [q1, n1], [p0, n0], [q1, n1], [p1, n1]].forEach(function (x) { v.push(x[0][0], x[0][1], x[0][2], x[1][0], x[1][1], x[1][2]); });
      if (caps) {
        [[0, 0, 0], p1, p0].forEach(function (p) { v.push(p[0], p[1], p[2], 0, -1, 0); });
        if (top > 0) [[0, 1, 0], q0, q1].forEach(function (p) { v.push(p[0], p[1], p[2], 0, 1, 0); });
      }
    }
    return v;
  }

  var VS = "attribute vec3 p;attribute vec3 n;uniform mat4 uM;uniform mat4 uVP;varying vec3 vN;" +
    "void main(){vec4 w=uM*vec4(p,1.0);vN=(uM*vec4(n,0.0)).xyz;gl_Position=uVP*w;}";
  var FS = "precision mediump float;uniform vec3 uC;uniform float uA;uniform float uE;uniform vec3 uL;uniform vec3 uV;varying vec3 vN;" +
    "void main(){vec3 N=normalize(vN);float d=0.42+0.4*max(dot(N,uL),0.0)+0.22*abs(dot(N,uV));" +
    "vec3 c=uC*d+uE*vec3(0.22);gl_FragColor=vec4(min(c,vec3(1.0)),uA);}";

  function Viewer(root, data) {
    this.root = root;
    this.data = data;
    this.canvas = root.querySelector("canvas");
    this.labels = root.querySelector(".scene-labels");
    this.infoBox = root.querySelector(".scene-info");
    this.selected = null;
    this.hover = null;
    this.flow = true;
    this.spin = false;
    this.visible = false;
    this.fov = 0.8;
    var gl = this.canvas.getContext("webgl", { antialias: true, alpha: true });
    if (!gl) { this.fallback(); return; }
    this.gl = gl;
    this.setup();
    this.layout();
    this.reset();
    this.bind();
  }

  Viewer.prototype.fallback = function () {
    var d = this.data, rows = d.nodes.map(function (n) { return "<li>" + n.info + "</li>"; }).join("");
    this.root.classList.add("no-webgl");
    this.root.innerHTML = "<div class=\"scene-fallback\"><p>WebGL is not available; the scene as a list:</p><ul>" + rows + "</ul></div>";
  };

  Viewer.prototype.setup = function () {
    var gl = this.gl;
    function sh(type, src) {
      var s = gl.createShader(type);
      gl.shaderSource(s, src);
      gl.compileShader(s);
      return s;
    }
    var prog = gl.createProgram();
    gl.attachShader(prog, sh(gl.VERTEX_SHADER, VS));
    gl.attachShader(prog, sh(gl.FRAGMENT_SHADER, FS));
    gl.linkProgram(prog);
    gl.useProgram(prog);
    this.loc = {
      p: gl.getAttribLocation(prog, "p"), n: gl.getAttribLocation(prog, "n"),
      M: gl.getUniformLocation(prog, "uM"), VP: gl.getUniformLocation(prog, "uVP"),
      C: gl.getUniformLocation(prog, "uC"), A: gl.getUniformLocation(prog, "uA"), E: gl.getUniformLocation(prog, "uE"),
      L: gl.getUniformLocation(prog, "uL"), V: gl.getUniformLocation(prog, "uV"),
    };
    var self = this;
    function mesh(v) {
      var b = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, b);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(v), gl.STATIC_DRAW);
      return { buf: b, count: v.length / 6 };
    }
    this.mesh = {
      box: mesh(cube()), plane: null, sphere: mesh(sphere(12, 20)),
      cylinder: mesh(tube(20, 1, true)), rod: mesh(tube(8, 1, false)), cone: mesh(tube(14, 0, true)),
    };
    this.mesh.plane = this.mesh.box;
    gl.enable(gl.DEPTH_TEST);
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
    void self;
  };

  /** Scene extents, unit sizes and label elements. */
  Viewer.prototype.layout = function () {
    var d = this.data, min = [1e9, 1e9, 1e9], max = [-1e9, -1e9, -1e9];
    this.byId = {};
    var self = this;
    d.nodes.forEach(function (n) {
      if (n.shape === "plane") n.size = [n.size[0], Math.min(n.size[1], 0.05), n.size[2]];
      self.byId[n.id] = n;
      for (var i = 0; i < 3; i++) {
        min[i] = Math.min(min[i], n.position[i] - n.size[i] / 2);
        max[i] = Math.max(max[i], n.position[i] + n.size[i] / 2);
      }
    });
    d.layers.forEach(function (l) { min[1] = Math.min(min[1], l.y); max[1] = Math.max(max[1], l.y); });
    this.min = min;
    this.max = max;
    this.center = scale(add(min, max), 0.5);
    this.radius = Math.max(len(sub(max, min)) / 2, 1);
    this.unit = this.radius / 20;
    this.edges = d.edges.filter(function (e) { return self.byId[e.from] && self.byId[e.to]; });

    this.labels.innerHTML = "";
    function label(cls, text, onClick) {
      var el = document.createElement("div");
      el.className = "scene-label " + cls;
      el.textContent = text;
      if (onClick) el.addEventListener("click", function (ev) { ev.stopPropagation(); onClick(); });
      self.labels.appendChild(el);
      return el;
    }
    d.nodes.forEach(function (n) { n.el = label("node", n.label, function () { self.select(n); }); });
    this.edges.forEach(function (e) { if (e.label) e.el = label("edge", e.label, e.info ? function () { self.select(e); } : null); });
    d.layers.forEach(function (l) { l.el = label("layer", l.label, null); });
  };

  Viewer.prototype.reset = function () {
    var c = this.data.camera;
    this.target = c && c.target ? c.target.slice() : this.center.slice();
    if (c) {
      var off = sub(c.position, this.target);
      this.dist = len(off);
      this.yaw = Math.atan2(off[0], off[2]);
      this.pitch = Math.asin(Math.max(-1, Math.min(1, off[1] / (this.dist || 1))));
    } else {
      this.dist = this.radius * 2.3;
      this.yaw = -0.6;
      this.pitch = 0.5;
    }
  };

  Viewer.prototype.eye = function () {
    var cp = Math.cos(this.pitch);
    return add(this.target, [Math.sin(this.yaw) * cp * this.dist, Math.sin(this.pitch) * this.dist, Math.cos(this.yaw) * cp * this.dist]);
  };

  Viewer.prototype.bind = function () {
    var self = this, c = this.canvas, drag = null;
    c.addEventListener("contextmenu", function (ev) { ev.preventDefault(); });
    c.addEventListener("pointerdown", function (ev) {
      drag = { x: ev.clientX, y: ev.clientY, moved: 0, pan: ev.button === 2 || ev.shiftKey };
      c.setPointerCapture(ev.pointerId);
    });
    c.addEventListener("pointermove", function (ev) {
      if (!drag) { self.hover = self.pick(ev); c.style.cursor = self.hover ? "pointer" : "grab"; return; }
      var dx = ev.clientX - drag.x, dy = ev.clientY - drag.y;
      drag.x = ev.clientX; drag.y = ev.clientY; drag.moved += Math.abs(dx) + Math.abs(dy);
      if (drag.pan) {
        var eye = self.eye(), f = norm(sub(self.target, eye)), r = norm(cross(f, [0, 1, 0])), u = cross(r, f);
        var k = self.dist * 0.0016;
        self.target = add(self.target, add(scale(r, -dx * k), scale(u, dy * k)));
      } else {
        self.yaw -= dx * 0.008;
        self.pitch = Math.max(-1.45, Math.min(1.45, self.pitch + dy * 0.008));
      }
    });
    c.addEventListener("pointerup", function (ev) {
      if (drag && drag.moved < 4) self.select(self.pick(ev));
      drag = null;
    });
    c.addEventListener("dblclick", function (ev) {
      var hit = self.pick(ev);
      if (hit && hit.position) { self.target = hit.position.slice(); self.dist = Math.max(self.radius * 0.6, len(hit.size) * 3); }
    });
    c.addEventListener("wheel", function (ev) {
      ev.preventDefault();
      self.dist = Math.max(self.radius * 0.15, Math.min(self.radius * 12, self.dist * Math.exp(ev.deltaY * 0.0012)));
    }, { passive: false });
    this.root.querySelectorAll("[data-act]").forEach(function (b) {
      b.addEventListener("click", function () {
        var act = b.getAttribute("data-act");
        if (act === "reset") self.reset();
        if (act === "flow") { self.flow = !self.flow; b.classList.toggle("on", self.flow); }
        if (act === "spin") { self.spin = !self.spin; b.classList.toggle("on", self.spin); }
      });
    });
    if ("IntersectionObserver" in window) {
      new IntersectionObserver(function (es) { self.visible = es[0].isIntersecting; if (self.visible) self.loop(); }).observe(this.root);
    } else { this.visible = true; this.loop(); }
  };

  /** The node under the pointer (ray against node boxes), or null. */
  Viewer.prototype.pick = function (ev) {
    var rect = this.canvas.getBoundingClientRect();
    if (!rect.width || !rect.height) return null;
    var x = ((ev.clientX - rect.left) / rect.width) * 2 - 1, y = 1 - ((ev.clientY - rect.top) / rect.height) * 2;
    var eye = this.eye(), f = norm(sub(this.target, eye)), r = norm(cross(f, [0, 1, 0])), u = cross(r, f);
    var t = Math.tan(this.fov / 2), dir = norm(add(f, add(scale(r, x * t * (rect.width / rect.height)), scale(u, y * t))));
    var best = null, bestT = Infinity;
    var solid = this.data.nodes.filter(function (n) { return n.opacity >= 0.5; });
    var candidates = solid.concat(this.data.nodes.filter(function (n) { return n.opacity < 0.5; }));
    candidates.forEach(function (n) {
      if (best && n.opacity < 0.5 && best.opacity >= 0.5) return;
      var t0 = -Infinity, t1 = Infinity;
      for (var i = 0; i < 3; i++) {
        var lo = n.position[i] - n.size[i] / 2, hi = n.position[i] + n.size[i] / 2;
        if (Math.abs(dir[i]) < 1e-9) { if (eye[i] < lo || eye[i] > hi) return; continue; }
        var a = (lo - eye[i]) / dir[i], b = (hi - eye[i]) / dir[i];
        t0 = Math.max(t0, Math.min(a, b));
        t1 = Math.min(t1, Math.max(a, b));
      }
      if (t1 >= t0 && t1 > 0 && t0 < bestT) { bestT = t0; best = n; }
    });
    return best;
  };

  Viewer.prototype.select = function (item) {
    this.selected = item || null;
    if (!item || !item.info) { this.infoBox.classList.remove("open"); this.infoBox.innerHTML = ""; return; }
    this.infoBox.innerHTML = item.info;
    this.infoBox.classList.add("open");
  };

  Viewer.prototype.loop = function () {
    if (this.running) return;
    this.running = true;
    var self = this, last = performance.now();
    function frame(now) {
      if (!self.visible) { self.running = false; return; }
      var dt = Math.min(0.1, (now - last) / 1000);
      last = now;
      if (self.spin) self.yaw += dt * 0.25;
      self.draw(now / 1000);
      requestAnimationFrame(frame);
    }
    requestAnimationFrame(frame);
  };

  Viewer.prototype.draw = function (time) {
    var gl = this.gl, c = this.canvas, L = this.loc;
    var w = c.clientWidth, h = c.clientHeight, dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (!w || !h) return;
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) { c.width = Math.round(w * dpr); c.height = Math.round(h * dpr); }
    gl.viewport(0, 0, c.width, c.height);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);

    var eye = this.eye();
    var vp = mul(perspective(this.fov, w / h, this.radius * 0.02, this.radius * 40), lookAt(eye, this.target, [0, 1, 0]));
    this.vp = vp;
    gl.uniformMatrix4fv(L.VP, false, vp);
    gl.uniform3fv(L.L, norm([0.45, 1, 0.6]));
    gl.uniform3fv(L.V, norm(sub(eye, this.target)));

    var self = this, sel = this.selected, hov = this.hover;
    var related = function (n) {
      if (!sel || !sel.position) return true;
      if (n === sel) return true;
      return self.edges.some(function (e) { return (e.from === sel.id && e.to === n.id) || (e.to === sel.id && e.from === n.id); });
    };
    var drawMesh = function (m, model, color, alpha, glow) {
      gl.bindBuffer(gl.ARRAY_BUFFER, m.buf);
      gl.enableVertexAttribArray(L.p);
      gl.vertexAttribPointer(L.p, 3, gl.FLOAT, false, 24, 0);
      gl.enableVertexAttribArray(L.n);
      gl.vertexAttribPointer(L.n, 3, gl.FLOAT, false, 24, 12);
      gl.uniformMatrix4fv(L.M, false, model);
      gl.uniform3fv(L.C, color);
      gl.uniform1f(L.A, alpha);
      gl.uniform1f(L.E, glow);
      gl.drawArrays(gl.TRIANGLES, 0, m.count);
    };

    // Nodes: opaque ones first; translucent ones (ranges, volumes) after everything else.
    gl.depthMask(true);
    var drawNode = function (n) {
      var s = n.size, m = self.mesh[n.shape] || self.mesh.box;
      var model = n.shape === "cylinder"
        ? basis([s[0] / 2, 0, 0], [0, s[1], 0], [0, 0, s[2] / 2], [n.position[0], n.position[1] - s[1] / 2, n.position[2]])
        : basis([s[0], 0, 0], [0, s[1], 0], [0, 0, s[2]], n.position);
      var dim = related(n) ? 1 : 0.35;
      drawMesh(m, model, rgb(n.color), n.opacity * dim, n === sel ? 1 : n === hov ? 0.6 : 0);
    };
    this.data.nodes.forEach(function (n) { if (n.opacity >= 1) drawNode(n); });

    // Edges: a rod (dashed: pieces), an arrow head at the target's surface, and flow particles.
    var u = this.unit;
    this.edges.forEach(function (e) {
      var a = self.byId[e.from], b = self.byId[e.to];
      var d = sub(b.position, a.position), L0 = len(d);
      if (L0 < 1e-6) return;
      var dir = scale(d, 1 / L0);
      var exitA = surface(a, dir), exitB = surface(b, scale(dir, -1));
      var p0 = add(a.position, scale(dir, exitA)), p1 = add(b.position, scale(dir, -exitB));
      var span = len(sub(p1, p0));
      if (span <= 0) return;
      var x = norm(Math.abs(dir[1]) > 0.9 ? cross(dir, [1, 0, 0]) : cross(dir, [0, 1, 0])), z = cross(x, dir);
      var on = !sel || !sel.position || e.from === sel.id || e.to === sel.id || e === sel;
      var col = rgb(e.color), alpha = on ? 1 : 0.25, glow = e === sel ? 1 : 0;
      var head = Math.min(u * 0.7, span * 0.4), body = span - head, r = u * 0.07;
      var rod = function (from, length) { drawMesh(self.mesh.rod, basis(scale(x, r), scale(dir, length), scale(z, r), from), col, alpha, glow); };
      if (e.dashed) {
        var step = u * 0.45;
        for (var t = 0; t < body; t += step * 2) rod(add(p0, scale(dir, t)), Math.min(step, body - t));
      } else rod(p0, body);
      drawMesh(self.mesh.cone, basis(scale(x, u * 0.22), scale(dir, head), scale(z, u * 0.22), add(p0, scale(dir, body))), col, alpha, glow);
      if (self.flow && on) {
        for (var k = 0; k < 3; k++) {
          var f = ((time * 0.35 * (self.radius / Math.max(span, 1e-3)) * 0.18 + k / 3) % 1);
          var q = add(p0, scale(dir, f * body)), pr = u * 0.16;
          drawMesh(self.mesh.sphere, basis([pr, 0, 0], [0, pr, 0], [0, 0, pr], q), col, 0.9, 0.5);
        }
      }
      e.mid = add(p0, scale(dir, span / 2));
    });

    // Layers: translucent planes under everything else, drawn last without depth writes.
    gl.depthMask(false);
    var pad = u * 3;
    this.data.layers.forEach(function (l) {
      var sx = self.max[0] - self.min[0] + pad * 2, sz = self.max[2] - self.min[2] + pad * 2;
      var center = [(self.min[0] + self.max[0]) / 2, l.y, (self.min[2] + self.max[2]) / 2];
      drawMesh(self.mesh.box, basis([sx, 0, 0], [0, u * 0.02, 0], [0, 0, sz], center), rgb(l.color), 0.13, 0);
      l.anchor = [self.min[0] - pad, l.y, self.max[2] + pad];
    });
    this.data.nodes.forEach(function (n) { if (n.opacity < 1) drawNode(n); });
    gl.depthMask(true);

    this.placeLabels(w, h);
  };

  /** Distance from a node's centre to its surface along [dir]. */
  function surface(n, dir) {
    if (n.shape === "sphere") return Math.min(n.size[0], n.size[1], n.size[2]) / 2;
    var t = Infinity;
    for (var i = 0; i < 3; i++) if (Math.abs(dir[i]) > 1e-9) t = Math.min(t, n.size[i] / 2 / Math.abs(dir[i]));
    return t;
  }

  Viewer.prototype.placeLabels = function (w, h) {
    var vp = this.vp, self = this;
    function put(el, p, lift) {
      if (!el || !p) return;
      var x = vp[0] * p[0] + vp[4] * p[1] + vp[8] * p[2] + vp[12];
      var y = vp[1] * p[0] + vp[5] * p[1] + vp[9] * p[2] + vp[13];
      var cw = vp[3] * p[0] + vp[7] * p[1] + vp[11] * p[2] + vp[15];
      if (cw <= 0) { el.style.display = "none"; return; }
      el.style.display = "";
      var sx = (x / cw * 0.5 + 0.5) * w, sy = (1 - (y / cw * 0.5 + 0.5)) * h;
      el.style.transform = "translate(" + Math.round(sx) + "px," + Math.round(sy) + "px) translate(-50%," + lift + ")";
      el.style.zIndex = String(1000 - Math.round(cw * 10 / self.radius));
    }
    var sel = this.selected;
    this.data.nodes.forEach(function (n) {
      put(n.el, [n.position[0], n.position[1] + n.size[1] / 2, n.position[2]], "-120%");
      n.el.classList.toggle("selected", n === sel);
    });
    this.edges.forEach(function (e) { put(e.el, e.mid, "-50%"); if (e.el) e.el.classList.toggle("selected", e === sel); });
    this.data.layers.forEach(function (l) { put(l.el, l.anchor, "0"); });
  };

  // ==== Demo: GLSL materials on built-in meshes, for showing what a graphics feature does ====
  //
  // An object is drawn once per entry of its `passes`; pass 0 of every object first, then pass 1,
  // and so on, so a later pass can test against the depth of everything drawn before (X-ray:
  // depthTest "greater"). Shaders are GLSL ES 1.0 bodies; the declarations below are prepended.

  /** Triangles with position, normal and uv (8 floats per vertex), wound counter-clockwise outside. */
  function emit(out, a, b, c) {
    var e1 = sub(b.p, a.p), e2 = sub(c.p, a.p), g = cross(e1, e2);
    var n = add(add(a.n, b.n), c.n);
    if (dot(g, n) < 0) { var t = b; b = c; c = t; }
    [a, b, c].forEach(function (v) { out.push(v.p[0], v.p[1], v.p[2], v.n[0], v.n[1], v.n[2], v.uv[0], v.uv[1]); });
  }
  /** A parametric surface sampled on a nu × nv grid; f(u, v) returns { p, n }. */
  function grid(out, nu, nv, f) {
    var pt = function (i, j) { var r = f(i / nu, j / nv); r.uv = [i / nu, j / nv]; return r; };
    for (var i = 0; i < nu; i++) for (var j = 0; j < nv; j++) {
      var a = pt(i, j), b = pt(i, j + 1), c = pt(i + 1, j + 1), d = pt(i + 1, j);
      if (len(cross(sub(d.p, a.p), sub(c.p, a.p))) > 1e-10) emit(out, a, d, c);
      if (len(cross(sub(c.p, a.p), sub(b.p, a.p))) > 1e-10) emit(out, a, c, b);
    }
  }
  function disc(out, y, r, segs, up) {
    var n = [0, up ? 1 : -1, 0];
    for (var s = 0; s < segs; s++) {
      var a0 = 2 * Math.PI * s / segs, a1 = 2 * Math.PI * (s + 1) / segs;
      var v = function (a) { return { p: [Math.cos(a) * r, y, Math.sin(a) * r], n: n, uv: [0.5 + Math.cos(a) / 2, 0.5 + Math.sin(a) / 2] }; };
      emit(out, { p: [0, y, 0], n: n, uv: [0.5, 0.5] }, v(a0), v(a1));
    }
  }
  var MESHES = {
    plane: function (o) { grid(o, 32, 32, function (u, v) { return { p: [u - 0.5, 0, v - 0.5], n: [0, 1, 0] }; }); },
    quad: function (o) { grid(o, 1, 1, function (u, v) { return { p: [u - 0.5, v - 0.5, 0], n: [0, 0, 1] }; }); },
    cube: function (o) {
      [[0, 1, 2, 1], [0, 1, 2, -1], [1, 2, 0, 1], [1, 2, 0, -1], [2, 0, 1, 1], [2, 0, 1, -1]].forEach(function (f) {
        grid(o, 1, 1, function (u, v) {
          var p = [0, 0, 0], n = [0, 0, 0];
          p[f[0]] = 0.5 * f[3]; p[f[1]] = u - 0.5; p[f[2]] = v - 0.5; n[f[0]] = f[3];
          return { p: p, n: n };
        });
      });
    },
    sphere: function (o) {
      grid(o, 48, 32, function (u, v) {
        var th = v * Math.PI, ph = u * 2 * Math.PI, n = [Math.sin(th) * Math.cos(ph), Math.cos(th), Math.sin(th) * Math.sin(ph)];
        return { p: scale(n, 0.5), n: n };
      });
    },
    cylinder: function (o) {
      grid(o, 48, 1, function (u, v) {
        var ph = u * 2 * Math.PI, n = [Math.cos(ph), 0, Math.sin(ph)];
        return { p: [n[0] * 0.5, 0.5 - v, n[2] * 0.5], n: n };
      });
      disc(o, 0.5, 0.5, 48, true);
      disc(o, -0.5, 0.5, 48, false);
    },
    capsule: function (o) {
      grid(o, 48, 32, function (u, v) {
        var a = v * Math.PI, ph = u * 2 * Math.PI, n = [Math.sin(a) * Math.cos(ph), Math.cos(a), Math.sin(a) * Math.sin(ph)];
        return { p: add(scale(n, 0.25), [0, v <= 0.5 ? 0.25 : -0.25, 0]), n: n };
      });
    },
    torus: function (o) {
      grid(o, 64, 24, function (u, v) {
        var ph = u * 2 * Math.PI, th = v * 2 * Math.PI;
        var n = [Math.cos(th) * Math.cos(ph), Math.sin(th), Math.cos(th) * Math.sin(ph)];
        return { p: add([Math.cos(ph) * 0.35, 0, Math.sin(ph) * 0.35], scale(n, 0.15)), n: n };
      });
    },
  };

  var DEMO_COMMON = "precision highp float;\n" +
    "uniform mat4 uModel;uniform mat4 uView;uniform mat4 uProj;uniform vec3 uCameraPos;uniform vec3 uLightDir;\n" +
    "uniform vec3 uColor;uniform float uTime;uniform vec2 uResolution;\n" +
    "varying vec3 vWorldPos;varying vec3 vNormal;varying vec2 vUV;\n";
  var DEMO_VS_HEAD = "attribute vec3 aPosition;attribute vec3 aNormal;attribute vec2 aUV;\n";
  var DEMO_VS_DEFAULT = "void main(){vec4 w=uModel*vec4(aPosition,1.0);vWorldPos=w.xyz;" +
    "vNormal=normalize((uModel*vec4(aNormal,0.0)).xyz);vUV=aUV;gl_Position=uProj*uView*w;}";
  var DEMO_FS_HELPERS =
    "vec3 lit(vec3 base){vec3 n=normalize(vNormal);float d=max(dot(n,normalize(uLightDir)),0.0);" +
    "float r=pow(max(dot(reflect(-normalize(uLightDir),n),normalize(uCameraPos-vWorldPos)),0.0),24.0);return base*(0.32+0.68*d)+vec3(0.18*r);}\n" +
    "float fresnel(float power){return pow(1.0-max(dot(normalize(vNormal),normalize(uCameraPos-vWorldPos)),0.0),power);}\n" +
    "float bayer2(vec2 a){a=floor(a);return fract(dot(a,vec2(0.5,a.y*0.75)));}\n" +
    "float bayer4(vec2 a){return bayer2(0.5*a)*0.25+bayer2(a);}\n" +
    "float bayer8(vec2 a){return bayer4(0.5*a)*0.25+bayer2(a);}\n" +
    "float hash12(vec2 p){vec3 q=fract(vec3(p.xyx)*0.1031);q+=dot(q,q.yzx+33.33);return fract((q.x+q.y)*q.z);}\n";

  function modelMatrix(o) {
    var r = (o.rotation || [0, 0, 0]).map(function (d) { return d * Math.PI / 180; });
    var s = typeof o.scale === "number" ? [o.scale, o.scale, o.scale] : (o.scale || [1, 1, 1]);
    var cx = Math.cos(r[0]), sx = Math.sin(r[0]), cy = Math.cos(r[1]), sy = Math.sin(r[1]), cz = Math.cos(r[2]), sz = Math.sin(r[2]);
    var X = [1, 0, 0, 0, 0, cx, sx, 0, 0, -sx, cx, 0, 0, 0, 0, 1];
    var Y = [cy, 0, -sy, 0, 0, 1, 0, 0, sy, 0, cy, 0, 0, 0, 0, 1];
    var Z = [cz, sz, 0, 0, -sz, cz, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];
    var S = [s[0], 0, 0, 0, 0, s[1], 0, 0, 0, 0, s[2], 0, 0, 0, 0, 1];
    var m = mul(mul(mul(Y, X), Z), S);
    var p = o.position || [0, 0, 0];
    m[12] = p[0]; m[13] = p[1]; m[14] = p[2];
    return m;
  }

  function Demo(root, data) {
    this.root = root;
    this.data = data;
    this.canvas = root.querySelector("canvas");
    this.labels = root.querySelector(".scene-labels");
    this.errors = root.querySelector(".demo-errors");
    this.visible = false;
    this.playing = true;
    this.clock = 0;
    this.fov = (data.camera && data.camera.fov ? data.camera.fov : 45) * Math.PI / 180;
    var gl = this.canvas.getContext("webgl", { antialias: true, alpha: true, premultipliedAlpha: false });
    if (!gl) { root.innerHTML = "<div class=\"scene-fallback\">WebGL is not available, so this demo cannot run.</div>"; return; }
    this.gl = gl;
    this.values = {};
    var self = this;
    (data.params || []).forEach(function (p) {
      self.values[p.name] = p.type === "color" ? rgb(p.value) : p.type === "bool" ? (p.value ? 1 : 0) : p.value;
    });
    this.buildMeshes();
    this.buildPrograms();
    this.buildParams();
    this.fit();
    this.reset();
    this.bind();
  }

  Demo.prototype.buildMeshes = function () {
    var gl = this.gl, self = this;
    this.meshes = {};
    this.data.objects.forEach(function (o) {
      if (self.meshes[o.mesh]) return;
      var v = [];
      MESHES[o.mesh](v);
      var b = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, b);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(v), gl.STATIC_DRAW);
      self.meshes[o.mesh] = { buf: b, count: v.length / 8 };
    });
  };

  Demo.prototype.buildPrograms = function () {
    var gl = this.gl, self = this, errors = [];
    var decl = (this.data.params || []).map(function (p) { return "uniform " + (p.type === "color" ? "vec3 " : "float ") + p.name + ";"; }).join("\n") + "\n";
    // GLSL ES allows only ASCII, and some drivers reject anything else even in comments.
    var clean = function (src) { return src.replace(/\/\*[\s\S]*?\*\//g, " ").replace(/\/\/[^\n]*/g, "").replace(/[^\x09\x0a\x0d\x20-\x7e]/g, "?"); };
    function compile(type, src, what) {
      var s = gl.createShader(type);
      gl.shaderSource(s, clean(src));
      gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) errors.push(what + ":\n" + gl.getShaderInfoLog(s));
      return s;
    }
    this.programs = {};
    Object.keys(this.data.materials).forEach(function (name) {
      var m = self.data.materials[name];
      var vs = compile(gl.VERTEX_SHADER, DEMO_COMMON + decl + DEMO_VS_HEAD + (m.vertex || DEMO_VS_DEFAULT), "material \"" + name + "\" vertex shader");
      var fs = compile(gl.FRAGMENT_SHADER, DEMO_COMMON + decl + DEMO_FS_HELPERS + m.fragment, "material \"" + name + "\" fragment shader");
      var prog = gl.createProgram();
      gl.attachShader(prog, vs);
      gl.attachShader(prog, fs);
      gl.bindAttribLocation(prog, 0, "aPosition");
      gl.bindAttribLocation(prog, 1, "aNormal");
      gl.bindAttribLocation(prog, 2, "aUV");
      gl.linkProgram(prog);
      if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) { errors.push("material \"" + name + "\" link:\n" + gl.getProgramInfoLog(prog)); return; }
      var u = {};
      ["uModel", "uView", "uProj", "uCameraPos", "uLightDir", "uColor", "uTime", "uResolution"].concat((self.data.params || []).map(function (p) { return p.name; }))
        .forEach(function (n) { u[n] = gl.getUniformLocation(prog, n); });
      self.programs[name] = { prog: prog, u: u, m: m };
    });
    if (errors.length) {
      this.errors.textContent = "Shader errors (the demo draws what compiled):\n\n" + errors.join("\n\n");
      this.errors.hidden = false;
      errors.forEach(function (e) { console.error("[p4review demo] " + e); });
    }
  };

  Demo.prototype.buildParams = function () {
    var box = this.root.querySelector(".demo-params"), self = this;
    if (!box) return;
    (this.data.params || []).forEach(function (p) {
      var row = document.createElement("label");
      row.className = "demo-param";
      var name = document.createElement("span");
      name.textContent = p.label || p.name;
      row.appendChild(name);
      var input = document.createElement("input");
      if (p.type === "bool") {
        input.type = "checkbox";
        input.checked = !!p.value;
        input.addEventListener("change", function () { self.values[p.name] = input.checked ? 1 : 0; });
        row.appendChild(input);
      } else if (p.type === "color") {
        input.type = "color";
        input.value = p.value;
        input.addEventListener("input", function () { self.values[p.name] = rgb(input.value); });
        row.appendChild(input);
      } else {
        input.type = "range";
        input.min = p.min; input.max = p.max; input.step = p.step || (p.max - p.min) / 200; input.value = p.value;
        var out = document.createElement("output");
        var digits = p.step ? Math.max(0, Math.min(3, Math.ceil(-Math.log10(p.step) - 1e-9))) : (Math.abs(p.max - p.min) >= 20 ? 0 : 2);
        var show = function () { out.textContent = (+self.values[p.name]).toFixed(digits); };
        input.addEventListener("input", function () { p.animate = 0; self.values[p.name] = +input.value; show(); });
        p.input = input; p.show = show;
        row.appendChild(input);
        row.appendChild(out);
        show();
      }
      box.appendChild(row);
    });
  };

  Demo.prototype.fit = function () {
    var min = [1e9, 1e9, 1e9], max = [-1e9, -1e9, -1e9];
    this.data.objects.forEach(function (o) {
      var s = typeof o.scale === "number" ? [o.scale, o.scale, o.scale] : (o.scale || [1, 1, 1]), p = o.position || [0, 0, 0];
      var r = Math.max(s[0], s[1], s[2]) * 0.75;
      for (var i = 0; i < 3; i++) { min[i] = Math.min(min[i], p[i] - r); max[i] = Math.max(max[i], p[i] + r); }
    });
    this.center = scale(add(min, max), 0.5);
    this.radius = Math.max(len(sub(max, min)) / 2, 0.5);
    var self = this;
    this.labels.innerHTML = "";
    this.data.objects.forEach(function (o) {
      if (!o.label) return;
      var el = document.createElement("div");
      el.className = "scene-label node";
      el.textContent = o.label;
      self.labels.appendChild(el);
      o.el = el;
    });
  };

  Demo.prototype.reset = Viewer.prototype.reset;
  Demo.prototype.eye = Viewer.prototype.eye;

  Demo.prototype.bind = function () {
    var self = this, c = this.canvas, drag = null;
    c.addEventListener("contextmenu", function (ev) { ev.preventDefault(); });
    c.addEventListener("pointerdown", function (ev) { drag = { x: ev.clientX, y: ev.clientY, pan: ev.button === 2 || ev.shiftKey }; c.setPointerCapture(ev.pointerId); });
    c.addEventListener("pointermove", function (ev) {
      if (!drag) return;
      var dx = ev.clientX - drag.x, dy = ev.clientY - drag.y;
      drag.x = ev.clientX; drag.y = ev.clientY;
      if (drag.pan) {
        var eye = self.eye(), f = norm(sub(self.target, eye)), r = norm(cross(f, [0, 1, 0])), u = cross(r, f), k = self.dist * 0.0016;
        self.target = add(self.target, add(scale(r, -dx * k), scale(u, dy * k)));
      } else {
        self.yaw -= dx * 0.008;
        self.pitch = Math.max(-1.5, Math.min(1.5, self.pitch + dy * 0.008));
      }
    });
    c.addEventListener("pointerup", function () { drag = null; });
    c.addEventListener("wheel", function (ev) {
      ev.preventDefault();
      self.dist = Math.max(self.radius * 0.1, Math.min(self.radius * 12, self.dist * Math.exp(ev.deltaY * 0.0012)));
    }, { passive: false });
    this.root.querySelectorAll("[data-act]").forEach(function (b) {
      b.addEventListener("click", function () {
        var act = b.getAttribute("data-act");
        if (act === "reset") self.reset();
        if (act === "play") { self.playing = !self.playing; b.classList.toggle("on", self.playing); }
      });
    });
    if ("IntersectionObserver" in window) {
      new IntersectionObserver(function (es) { self.visible = es[0].isIntersecting; if (self.visible) self.loop(); }).observe(this.root);
    } else { this.visible = true; this.loop(); }
  };

  Demo.prototype.loop = function () {
    if (this.running) return;
    this.running = true;
    var self = this, last = performance.now();
    function frame(now) {
      if (!self.visible) { self.running = false; return; }
      var dt = Math.min(0.1, (now - last) / 1000);
      last = now;
      if (self.playing) {
        self.clock += dt;
        (self.data.params || []).forEach(function (p) {
          if (!p.animate || !p.input) return;
          var t = 0.5 - 0.5 * Math.cos(2 * Math.PI * self.clock / p.animate);
          self.values[p.name] = p.min + (p.max - p.min) * t;
          p.input.value = self.values[p.name];
          p.show();
        });
      }
      self.draw();
      requestAnimationFrame(frame);
    }
    requestAnimationFrame(frame);
  };

  var DEPTH = { less: "LESS", lequal: "LEQUAL", greater: "GREATER", gequal: "GEQUAL", equal: "EQUAL", always: "ALWAYS" };

  Demo.prototype.draw = function () {
    var gl = this.gl, c = this.canvas, self = this;
    var w = c.clientWidth, h = c.clientHeight, dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (!w || !h) return;
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) { c.width = Math.round(w * dpr); c.height = Math.round(h * dpr); }
    gl.viewport(0, 0, c.width, c.height);
    var bg = this.data.background ? rgb(this.data.background) : null;
    gl.clearColor(bg ? bg[0] : 0, bg ? bg[1] : 0, bg ? bg[2] : 0, bg ? 1 : 0);
    gl.depthMask(true);
    gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    gl.enable(gl.DEPTH_TEST);

    var eye = this.eye();
    var view = lookAt(eye, this.target, [0, 1, 0]);
    var proj = perspective(this.fov, w / h, this.radius * 0.01, this.radius * 50);
    this.vp = mul(proj, view);
    var passes = 0;
    this.data.objects.forEach(function (o) { passes = Math.max(passes, o.passes.length); });
    for (var k = 0; k < passes; k++) {
      this.data.objects.forEach(function (o) {
        var p = self.programs[o.passes[k]];
        if (!p) return;
        var m = p.m, u = p.u;
        gl.useProgram(p.prog);
        gl.depthFunc(gl[DEPTH[m.depthTest || "lequal"]]);
        gl.depthMask(m.depthWrite !== false);
        if (m.blend === "alpha") { gl.enable(gl.BLEND); gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA); }
        else if (m.blend === "additive") { gl.enable(gl.BLEND); gl.blendFunc(gl.SRC_ALPHA, gl.ONE); }
        else gl.disable(gl.BLEND);
        if (m.cull === "none") gl.disable(gl.CULL_FACE);
        else { gl.enable(gl.CULL_FACE); gl.cullFace(m.cull === "front" ? gl.FRONT : gl.BACK); }
        gl.uniformMatrix4fv(u.uModel, false, modelMatrix(o));
        gl.uniformMatrix4fv(u.uView, false, view);
        gl.uniformMatrix4fv(u.uProj, false, proj);
        gl.uniform3fv(u.uCameraPos, eye);
        gl.uniform3fv(u.uLightDir, norm(self.data.light || [0.5, 1, 0.35]));
        gl.uniform3fv(u.uColor, rgb(o.color || "#9ca3af"));
        gl.uniform1f(u.uTime, self.clock);
        gl.uniform2f(u.uResolution, c.width, c.height);
        (self.data.params || []).forEach(function (q) {
          if (!u[q.name]) return;
          if (q.type === "color") gl.uniform3fv(u[q.name], self.values[q.name]); else gl.uniform1f(u[q.name], self.values[q.name]);
        });
        var mesh = self.meshes[o.mesh];
        gl.bindBuffer(gl.ARRAY_BUFFER, mesh.buf);
        gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 3, gl.FLOAT, false, 32, 0);
        gl.enableVertexAttribArray(1); gl.vertexAttribPointer(1, 3, gl.FLOAT, false, 32, 12);
        gl.enableVertexAttribArray(2); gl.vertexAttribPointer(2, 2, gl.FLOAT, false, 32, 24);
        gl.drawArrays(gl.TRIANGLES, 0, mesh.count);
      });
    }
    gl.depthMask(true);
    gl.disable(gl.BLEND);
    var vp = this.vp;
    this.data.objects.forEach(function (o) {
      if (!o.el) return;
      var s = typeof o.scale === "number" ? o.scale : (o.scale || [1, 1, 1])[1], p = o.position || [0, 0, 0];
      var q = [p[0], p[1] + s * 0.55, p[2]];
      var x = vp[0] * q[0] + vp[4] * q[1] + vp[8] * q[2] + vp[12], y = vp[1] * q[0] + vp[5] * q[1] + vp[9] * q[2] + vp[13];
      var cw = vp[3] * q[0] + vp[7] * q[1] + vp[11] * q[2] + vp[15];
      if (cw <= 0) { o.el.style.display = "none"; return; }
      o.el.style.display = "";
      o.el.style.transform = "translate(" + Math.round((x / cw * 0.5 + 0.5) * w) + "px," + Math.round((1 - (y / cw * 0.5 + 0.5)) * h) + "px) translate(-50%,-120%)";
    });
  };

  function start() {
    document.querySelectorAll(".scene[data-scene]").forEach(function (root) {
      var src = document.getElementById("scene-data-" + root.getAttribute("data-scene"));
      if (!src) return;
      try { new Viewer(root, JSON.parse(src.textContent)); } catch (err) {
        root.innerHTML = "<div class=\"scene-fallback\">The scene could not be shown: " + String(err && err.message || err).replace(/[<>&]/g, "") + "</div>";
      }
    });
    document.querySelectorAll(".demo[data-demo]").forEach(function (root) {
      var src = document.getElementById("demo-data-" + root.getAttribute("data-demo"));
      if (!src) return;
      try { new Demo(root, JSON.parse(src.textContent)); } catch (err) {
        root.innerHTML = "<div class=\"scene-fallback\">The demo could not be shown: " + String(err && err.message || err).replace(/[<>&]/g, "") + "</div>";
      }
    });
  }
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start); else start();
})();
