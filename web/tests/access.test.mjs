import test from 'node:test'
import assert from 'node:assert/strict'
import * as access from '../src/access.ts'

const code='x'.repeat(25)+'-_'
const host='ledger.example.org'
test('only a DNS name from the configured site produces an HTTPS invitation',()=>{
  assert.equal(access.inviteLink(host,code,'http://127.0.0.1:18660'),'https://'+host+'/#invite='+code)
  assert.equal(access.inviteLink(host,code,'https://'+host),'https://'+host+'/#invite='+code)
  for(const value of ['', 'localhost', '127.0.0.1','evil.test/x','a@b.test','a.b?x','host.test:8443','a..test']){
    assert.equal(access.inviteLink(value,code,'http://127.0.0.1:18660'),'')
  }
  assert.equal(access.inviteLink('other.test',code,'https://'+host),'')
  assert.equal(access.inviteLink(host,code+'&ticket=x','https://'+host),'')
})

test('entry accepts one unambiguous fragment, keeping admin and user tokens separate',()=>{
  const ticket='Z'.repeat(43)
  assert.deepEqual(access.parseEntry('#invite='+code),{kind:'invite',value:code})
  assert.deepEqual(access.parseEntry('#ticket='+ticket),{kind:'ticket',value:ticket})
  assert.deepEqual(access.parseEntry(''),{kind:'empty'})
  for(const raw of ['#invite=','?invite='+code,'#ticket='+code,'#invite='+ticket,
    '#invite='+code+'#','#invite='+code+'&ticket='+ticket,'#invite='+code+'&invite='+code]){
    assert.deepEqual(access.parseEntry(raw),{kind:'invalid'})
  }
})
