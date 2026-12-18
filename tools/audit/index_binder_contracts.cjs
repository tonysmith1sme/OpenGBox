// Inventory only: match the SDK's server-side IInterface declarations to DEX
// descriptors. Neither the Binder proxy bodies nor transaction codes are copied.
'use strict'
const fs = require('node:fs')
const assert = require('node:assert/strict')
const crypto = require('node:crypto')
const digest = bytes => crypto.createHash('sha256').update(bytes).digest('hex')
const docs = 'docs/gbox-audit/'
const sourceRoot = '.analysis/jadx/sources/com/vlite/sdk/'
const apkRoot = '.analysis/apktool/'
const server = 'server/virtualservice/'
const inventory = JSON.parse(fs.readFileSync(docs+'source-inventory.json', 'utf8'))
const revision = 'e19f71b249ae190067c52de84c586696315b8e305192c56710961fa72334f5ad'
assert.equal(digest(fs.readFileSync('GBox_1.8.4.02.apk')), revision, 'Unexpected APK revision')

function files(root, prefix = '') {
    return fs.readdirSync(root+prefix, { withFileTypes:true }).flatMap(e => {
        const rel = prefix+e.name
        if (e.isDirectory()) return files(root, rel+'/')
        return e.isFile() ? [rel] : []
    })
}

// Verify coverage in both directions, including files missing from a stale inventory.
const listed = new Set(inventory.map(x=>x.source))
assert.equal(listed.size,inventory.length)
assert.deepEqual(new Set(files(sourceRoot).filter(x=>x.endsWith('.java'))), listed)
const dex = new Map()
for (const dir of fs.readdirSync(apkRoot).filter(x=>/^smali(?:_classes\d+)?$/.test(x))) {
    const root = dir+'/com/vlite/sdk/'+server
    if (!fs.existsSync(apkRoot+root)) continue
    for (const rel of files(apkRoot+root).filter(f=>f.endsWith('.smali'))) {
        const file = root+rel
        const smali = fs.readFileSync(apkRoot+file, 'utf8')
        if (!/^\.implements Landroid\/os\/IInterface;\r?$/m.test(smali)) continue
        const name = server+rel.replace(/\.smali$/,'.java')
        assert.ok(!dex.has(name), 'Duplicate interface: '+name)
        const self = 'Lcom/vlite/sdk/'+server+rel.replace(/\.smali$/, ';')
        assert.ok(smali.split(/\r?\n/)[0].endsWith(' '+self), file)
        dex.set(name,{ file, smali })
    }
}

function erase(s) {
    let nesting=0, text=''
    for (const c of s) {
        if (c==='<') ++nesting
        else if (c==='>') --nesting
        else if (!nesting) text+=c
        assert.ok(nesting>=0, s)
    }
    assert.equal(nesting,0,s)
    return text
}

const primitive = { B:'byte',C:'char',D:'double',F:'float',I:'int',J:'long',S:'short',Z:'boolean',V:'void' }
function types(descriptor) {
    const tokens=descriptor.match(/\[*(?:[BCDFIJSZV]|L[^;]+;)/g)||[]
    assert.equal(tokens.join(''),descriptor)
    return tokens.map(t=>{
        const base = t.replace(/^\[+/,'')
        const plain = primitive[base] || base.slice(1,-1).replaceAll('/','.').replaceAll('$','.')
        return plain+'[]'.repeat(t.length-base.length)
    })
}

const methods = []
const stats = new Map()
const visible = new Set(['am','pm','job','content','local','notification','settings'])
for (const row of inventory.slice().sort((a,b)=>a.source<b.source?-1:a.source>b.source?1:0)) {
    assert.ok(['unreviewed','reviewed-with-open-items'].includes(row.status),row.source)
    if (row.review != null) assert.ok(row.status==='reviewed-with-open-items' && row.review.trim(),row.source)
    if (!row.source.startsWith(server)) continue
    const bytes = fs.readFileSync(sourceRoot+row.source)
    assert.equal(digest(bytes),row.sha256,row.source)
    const source = bytes.toString()
    const iface = /public interface \S+ extends android\.os\.IInterface \{/.test(source)
    assert.equal(dex.has(row.source),iface,row.source)
    if (!iface) continue
    const {file,smali} = dex.get(row.source)
    const candidates = new Map()
    for (const [line, s] of smali.split(/\r?\n/).entries()) {
        if (!s.startsWith('.method ')) continue
        const match = s.match(/^\.method public abstract (\S+)\(([^)]*)\)(\S+)$/)
        assert.ok(match,file+':'+(line+1))
        const [,name,args,ret]=match
        const params=types(args), result=types(ret)
        assert.equal(result.length,1)
        const key = result[0]+' '+name+'('+params.join(',')+')'
        assert.ok(!candidates.has(key),file)
        candidates.set(key, {line:line+1, hash:digest(name+'('+args+')'+ret)})
    }
    const group = row.source.slice(server.length).split('/')[0]
    const count = stats.get(group)||{interfaces:0,methods:0}
    count.interfaces++
    stats.set(group,count)
    for (const [line,decl] of source.split(/\r?\n/).entries()) {
        if (!/^    \S.* throws android\.os\.RemoteException;$/.test(decl)) continue
        const match=erase(decl.trim()).match(/^(\S+) (\S+)\((.*)\) throws android\.os\.RemoteException;$/)
        assert.ok(match,row.source+':'+(line+1))
        const [,ret,name,args]=match
        const params=args ? args.split(', ').map(x=>x.split(' ')[0]) : []
        const key=ret+' '+name+'('+params.join(',')+')'
        const hit=candidates.get(key)
        assert.ok(hit,row.source+':'+(line+1)+' '+key)
        candidates.delete(key)
        count.methods++
        if (visible.has(group)) methods.push([group,row.source,line+1,name,params.length,file,hit.line,hit.hash])
    }
    assert.equal(candidates.size,0,row.source+' has unmatched DEX methods')
}
assert.ok(dex.size>0 && methods.length>0)
const lines = [['service','source','java_line','method','parameters','file','smali_line','signature_sha256'],...methods]
const totals=Object.fromEntries([...stats].sort(([a],[b])=>a<b?-1:a>b?1:0))
const summary={apkSha256:revision,interfaces:dex.size,methods:Object.values(totals).reduce((a,x)=>a+x.methods,0),
    indexedMethods:methods.length,services:totals}
for (const [file,body] of [
    ['binder-contracts.tsv',lines.map(r=>r.join('\t')).join('\n')+'\n'],
    ['binder-summary.json',JSON.stringify(summary,null,2)+'\n'],
]) {
    if (process.argv.includes('--check')) assert.equal(fs.readFileSync(docs+file,'utf8').replaceAll('\r\n','\n'),body,file)
    else fs.writeFileSync(docs+file,body)
}
console.log(inventory.length+' SDK files, '+summary.interfaces+' Binder interfaces, '+summary.methods+' verified declarations, '+methods.length+' indexed workflow methods')
