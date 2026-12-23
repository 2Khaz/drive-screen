import test from 'node:test';
import assert from 'node:assert/strict';
import { captureNativePair, nativePair, clearNativePair, parseNativePair } from '../frontend/native-pair.js';

test('native pairing preserves a bounded approval request across login without exporting a session', () => {
  const ticket='t'.repeat(43),challenge='c'.repeat(43);
  const data=new Map();globalThis.sessionStorage={getItem:key=>data.get(key)||null,setItem:(key,value)=>data.set(key,value),removeItem:key=>data.delete(key)};
  globalThis.location={hash:`#native=${ticket}&challenge=${challenge}&resume=keep`,pathname:'/drive-screen/',search:''};
  let target;globalThis.history={replaceState:(state,title,url)=>target=url};
  captureNativePair();assert.deepEqual(nativePair(),{ticket,challenge});
  assert.equal(target,'/drive-screen/#resume=keep');
  assert.ok(!JSON.stringify([...data.values()]).includes('session'));
  location.hash='#ticket=browser-login-ticket';captureNativePair();assert.deepEqual(nativePair(),{ticket,challenge});
  clearNativePair();assert.equal(nativePair(),null);
  assert.equal(parseNativePair('bad',challenge),null);
  data.set('drive-screen-native-pair',JSON.stringify({ticket,challenge,expires:1}));assert.equal(nativePair(),null);
});
