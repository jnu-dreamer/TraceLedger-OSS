import test from 'node:test'
import assert from 'node:assert/strict'
import {filterBills,defaultFilters} from '../src/filters.ts'
const bill=(id,amount,day,kind='EXPENSE',confirmed=true)=>({
  id:String(id),amount,date:new Date(2026,11,day),merchant:'食堂',category:'餐饮',kind,confirmed
})
const rows=[bill(1,500n,1),bill(2,500n,8),bill(3,500n,8),bill(4,0n,9,'TRANSFER'),bill(5,800n,12,'REFUND',false)]
const query=(patch,list=rows)=>filterBills(list,{...defaultFilters,...patch})
test('金额升降序按全量结果排序，同额先看最新记录，再按编号排序',()=>{
  assert.deepEqual(query({sort:'desc'}).items.map(t=>t.id),['5','3','2','1','4'])
  assert.deepEqual(query({sort:'asc'}).items.map(t=>t.id),['4','3','2','1','5'])
  assert.deepEqual(query({sort:'oldest'}).items.map(t=>t.id),['1','2','3','4','5'])
  assert.equal(rows[0].id,'1')
})
test('类型、分类、状态、金额和关键词组合，包含边界和零元',()=>{
  assert.equal(query({low:'5',high:'5.00',kind:'EXPENSE',category:'餐饮',status:'confirmed',query:' 食堂 '}).items.length,3)
  assert.equal(query({high:'0'}).items[0].id,'4')
  assert.equal(query({status:'pending'}).items[0].id,'5')
  assert.equal(query({low:'90071992547409.93'},[bill(1,9007199254740992n,2),bill(2,9007199254740993n,2)]).items.length,1)
  for (const low of ['-1','1e9','0.001','92233720368547758.08'])assert.ok(query({low}).error)
  assert.ok(query({low:'9',high:'5'}).error)
})
