// MCP server for Flashback 3.0: JSON-RPC over stdin and stdout, passed on to the mod inside the game. No dependencies.

import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import readline from 'node:readline';
import { spawn } from 'node:child_process';
import { INSTRUCTIONS, TOOLS } from './tools.mjs';

const VERSION = '1.1.0';
const PROTOCOLS = ['2025-11-25', '2025-06-18', '2025-03-26', '2024-11-05'];
const BRIDGE_DIR = process.env.FLASHBACK_MCP_DIR || path.join(os.homedir(), '.flashback-mcp');
const INSTANCE = process.env.FLASHBACK_MCP_INSTANCE || '26.2 Flashback 3.0';
const LAUNCHER = process.env.FLASHBACK_MCP_LAUNCHER || path.join(process.env.LOCALAPPDATA || '', 'Programs', 'PrismLauncher', 'prismlauncher.exe');
// The longest the mod itself waits is a bit more than 4 minutes
const TIMEOUT = 6 * 60_000;

const sleep = millis => new Promise(resolve => setTimeout(resolve, millis));

// ---- The game ----

function isRunning(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch (e) {
    return e.code === 'EPERM';
  }
}

/** Every running game with the mod leaves a file with its port and token. Only the wanted instance counts. */
function findGame() {
  let files;
  try {
    files = fs.readdirSync(BRIDGE_DIR).filter(file => file.endsWith('.json'));
  } catch {
    return null;
  }
  const games = [];
  for (const file of files) {
    try {
      const game = JSON.parse(fs.readFileSync(path.join(BRIDGE_DIR, file), 'utf8'));
      const folders = path.normalize(game.gameDir).split(path.sep);
      if (isRunning(game.pid) && (process.env.FLASHBACK_MCP_DIR || folders.includes(INSTANCE))) {
        games.push(game);
      }
    } catch {
      // Being written or damaged
    }
  }
  return games.sort((a, b) => b.started - a.started)[0] ?? null;
}

function post(game, method, params, timeout = TIMEOUT) {
  return new Promise((resolve, reject) => {
    const body = Buffer.from(JSON.stringify({ method, params }));
    const request = http.request({
      host: '127.0.0.1', port: game.port, path: '/call', method: 'POST', timeout,
      headers: { Authorization: `Bearer ${game.token}`, 'Content-Type': 'application/json', 'Content-Length': body.length },
    }, response => {
      const chunks = [];
      response.on('data', chunk => chunks.push(chunk));
      response.on('error', reject);
      response.on('end', () => {
        try {
          if (response.statusCode !== 200) throw new Error(`The game answered with ${response.statusCode}`);
          const answer = JSON.parse(Buffer.concat(chunks).toString('utf8'));
          if (answer.error !== undefined) reject(new Error(answer.error));
          else resolve(answer.result);
        } catch (e) {
          reject(e);
        }
      });
    });
    request.on('timeout', () => request.destroy(new Error('The game didn\'t answer in time')));
    request.on('error', reject);
    request.end(body);
  });
}

async function call(method, params) {
  const game = findGame();
  if (!game) {
    throw new Error(`The game "${INSTANCE}" is not running (or the MCP mod is not in it). Use launch_game.`);
  }
  try {
    return await post(game, method, params);
  } catch (e) {
    if (['ECONNREFUSED', 'ECONNRESET', 'EPIPE'].includes(e.code)) {
      throw new Error('The connection to the game broke off, it was probably closed');
    }
    throw e;
  }
}

async function launchGame() {
  if (findGame()) {
    return { message: 'The game runs already', status: await call('status', {}) };
  }
  if (!fs.existsSync(LAUNCHER)) {
    throw new Error(`Prism Launcher is not at ${LAUNCHER}`);
  }
  spawn(LAUNCHER, ['--launch', INSTANCE], { detached: true, stdio: 'ignore' }).unref();
  const end = Date.now() + 4 * 60_000;
  while (Date.now() < end) {
    await sleep(1000);
    const game = findGame();
    if (!game) continue;
    try {
      const status = await post(game, 'status', {}, 20_000);
      if (status.screen) return { message: 'The game is running', status };
    } catch {
      // Still loading
    }
  }
  throw new Error('The game didn\'t start within 4 minutes. Prism Launcher may be waiting for something, for example a sign-in.');
}

// ---- MCP ----

const send = message => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...message }) + '\n');

async function callTool(params) {
  const tool = TOOLS.find(candidate => candidate.name === params?.name);
  if (!tool) {
    return { content: [{ type: 'text', text: `There is no tool ${params?.name}` }], isError: true };
  }
  const args = params.arguments ?? {};
  // Misspelled arguments would be ignored without a word otherwise
  const unknown = Object.keys(args).filter(name => !(name in tool.inputSchema.properties));
  const missing = tool.inputSchema.required.filter(name => args[name] === undefined || args[name] === null);
  try {
    if (unknown.length) throw new Error(`Unknown: ${unknown.join(', ')}. ${tool.name} takes: ${Object.keys(tool.inputSchema.properties).join(', ') || 'nothing'}`);
    if (missing.length) throw new Error(`Missing: ${missing.join(', ')}`);
    const result = tool.name === 'launch_game' ? await launchGame() : await call(tool.name, args);
    const content = [];
    if (result && typeof result === 'object' && result.image) {
      content.push({ type: 'image', ...result.image });
      delete result.image;
    }
    content.push({ type: 'text', text: typeof result === 'string' ? result : JSON.stringify(result) });
    return { content };
  } catch (e) {
    return { content: [{ type: 'text', text: e.message }], isError: true };
  }
}

async function handle(message) {
  if (message === null || typeof message !== 'object') return;
  const { id, method, params } = message;
  if (id === undefined || method === undefined) return; // Notifications and answers
  switch (method) {
    case 'initialize':
      send({
        id,
        result: {
          protocolVersion: PROTOCOLS.includes(params?.protocolVersion) ? params.protocolVersion : PROTOCOLS[0],
          capabilities: { tools: {} },
          serverInfo: { name: 'flashback', title: 'Flashback 3.0', version: VERSION },
          instructions: INSTRUCTIONS,
        },
      });
      break;
    case 'ping':
      send({ id, result: {} });
      break;
    case 'tools/list':
      send({ id, result: { tools: TOOLS } });
      break;
    case 'tools/call':
      send({ id, result: await callTool(params) });
      break;
    default:
      send({ id, error: { code: -32601, message: `Unknown method ${method}` } });
  }
}

let open = 0;
let ended = false;
const maybeExit = () => { if (ended && open === 0) process.exit(0); };

readline.createInterface({ input: process.stdin }).on('line', line => {
  if (!line.trim()) return;
  let message;
  try {
    message = JSON.parse(line);
  } catch {
    send({ id: null, error: { code: -32700, message: 'Not JSON' } });
    return;
  }
  open++;
  handle(message)
    .catch(e => { if (message?.id !== undefined) send({ id: message.id, error: { code: -32603, message: e.message } }); })
    .finally(() => { open--; maybeExit(); });
}).on('close', () => { ended = true; maybeExit(); });
