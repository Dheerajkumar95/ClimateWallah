import {test} from 'node:test';
import assert from 'node:assert/strict';
import {apiError,sessionWrite} from '../src/lib/errors.mjs';
test('writes use the existing session token fallback',()=>{
  for(const path of ['/team','/team/uid/block','/collaboration/p/correction/w','/workspace/notifications/read-all'])
    assert.equal(sessionWrite(path),true);
  for(const path of ['/teamwork','/professional/register','/auth/login','https://example.org/team'])
    assert.equal(sessionWrite(path),false);
});
test('validation omits raw inputs, objects and server internals',()=>{
  assert.equal(apiError([{loc:['body','work_email'],msg:'Required',input:'private'}]),'work email — Required');
  assert.doesNotMatch(apiError([{input:'private'}]),/private/);
  assert.match(apiError({isAxiosError:true}),/network/);
  assert.match(apiError({response:{status:401}}),/Sign in/);
  assert.doesNotMatch(apiError({response:{status:500,data:{detail:'secret'}}}),/secret/);
  assert.equal(apiError({response:{status:409,data:{detail:'Refresh first'}}}),'Refresh first');
});
