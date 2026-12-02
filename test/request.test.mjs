import test from 'node:test';
import assert from 'node:assert/strict';
import {request} from '../frontend/request.js';
const originalFetch=globalThis.fetch;
const pending=signal=>new Promise((resolve,reject)=>{if(signal.aborted)reject(new DOMException('aborted','AbortError'));else signal.addEventListener('abort',()=>reject(new DOMException('aborted','AbortError')),{once:true});});
test('API deadline interrupts both missing headers and a stalled response body',async()=>{
  try{
    globalThis.fetch=async(input,init)=>pending(init.signal);
    await assert.rejects(request('https://test.invalid',{},r=>r.json(),20),e=>e.name==='TimeoutError'&&e.retryable);
    globalThis.fetch=async(input,init)=>({json:()=>pending(init.signal)});
    await assert.rejects(request('https://test.invalid',{},r=>r.json(),20),e=>e.name==='TimeoutError'&&e.retryable);
  }finally{globalThis.fetch=originalFetch;}
});
test('cancelling a superseded media request stays cancellation instead of network failure',async()=>{
  try{
    const controller=new AbortController();
    globalThis.fetch=async(input,init)=>pending(init.signal);
    const value=request('https://test.invalid',{signal:controller.signal},r=>r.json(),1000);controller.abort();
    await assert.rejects(value,e=>e.name==='AbortError'&&!e.retryable);
  }finally{globalThis.fetch=originalFetch;}
});

test('a transient read failure retries once, while writes are never replayed',async()=>{
  try{
    let calls=0;
    globalThis.fetch=async()=>new Response(JSON.stringify({ok:true}),{status:++calls===1?503:200});
    const consume=async response=>{if(!response.ok){const e=new Error('temporary');e.retryable=true;throw e;}return response.json();};
    assert.deepEqual(await request('https://test.invalid',{method:'GET'},consume,1000),{ok:true});
    assert.equal(calls,2);
    calls=0;
    await assert.rejects(request('https://test.invalid',{method:'POST'},consume,1000),{message:'temporary'});
    assert.equal(calls,1);
  }finally{globalThis.fetch=originalFetch;}
});
