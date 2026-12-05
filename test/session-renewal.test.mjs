import test from 'node:test';
import assert from 'node:assert/strict';
import {SessionRenewal,sessionExpiry} from '../frontend/session-renewal.js';
const jwt=expires=>['test',Buffer.from(JSON.stringify({exp:expires/1000})).toString('base64url'),'test'].join('.');
test('active playback can renew across a simulated full day without extending expired sessions',async()=>{
  let now=Date.now(),calls=0,token=jwt(now+8*3600000);
  const renewal=new SessionRenewal(async()=>{calls++;return jwt(now+8*3600000);},()=>now);
  for(let hour=0;hour<25;hour++){
    token=await renewal.ensure(token)||token;
    assert.ok(sessionExpiry(token)>now);
    now+=3600000;
  }
  assert.equal(calls,4);
  assert.equal(await renewal.ensure(jwt(now-1000)),null);
  assert.equal(calls,4);
  assert.equal(sessionExpiry('invalid'),0);
});
test('concurrent renewal calls share one request',async()=>{
  const now=Date.now();let calls=0,finish;
  const renewal=new SessionRenewal(()=>{calls++;return new Promise(resolve=>{finish=resolve;});},()=>now);
  const token=jwt(now+60000),a=renewal.ensure(token),b=renewal.ensure(token);
  finish('renewed');assert.deepEqual(await Promise.all([a,b]),['renewed','renewed']);assert.equal(calls,1);
});
