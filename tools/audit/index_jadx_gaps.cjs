// Cross-check JADX "Method not decompiled" placeholders against APKTool bytecode.
// Run with Node.js from the repository root after decoding the same APK with both tools.
const fs = require('node:fs')
const path = require('node:path')
const crypto = require('node:crypto')
const assert = require('node:assert/strict')

const app = process.argv.includes('--app')
const project = app ? 'jadx-app' : 'jadx'
const namespace = app ? 'com.gbox.' : 'com.vlite.sdk.'
const sdk = namespace.replaceAll('.', '/')
const inventory = app
    ? fs.readFileSync('docs/gbox-audit/app-source-index.tsv','utf8').trimEnd().split(/\r?\n/)
        .filter(row=>row.startsWith('app\t')).map(line=>{
            const [,file,sha256,,gaps] = line.split('\t')
            assert.ok(file.startsWith(sdk) && !file.includes('..'))
            return { source:file.slice(sdk.length), sha256, decompileGaps:Number(gaps) }
        })
    : require('../../docs/gbox-audit/source-inventory.json')
assert.ok(inventory.length > 0)
const apk = 'GBox_1.8.4.02.apk'
const expected = 'e19f71b249ae190067c52de84c586696315b8e305192c56710961fa72334f5ad'
const digest = bytes => crypto.createHash('sha256').update(bytes).digest('hex')
assert.equal(digest(fs.readFileSync(apk)), expected, 'Unexpected APK revision')
const sdkPath = s => s.replaceAll('.', '/').replace('com/vlite/sdk/p000/', 'com/vlite/sdk/\u0406\u04c0\u04cf/')
const primitive = {int:'I',boolean:'Z',long:'J',byte:'B',char:'C',short:'S',double:'D',float:'F',void:'V'}
function type(name) {
    if (name.endsWith('[]')) return '[' + type(name.slice(0,-2))
    return primitive[name] || 'L' + sdkPath(name) + ';'
}
const output = []
for (const row of inventory) {
    const java = fs.readFileSync('.analysis/jadx/sources/' + sdk + row.source)
    assert.equal(digest(java), row.sha256, row.source)
    const source = java.toString()
    const entries = [...source.matchAll(/Method not decompiled: ([^"]+)"/g)]
    assert.equal(entries.length, row.decompileGaps, row.source)
    for (const entry of entries) {
        const [,owner,name,args,result] = entry[1].match(/^(.+)\.([^.()]+)\((.*)\):(.+)$/)
        const top = sdkPath(namespace + row.source.slice(0,-5).replaceAll('/','.'))
        const nested = top + sdkPath(owner).slice(top.length).replaceAll('/', '$')
        // JADX disambiguates some same-letter inner classes. Accept a shortened
        // name only when this source explicitly records its original binary name.
        const short = nested.replace(/\$(?:AbstractBinder)?C\d{4}([a-z])(?=\$|$)/g, '$$$1')
        const renamed = app ? short.replace(/\$Companion(?=\$|$)/g, '$$a')
            .replace(/\$AnonymousClass(\d+)$/,'$$$1') : short
        const originals = new Set([...source.matchAll(/renamed from: ([^\s,]+)/g)].map(m=>m[1]))
        const clazz = originals.has(renamed.replaceAll('/', '.')) ? renamed : nested
        const dex = source.match(/loaded from: classes(\d*)\.dex/)?.[1] ?? '4'
        const dir = dex ? 'smali_classes' + dex : 'smali'
        const file = dir + '/' + clazz + '.smali'
        const desc = '(' + (args ? args.split(', ').map(type).join('') : '') + ')' + type(result)
        let signature = name + desc
        const location = path.join('.analysis/apktool',file)
        const lines = fs.existsSync(location) ? fs.readFileSync(location,'utf8').split(/\r?\n/) : []
        // Kotlin adapter overrides may be merged into a synthetic bridge by
        // JADX. Accept its typed target only if both tools agree on the call.
        if (app && !lines.some(x=>x.startsWith('.method ') && x.endsWith(' ' + signature))) {
            const renamed = [...source.slice(0,entry.index).matchAll(/renamed from: (\w+), reason: merged with bridge method/g)].at(-1)?.[1]
            const bridge = lines.findIndex(x=>x.startsWith('.method ') && x.includes(' bridge ') && x.includes(' '+name+'('))
            if (renamed && bridge >= 0 && lines.slice(bridge,lines.indexOf('.end method',bridge))
                .some(x=>x.trimStart().startsWith('invoke-') && x.endsWith('L'+clazz+';->'+renamed+desc))) signature = renamed+desc
        }
        const start = lines.findIndex(x => x.startsWith('.method ') && x.endsWith(' ' + signature))
        const end = start < 0 ? -1 : lines.indexOf('.end method', start + 1)
        const hit = start >= 0 && end > start && lines.some(line => line.startsWith('.class ') && line.endsWith(' L' + clazz + ';'))
        if (!hit) console.warn('Unresolved', file, signature)
        output.push({
            source: row.source, javaLine: source.slice(0,entry.index).split('\n').length,
            file, signature, start: hit ? start + 1 : null, end: hit ? end + 1 : null,
            sha256: hit ? digest(lines.slice(start,end+1).join('\n')) : null,
        })
    }
}
const verified = output.filter(x => x.sha256).length
console.log(verified + '/' + output.length + ' bytecode method bodies located, ' +
    new Set(output.map(x => x.source)).size + ' affected files')
const dest = 'docs/gbox-audit/' + project + '-gap-index.json'
const json = JSON.stringify({apk, sha256: expected, methods: output}, null, 2) + '\n'
if (process.argv.includes('--check')) {
    assert.equal(fs.readFileSync(dest,'utf8').replaceAll('\r\n','\n') === json, true, 'Gap index is stale')
} else fs.writeFileSync(dest, json)
if (verified !== output.length) process.exitCode = 1
if (process.argv.includes('--recovered')) {
    const locations = {}
    for (const mode of ['simple','fallback']) {
        const dir = '.analysis/' + project + '-' + mode + '/'
        const index = new Map()
        const rows = fs.readFileSync(dir+'locations.tsv','utf8').trimEnd().split(/\r?\n/)
        for (const line of rows) {
            const [owner, signature, file, pos] = line.split('\t')
            const lines = fs.readFileSync(dir+file,'utf8').split(/\r?\n/)
            const declaration = lines[Number(pos)-1]
            assert.ok(declaration?.includes('(') && declaration.endsWith('{'), line)
            const closing = declaration.match(/^\s*/)[0] + '}'
            const end = lines.indexOf(closing,Number(pos))
            assert.ok(end > Number(pos), line)
            const body = lines.slice(Number(pos),end).join('\n')
            const hasBody = !/Method not decompiled:|JADX ERROR:/.test(body)
            const key = owner + '\t' + signature
            assert.ok(!index.has(key), key)
            index.set(key,{file,pos,hasBody})
        }
        locations[mode] = index
    }
    const rows = ['source\tjavaLine\tmode\tline\tdescriptor' + (app ? '\toutput' : '')]
    let simple = 0
    for (const item of output) {
        const owner = item.file.replace(/^smali(?:_classes\d+)?\//,'').replace(/\.smali$/,'').replaceAll('/','.')
        const key = owner + '\t' + item.signature
        const primary = locations.simple.get(key)
        const backup = locations.fallback.get(key)
        const expectedFile = app ? owner.slice(namespace.length).replaceAll('.','/')+'.java' : item.source
        assert.equal(primary?.file, expectedFile)
        assert.equal(backup?.file, expectedFile)
        assert.ok(backup.hasBody,key)
        if (primary.hasBody) simple++
        rows.push([item.source,item.javaLine,primary.hasBody ? 'simple' : 'fallback',
            primary.hasBody ? primary.pos : backup.pos,owner + '->' + item.signature,
            ...(app ? [expectedFile] : [])].join('\t'))
    }
    const report = rows.join('\n') + '\n'
    const summary = 'docs/gbox-audit/' + project + '-recovery.tsv'
    if (process.argv.includes('--check')) {
        assert.equal(fs.readFileSync(summary,'utf8').replaceAll('\r\n','\n') === report,true,'Recovery index is stale')
    } else fs.writeFileSync(summary,report)
    console.log('SIMPLE ' + simple + ', FALLBACK only ' + (output.length-simple))
}
if (process.argv.includes('--targets') && verified === output.length) {
    const dir = '.analysis/' + project + '-simple'
    fs.mkdirSync(dir,{recursive:true})
    const rows = output.map(r => [
        r.file.replace(/^smali(?:_classes\d+)?\//,'').replace(/\.smali$/,'').replaceAll('/','.'),
        r.signature, r.source, ...(app ? ['classes' + (r.file.match(/^smali_classes(\d+)/)?.[1] || '') + '.dex'] : []),
    ].join('\t'))
    fs.writeFileSync(dir + '/targets.tsv', rows.join('\n') + '\n')
}
