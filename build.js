'use strict';
/* node build.js -> cratehop.user.js (one file, no dependencies, nothing loaded at run time) */
const fs = require('fs'), path = require('path');
const VERSION = '1.0.0', order = ['parse-export', 'source', 'ytm', 'matcher', 'pairing', 'runner', 'engine', 'app'];
const head = `// ==UserScript==
// @name         Cratehop
// @namespace    cratehop
// @version      ${VERSION}
// @description  Brings your Spotify playlists into YouTube Music. Only adds songs, never removes yours.
// @match        https://music.youtube.com/*
// @run-at       document-idle
// @inject-into  auto
// @noframes
// @grant        none
// ==/UserScript==
`;
const mods = order.map(n => `defs[${JSON.stringify('./' + n + '.js')}] = function (module, exports, require) {\n${fs.readFileSync(path.join(__dirname, 'src', n + '.js'), 'utf8')}\n};`);
fs.writeFileSync(path.join(__dirname, 'cratehop.user.js'), `${head}(function () {\nconst defs = {}, cache = {};\nfunction load(n) { if (!cache[n]) { const m = cache[n] = { exports: {} }; defs[n](m, m.exports, load); } return cache[n].exports; }\n${mods.join('\n')}\nload('./app.js');\n})();\n`);
