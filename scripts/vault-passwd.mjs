#!/usr/bin/env node
/** 改密码房间密码：node scripts/vault-passwd.mjs 新密码 */
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const CONFIG = path.join(ROOT, 'config', 'vault.json');
const pw = process.argv[2];
if (!pw) { console.error('用法：node scripts/vault-passwd.mjs <新密码>'); process.exit(2); }
const cfg = JSON.parse(fs.readFileSync(CONFIG, 'utf8'));
const backup = CONFIG + '.bak-' + new Date().toISOString().replace(/[:.]/g, '-');
fs.copyFileSync(CONFIG, backup);
const salt = crypto.randomBytes(16).toString('hex');
cfg.salt = salt;
cfg.passwordHash = crypto.scryptSync(pw, Buffer.from(salt, 'hex'), 32).toString('hex');
fs.writeFileSync(CONFIG, JSON.stringify(cfg, null, 2) + '\n');
console.log('密码已更新。备份：' + backup);
console.log('注意：已登录的会话仍有效到过期；要立刻让所有人重新输密码，重启客厅（内存会话清空）。');
