/**
 * 从已发布标签和工作树提取同名纯函数，生成无需服务器的本机对照页。
 * 仅用于验收。模板和测试数据不进入生产网站。
 */
import assert from 'node:assert/strict'
import {mkdirSync,readFileSync,writeFileSync} from 'node:fs'
import {createHash} from 'node:crypto'
import {fileURLToPath} from 'node:url'
import {dirname,join,resolve} from 'node:path'
import ts from 'typescript'

const here=dirname(fileURLToPath(import.meta.url))
const root=resolve(here,'../..')
const output=join(root,'backend/build/qa')
const label='v1.2.5'
const last=readFileSync(join(here,'fixtures','clusters-'+label+'.txt'),'utf8')
const version=JSON.parse(readFileSync(join(root,'web/package.json'),'utf8')).version
assert.match(version,/^\d+\.\d+\.\d+$/)
const current=readFileSync(join(root,'web/src/ledger.ts'),'utf8')
function extract(source,name){
  const tree=ts.createSourceFile('ledger.ts',source,ts.ScriptTarget.ES2022,true)
  const declarations=tree.statements.filter(item=>ts.isFunctionDeclaration(item)&&item.name?.text==='clusters')
  assert.equal(declarations.length,1)
  const code=declarations[0].getText(tree).replace(/^export function clusters\(/,'function '+name+'(')
  assert.ok(code.startsWith('function '+name+'('))
  const js=ts.transpileModule(code,{compilerOptions:{target:ts.ScriptTarget.ES2022,removeComments:true}}).outputText
  assert.ok(!/<\/script/i.test(js))
  return js
}
const template=readFileSync(join(here,'cluster-compare.html'),'utf8').replaceAll('\r\n','\n')
const page=template.replace('CURRENT_RELEASE','v'+version).replace('/* algorithms */',()=>extract(last,'previousBands')+'\n'+extract(current,'currentBands'))
const code=page.match(/<script>([\s\S]+)<\/script>/)?.[1]
assert.ok(code&&code.includes('function currentBands('))
const integrity=createHash('sha256').update(code).digest('base64')
mkdirSync(output,{recursive:true})
writeFileSync(join(output,'cluster-compare.html'),page.replace('SCRIPT_HASH',integrity))
console.log('本机对照页已生成 backend/build/qa/cluster-compare.html')
