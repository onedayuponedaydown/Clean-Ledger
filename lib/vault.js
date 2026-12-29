'use strict';
const Vault = (() => {
  const utf8 = new TextEncoder();
  const random = n => crypto.getRandomValues(new Uint8Array(n));
  function encode(bytes) {
    let text = '';
    for (let i=0; i<bytes.length; i+=8192) text += String.fromCharCode(...bytes.subarray(i,i+8192));
    return btoa(text);
  }
  const decode = text => Uint8Array.from(atob(text), c => c.charCodeAt(0));
  const native = window.Capacitor?.Plugins?.AutoLedger;
  const slot = 'ledger.v1';
  let key, salt, last, queue = Promise.resolve();
  async function derive(password, salt) {
    if (salt.length !== 16) throw Error('盐值无效');
    const material = await crypto.subtle.importKey('raw', utf8.encode(password), 'PBKDF2', false, ['deriveKey']);
    return crypto.subtle.deriveKey({name:'PBKDF2',hash:'SHA-256',iterations:600000,salt},
      material,{name:'AES-GCM',length:256},false,['encrypt','decrypt']);
  }
  async function seal(text, key, salt, format) {
    const iv = random(12);
    const data = await crypto.subtle.encrypt({name:'AES-GCM',iv,additionalData:utf8.encode(format)},key,utf8.encode(text));
    return JSON.stringify({format,salt:encode(salt),iv:encode(iv),data:encode(new Uint8Array(data))});
  }
  async function open(obj, key, format) {
    const iv = decode(obj.iv);
    if (obj.format !== format || iv.length !== 12) throw Error('格式错误');
    const data = await crypto.subtle.decrypt({name:'AES-GCM',iv,additionalData:utf8.encode(format)},key,decode(obj.data));
    return new TextDecoder().decode(data);
  }

  function ask(title, create=false) {
    return new Promise(resolve => {
      const form = document.querySelector('#passwordForm');
      form.reset();
      form.querySelector('h3').textContent = title;
      form.repeatPassword.hidden = !create;
      form.repeatPassword.required = create;
      form.password.minLength = create ? 12 : 1;
      form.password.autocomplete = create ? 'new-password' : 'current-password';
      form.querySelector('small').textContent = create ? '至少 12 个字符。请妥善保存密码，遗失后无法找回。' : '密码只在本机使用。';
      form.parentElement.hidden = false;
      function finish(value) {
        form.reset();
        form.parentElement.hidden = true;
        form.onsubmit = form.cancelButton.onclick = null;
        resolve(value);
      }
      form.repeatPassword.setCustomValidity('');
      form.repeatPassword.oninput = form.password.oninput = () => form.repeatPassword.setCustomValidity('');
      form.onsubmit = event => {
        event.preventDefault();
        if (create && form.repeatPassword.value !== form.password.value) {
          form.repeatPassword.setCustomValidity('两次输入的密码不一致');
          form.reportValidity();
          return;
        }
        finish(form.password.value);
      };
      form.cancelButton.onclick = () => finish(null);
      form.password.focus();
    });
  }

  async function readNative() {
    while (true) {
      const state = await native.loadLedger();
      if (!state.locked) return state.data;
      await new Promise(resolve => setTimeout(resolve, 500));
    }
  }

  async function load() {
    if (!crypto.subtle) throw Error('请使用 HTTPS 或本机 localhost 打开');
    if (window.Capacitor?.isNativePlatform?.() && !native) throw Error('安全插件不可用');
    if (native) return readNative();
    last = localStorage.getItem(slot);
    const saved = last === null ? null : JSON.parse(last);
    if (last !== null && !saved?.salt) throw Error('账本损坏');
    const password = await ask(saved ? '解锁本机账本' : '设置本机账本密码', !saved);
    if (!password) throw Error('账本已锁定');
    salt = saved ? decode(saved.salt) : random(16);
    key = await derive(password, salt);
    return saved ? open(saved, key, slot) : '';
  }

  function save(text) {
    const work = queue.then(async () => {
      if (native) return native.saveLedger({data:text});
      const encrypted = await seal(text,key,salt,slot);
      if (localStorage.getItem(slot) !== last) throw Error('其他页面已修改账本');
      localStorage.setItem(slot,encrypted);
      last = encrypted;
    });
    queue = work.catch(() => {});
    return work;
  }
  async function verify(text) {
    const actual = native ? await readNative() : await open(JSON.parse(localStorage.getItem(slot)),key,slot);
    if (actual !== text) throw Error('加密迁移校验失败');
  }
  async function backup(text) {
    const password = await ask('设置备份密码',true);
    if (!password) return null;
    const salt = random(16);
    return seal(text,await derive(password,salt),salt,'ledger.backup.v1');
  }
  async function restore(obj) {
    if (!obj.format && !obj.salt && !obj.iv && !obj.data) return obj;
    if (obj.format !== 'ledger.backup.v1') throw Error('备份版本不支持');
    const password = await ask('输入备份密码');
    if (!password) return null;
    return JSON.parse(await open(obj,await derive(password,decode(obj.salt)),obj.format));
  }
  async function download(data,csv=false,picker=false) {
    if (native) return native.exportFile({data,csv,picker});
    const a=document.createElement('a');
    a.href=URL.createObjectURL(new Blob([data],{type:csv?'text/csv;charset=utf-8':'application/json'}));
    a.download=(csv?'账单流水_':'清爽记账_加密备份_')+new Date().toISOString().slice(0,10)+(csv?'.csv':'.json');
    a.click();
    setTimeout(()=>URL.revokeObjectURL(a.href),10000);
  }
  return {load,save,verify,backup,restore,download};
})();
