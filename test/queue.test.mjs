import test from 'node:test';
import assert from 'node:assert/strict';
import {startQueue, nextQueue, reorderQueue, reconcileQueue} from '../frontend/queue.js';
test('library refresh skips removed upcoming files while preserving the playing file', () => {
  let queue=startQueue(['a','b','c'],'a',false);
  queue=reconcileQueue(queue,new Set(['a','c']));
  assert.deepEqual(queue.order,['a','c']);
  assert.equal(nextQueue(queue,false,false).order[1],'c');
  queue=reconcileQueue(queue,new Set());
  assert.equal(queue.order[queue.index],'a');
  assert.equal(nextQueue(queue,true,true),null);
});
test('shuffle and repeat retain each file once per round over 2000 transitions', () => {
  const ids=['a','b','c','d','e'];let queue=startQueue(ids,'c',true);
  for(let i=0;i<2000;i++){
    const current=queue.order[queue.index];
    queue=reorderQueue(queue,i%2===0);
    assert.equal(queue.order[queue.index],current);
    assert.deepEqual(queue.order.toSorted(),ids);
    const last=queue.index===queue.order.length-1;
    const next=nextQueue(queue,true,true);
    if(last)assert.notEqual(next.order[0],current);
    queue=next;
  }
});
